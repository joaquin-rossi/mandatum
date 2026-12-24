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
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;

import mandatum.ExchangeHistory;

// Records the events in a SQLite database. One thread writes whatever is queued in a single
// transaction, which waits for the disk once for all of it, and only then runs the actions. So the
// books never wait for the disk, and many operations share each wait.
// After a failed write no more operations are accepted.
class SqliteJournal implements Journal {
    private static final int VERSION = 6;
    private static final int MAX_BATCH = 1_000;

    private record Item(Entry entry, Runnable then, CompletableFuture<Void> done) {}

    private static final Item STOP = new Item(null, null, null);

    private final Path file;
    private final FileChannel lock;
    private final Connection connection;
    private final PreparedStatement insert;
    private final StateTables tables;
    private final CandleTable candles;
    private final PositionTable positions;
    private final State recovered;
    private final SqliteHistory history;
    private final LinkedBlockingQueue<Item> queue = new LinkedBlockingQueue<>();
    private final Thread writer;
    private volatile Throwable failure;
    private volatile boolean closed;
    private volatile boolean stopped;

    SqliteJournal(Path file) {
        this.file = file.toAbsolutePath();
        FileChannel lock = null;
        Connection connection = null;
        try {
            Files.createDirectories(this.file.getParent());
            lock = lock();
            connection = connect();
            insert = EventTable.prepareInsert(connection);
            tables = new StateTables(connection);
            recovered = tables.read(connection);
            candles = new CandleTable(connection);
            positions = new PositionTable(connection);
            history = new SqliteHistory(connectReader());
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
        this.connection = connection;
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
    public CompletableFuture<Void> append(Entry entry, Runnable then) {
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
        }
        closeQuietly(lock);
    }

    private Connection connect() throws SQLException {
        var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("PRAGMA journal_mode = WAL");
            // A commit returns when it is on disk; macOS needs fullfsync for that
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("PRAGMA fullfsync = ON");

            upgrade(connection);
            return connection;
        } catch (SQLException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    // Separate, so looking something up does not hold the writes
    private Connection connectReader() throws SQLException {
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

    // Creates what is missing. The first version had only the events, the second no candles and the third no
    // positions: they are built from the events, once. The fourth had no decimals, and
    // the fifth could not pause symbols and had no turnover in the candles, which are built again.
    private static void upgrade(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            int version;
            try (var row = statement.executeQuery("PRAGMA user_version")) {
                version = row.getInt(1);
            }
            if (version > VERSION) throw new SQLException("Written by a newer version: " + version);

            if (version <= 5) statement.execute("DROP TABLE IF EXISTS candle");
            EventTable.create(connection);
            StateTables.create(connection);
            CandleTable.create(connection);
            PositionTable.create(connection);
            if (version >= 2 && version <= 4) statement.execute("ALTER TABLE symbol ADD COLUMN decimals INTEGER NOT NULL DEFAULT 0");
            if (version >= 2 && version <= 5) statement.execute("ALTER TABLE symbol ADD COLUMN paused INTEGER NOT NULL DEFAULT 0");
            if (version == 1) {
                var tables = new StateTables(connection);
                EventTable.readAll(connection, tables::apply);
                tables.saveIds();
            }
            if (version >= 1 && version <= 5) EventTable.readTrades(connection, new CandleTable(connection)::apply);
            if (version >= 1 && version <= 3) EventTable.readTrades(connection, new PositionTable(connection)::apply);
            statement.execute("PRAGMA user_version = " + VERSION);
            statement.execute("COMMIT");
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
                write(batch);
                for (var item : batch) {
                    item.then().run();
                    item.done().complete(null);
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
            closeQuietly(connection);
            unlock(lock);
        }
    }

    private void write(List<Item> batch) throws SQLException {
        var entries = batch.stream().map(Item::entry).filter(Objects::nonNull).toList();
        if (entries.isEmpty()) return;

        try (var statement = connection.createStatement()) {
            // Immediate: waits for its turn when another connection is writing
            statement.execute("BEGIN IMMEDIATE");
            for (var entry : entries) {
                EventTable.insert(insert, entry);
                tables.apply(entry);
                candles.apply(entry);
                positions.apply(entry);
            }
            tables.saveIds();
            statement.execute("COMMIT");
        }
    }

    private void failQueued() {
        for (var item = queue.poll(); item != null; item = queue.poll()) fail(item);
    }

    private void fail(Item item) {
        if (item == STOP) return;
        item.done().completeExceptionally(failure != null ? failure : new IllegalStateException("Exchange closed"));
    }

    private static void closeQuietly(AutoCloseable resource) {
        try {
            if (resource != null) resource.close();
        } catch (Exception e) {
        }
    }
}
