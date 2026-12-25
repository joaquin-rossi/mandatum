package mandatum.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.LongConsumer;

import mandatum.Currency;
import mandatum.ExchangeHistory;

// Records the events in SQLite databases: the history, with a file per day, and in another the state they lead to.
// One thread writes whatever is queued together, which waits for the disk once for all of it, and only then
// runs the actions. So the books never wait for the disk, and many operations share each wait.
// The history goes first and is what counts. The state does not wait for the disk: what it lacks after a power
// cut is taken from the history.
// After a failed write no more operations are accepted.
class SqliteJournal implements Journal {
    private static final int VERSION = 11;
    // The first one with the history apart
    private static final int HISTORY_VERSION = 7;
    private static final int MAX_BATCH = 1_000;
    private static final int UPGRADE_BATCH = 10_000;

    private record Item(Entry entry, LongConsumer then, CompletableFuture<Void> done) {}

    private static final Item STOP = new Item(null, null, null);

    private final Path file;
    private final Path historyDir;
    private final FileChannel lock;
    private final Connection connection;
    private final StateTables tables;
    private final CandleTable candles;
    private final PositionTable positions;
    private final HistoryDays days;
    private final HistoryWriter historyWriter;
    private final State recovered;
    private final SqliteHistory history;
    private final LinkedBlockingQueue<Item> queue = new LinkedBlockingQueue<>();
    private final Thread writer;
    private volatile Throwable failure;
    private volatile boolean closed;
    private volatile boolean stopped;

    SqliteJournal(Path file) {
        this.file = file.toAbsolutePath();
        historyDir = this.file.resolveSibling("history");
        FileChannel lock = null;
        Connection connection = null;
        try {
            Files.createDirectories(this.file.getParent());
            lock = lock();
            prepare();
            connection = connect(this.file);
            this.connection = connection;
            tables = new StateTables(connection);
            candles = new CandleTable(connection);
            positions = new PositionTable(connection);
            days = new HistoryDays(connection);
            historyWriter = new HistoryWriter(historyDir, days);
            catchUp();
            recovered = tables.read(connection);
            history = new SqliteHistory(connectReader(this.file), historyDir, days);
        } catch (IOException | SQLException e) {
            closeQuietly(connection);
            unlock(lock);
            throw new IllegalStateException("Cannot open " + this.file, e);
        } catch (RuntimeException e) {
            closeQuietly(connection);
            unlock(lock);
            throw e;
        }
        this.lock = lock;
        writer = Thread.ofPlatform().name("journal-writer").daemon().start(this::writeLoop);
    }

    @Override
    public State recovered() {
        return recovered;
    }

    @Override
    public ExchangeHistory history() {
        return history;
    }

    @Override
    public CompletableFuture<Void> append(Entry entry, LongConsumer then) {
        var item = new Item(entry, then, new CompletableFuture<>());
        queue.add(item);
        if (stopped) failQueued();
        return item.done();
    }

    // A listener runs in the writer's thread, which cannot wait for itself: an operation made
    // from a listener returns before it is recorded, and its events tell when it was
    @Override
    public void await(CompletableFuture<Void> done) {
        if (Thread.currentThread() == writer) return;
        try {
            done.join();
        } catch (CompletionException e) {
            throw new IllegalStateException("The operation could not be recorded", e.getCause());
        }
    }

    @Override
    public void check() {
        if (failure != null) throw new IllegalStateException("Exchange stopped: cannot write to " + file, failure);
        if (closed) throw new IllegalStateException("Exchange closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        queue.add(STOP);
        if (Thread.currentThread() == writer) return;
        try {
            writer.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeQuietly(history);
    }

    // Two exchanges on the same database would each have their own books. A separate file, because
    // other programs may read (or, in other tables, write) the database meanwhile.
    // Docker Desktop shares files between a container and the host, but not their locks: the file also
    // has the system of who holds it. It stays there after a crash, which only stops the other system.
    private FileChannel lock() throws IOException {
        var channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            if (channel.tryLock() != null) {
                var system = System.getProperty("os.name");
                var content = ByteBuffer.allocate(100);
                channel.read(content, 0);
                var holder = new String(content.array(), 0, content.position(), StandardCharsets.UTF_8);
                if (holder.isEmpty() || holder.equals(system)) {
                    channel.write(ByteBuffer.wrap(system.getBytes(StandardCharsets.UTF_8)), 0);
                    return channel;
                }
                channel.close();
                throw new IllegalStateException("In use by another exchange, on " + holder + ": " + file
                    + ". If it is not running, it did not end well: delete " + file.getFileName() + ".lock");
            }
        } catch (OverlappingFileLockException e) {
            // Open in this same process
        }
        channel.close();
        throw new IllegalStateException("In use by another exchange: " + file);
    }

    private static void unlock(FileChannel lock) {
        try {
            if (lock != null) lock.truncate(0);
        } catch (IOException e) {
            // It only leaves who had it
        }
        closeQuietly(lock);
    }

    static Connection connect(Path file) throws SQLException {
        var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("PRAGMA journal_mode = WAL");
            // A commit returns when it is on disk; macOS needs fullfsync for that
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("PRAGMA fullfsync = ON");
            return connection;
        } catch (SQLException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    // Separate, so looking something up does not hold the writes
    static Connection connectReader(Path file) throws SQLException {
        var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("PRAGMA query_only = ON");
            return connection;
        } catch (SQLException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    private void prepare() throws SQLException, IOException {
        // It takes the place of the history once the rest is upgraded too
        var upgraded = file.resolveSibling("history.upgrading");
        int version;
        try (var connection = connect(file); var statement = connection.createStatement()) {
            try (var row = statement.executeQuery("PRAGMA user_version")) {
                version = row.getInt(1);
            }
            if (version > VERSION) throw new SQLException("Written by a newer version: " + version);
            if (version < HISTORY_VERSION && !historyFiles(historyDir).isEmpty()) {
                throw new IllegalStateException("The history is not of " + file + ": move or delete " + historyDir);
            }
            if (version == 0) {
                statement.execute("BEGIN IMMEDIATE");
                createTables(connection);
                statement.execute("PRAGMA user_version = " + VERSION);
                statement.execute("COMMIT");
            } else if (version == VERSION) {
                // Nothing to do
            } else if (version >= HISTORY_VERSION) {
                upgrade(connection, version);
            } else {
                // What an upgrade that did not end left
                deleteDir(upgraded);
                upgrade(connection, version, upgraded);
            }
        }
        if (Files.exists(upgraded)) {
            Files.deleteIfExists(historyDir);
            Files.move(upgraded, historyDir);
        }
        if (version > 0 && version < HISTORY_VERSION) compact();
    }

    // In a new connection, as it needs one without statements
    private void compact() throws SQLException {
        try (var connection = connect(file); var statement = connection.createStatement()) {
            statement.execute("VACUUM");
        }
    }

    private static void createTables(Connection connection) throws SQLException {
        StateTables.create(connection);
        CandleTable.create(connection);
        PositionTable.create(connection);
    }

    // They were all in dollars
    private static void addCurrency(Statement statement) throws SQLException {
        statement.execute("ALTER TABLE symbol ADD COLUMN currency TEXT NOT NULL DEFAULT 'USD'");
        statement.execute("ALTER TABLE symbol ADD COLUMN currency_sign TEXT NOT NULL DEFAULT '$'");
    }

    private static void upgrade(Connection connection, int version) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            if (version == 7) upgradeOrders(connection);
            if (version <= 8) addCurrency(statement);
            // Before it, the table was not there
            if (version == 10) statement.execute("ALTER TABLE exchange ADD COLUMN announcement TEXT");
            createTables(connection);
            statement.execute("PRAGMA user_version = " + VERSION);
            statement.execute("COMMIT");
        }
    }

    // Version 7 had no triggers, and the orders could not change
    private static void upgradeOrders(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE symbol ADD COLUMN last_price INTEGER");
            statement.execute("UPDATE symbol SET last_price = (SELECT close FROM candle WHERE symbol = name ORDER BY minute DESC LIMIT 1)");
            statement.execute("DROP INDEX open_order_participant");
            statement.execute("ALTER TABLE open_order RENAME TO old_open_order");
            createTables(connection);
            statement.execute("""
                INSERT INTO open_order (position, order_id, symbol, participant, side, price, remaining, can_take, can_make, min_fill, expires_at)
                SELECT position, order_id, symbol, participant, side, price, remaining, 1, 1, 0, expires_at FROM old_open_order""");
            statement.execute("DROP TABLE old_open_order");
        }
    }

    // Until version 6 every event was in a table here. The rest is built again from them, except the symbols: the
    // first version had only the events, the fourth no decimals yet, and the fifth could not pause.
    private static void upgrade(Connection connection, int version, Path historyDir) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            if (version >= 2 && version <= 4) statement.execute("ALTER TABLE symbol ADD COLUMN decimals INTEGER NOT NULL DEFAULT 0");
            if (version >= 2 && version <= 5) statement.execute("ALTER TABLE symbol ADD COLUMN paused INTEGER NOT NULL DEFAULT 0");
            if (version >= 2) {
                statement.execute("ALTER TABLE symbol ADD COLUMN last_price INTEGER");
                addCurrency(statement);
            }
            for (var table : List.of("open_order", "next_id", "candle", "position")) statement.execute("DROP TABLE IF EXISTS " + table);
            createTables(connection);

            var tables = new StateTables(connection);
            var candles = new CandleTable(connection);
            var positions = new PositionTable(connection);
            var days = new HistoryDays(connection);
            if (version == 1) {
                for (var symbol : OldEvents.symbols(connection)) {
                    tables.apply(new Entry(Instant.EPOCH, new ExchangeUpdate.SymbolCreated(symbol, 0, Currency.USD, false), List.of()));
                }
            }

            var pending = new ArrayList<Recorded>();
            try (var history = new HistoryWriter(historyDir, days)) {
                OldEvents.read(connection, (id, time, event) -> {
                    var entry = new Entry(time, null, List.of(event));
                    tables.apply(entry);
                    candles.apply(entry);
                    positions.apply(entry);
                    if (!HistoryTables.includes(event)) return;
                    pending.add(new Recorded(id, time, event));
                    if (pending.size() < UPGRADE_BATCH) return;
                    history.write(pending);
                    tables.saveProgress(pending.getLast().seq());
                    pending.clear();
                });
                history.write(pending);
                if (!pending.isEmpty()) tables.saveProgress(pending.getLast().seq());
            }
            days.save();
            statement.execute("DROP TABLE event");
            statement.execute("PRAGMA user_version = " + VERSION);
            statement.execute("COMMIT");
        }
    }

    private static List<Path> historyFiles(Path dir) throws IOException {
        if (Files.notExists(dir)) return List.of();
        try (var files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".db")).sorted().toList();
        }
    }

    private static void deleteDir(Path dir) throws IOException {
        if (Files.notExists(dir)) return;
        try (var files = Files.list(dir)) {
            for (var f : files.toList()) Files.delete(f);
        }
        Files.delete(dir);
    }

    // With what is in the history but did not get to the state
    private void catchUp() throws SQLException, IOException {
        var from = HistoryWriter.file(historyDir, days.last().orElse(LocalDate.EPOCH));
        for (var f : historyFiles(historyDir)) {
            if (f.compareTo(from) < 0) continue;
            List<Recorded> missing;
            try (var reader = connectReader(f)) {
                missing = HistoryTables.after(reader, tables.lastSeq());
            }
            if (missing.isEmpty()) continue;
            var day = LocalDate.parse(f.getFileName().toString().replace(".db", ""));
            for (var r : missing) days.add(day, r);
            saveState(() -> new Recovery(tables, this::apply).apply(missing), missing.getLast().seq());
        }
    }

    private void writeLoop() {
        var batch = new ArrayList<Item>();
        try {
            boolean stop = false;
            while (!stop) {
                batch.clear();
                batch.add(queue.take());
                queue.drainTo(batch, MAX_BATCH - 1);
                stop = batch.remove(STOP);
                long seq = tables.lastSeq();
                write(batch);
                for (var item : batch) {
                    item.then().accept(seq);
                    item.done().complete(null);
                    if (item.entry() != null) seq += item.entry().events().stream().filter(HistoryTables::includes).count();
                }
            }
        } catch (Throwable e) {
            failure = e;
            batch.forEach(this::fail);
        } finally {
            stopped = true;
            failQueued();
            // After a failure what is recorded can still be read, until close()
            if (failure == null) closeQuietly(history);
            closeQuietly(historyWriter);
            closeQuietly(connection);
            unlock(lock);
        }
    }

    private void write(List<Item> batch) throws SQLException {
        var updates = new ArrayList<Entry>();
        var operations = new ArrayList<Entry>();
        var events = new ArrayList<Recorded>();
        long seq = tables.lastSeq();
        for (var item : batch) {
            var entry = item.entry();
            if (entry == null) continue;
            (entry.update() == null ? operations : updates).add(entry);
            for (var event : entry.events()) {
                if (HistoryTables.includes(event)) events.add(new Recorded(++seq, entry.time(), event));
            }
        }
        if (!updates.isEmpty()) saveUpdates(updates);
        if (events.isEmpty()) return;
        historyWriter.write(events);
        saveState(() -> {
            for (var entry : operations) apply(entry);
        }, seq);
    }

    // They are only here, so they have to be on disk; and before the history, which may have orders of a new one
    private void saveUpdates(List<Entry> entries) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("BEGIN IMMEDIATE");
            for (var entry : entries) tables.apply(entry);
            statement.execute("COMMIT");
        }
    }

    private interface Changes {
        void make() throws SQLException;
    }

    private void apply(Entry entry) throws SQLException {
        tables.apply(entry);
        candles.apply(entry);
        positions.apply(entry);
    }

    private void saveState(Changes changes, long lastSeq) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA synchronous = NORMAL");
            // Immediate: waits for its turn when another connection is writing
            statement.execute("BEGIN IMMEDIATE");
            changes.make();
            days.save();
            tables.saveProgress(lastSeq);
            statement.execute("COMMIT");
        }
    }

    private void failQueued() {
        for (var item = queue.poll(); item != null; item = queue.poll()) fail(item);
    }

    @SuppressWarnings("ReferenceEquality")
    private void fail(Item item) {
        if (item == STOP) return;
        item.done().completeExceptionally(failure != null ? failure : new IllegalStateException("Exchange closed"));
    }

    private static void closeQuietly(AutoCloseable resource) {
        try {
            if (resource != null) resource.close();
        } catch (Exception e) {
            // There is nothing else to do with it
        }
    }
}
