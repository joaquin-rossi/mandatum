package mandatum.internal;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import mandatum.ExchangeAdmin;
import mandatum.Exchange;
import mandatum.ExchangeEvent;
import mandatum.ExchangeHistory;
import mandatum.Order;
import mandatum.TraderConnection;
import mandatum.RejectReason;
import mandatum.EventSubscription;
import mandatum.SubmitResult;
import mandatum.SymbolEvent;
import mandatum.SymbolExistsException;
import mandatum.UnknownSymbolException;

class ExchangeImpl implements Exchange {
    private static final int MAX_DECIMALS = 8;

    private final Map<String, Book> symbols = new LinkedHashMap<>();
    private final Map<String, Integer> decimals = new LinkedHashMap<>();
    private final AtomicLong nextOrderId = new AtomicLong();
    private final AtomicLong nextTradeId = new AtomicLong();
    private final EventTraderView traderView = new EventTraderView();
    private final EventSymbolView symbolView = new EventSymbolView();
    private final EventExchangeView exchangeView = new EventExchangeView();
    private final EventDispatcher dispatcher = new EventDispatcher();
    private final ExchangeAdmin admin = new ExchangeAdminImpl(this);

    private final Journal journal;

    ExchangeImpl() {
        this(null);
    }

    // Restores what is recorded in the file, if any; null to keep everything only in memory
    ExchangeImpl(Path file) {
        journal = file == null ? new MemoryJournal() : new SqliteJournal(file);
        restore(journal.recovered());
        dispatcher.addBookListener(traderView);
        dispatcher.addBookListener(symbolView);
        dispatcher.addExchangeListener(exchangeView);
    }

    private void restore(Journal.State state) {
        for (var s : state.symbols()) addBook(s.symbol(), s.decimals());
        for (var order : state.openOrders()) getBook(order.symbol()).restore(order);
        nextOrderId.set(state.nextOrderId());
        nextTradeId.set(state.nextTradeId());
    }

    // Called holding the book's lock, so a book's operations are recorded and notified in order.
    private CompletableFuture<Void> publish(List<BookEvent> events) {
        return journal.append(new Journal.Entry(Instant.now(), null, events), () -> dispatcher.publish(events));
    }

    // Runs the action after the events of the operations already made and before the next ones
    CompletableFuture<Void> inOrder(Runnable action) {
        return journal.append(null, action);
    }

    void await(CompletableFuture<Void> done) {
        journal.await(done);
    }

    private void addBook(String symbol, int decimals) {
        this.decimals.put(symbol, decimals);
        symbols.put(symbol, new Book(symbol, nextTradeId::getAndIncrement, this::publish));
    }

    @Override
    public void close() {
        journal.close();
    }

    @Override
    public ExchangeAdmin admin() {
        return admin;
    }

    @Override
    public ExchangeHistory history() {
        return journal.history();
    }

    void createSymbol(String symbol, int decimals) {
        Objects.requireNonNull(symbol, "symbol");
        checkDecimals(decimals);
        journal.check();
        await(addSymbol(symbol, decimals));
    }

    void setDecimals(String symbol, int decimals) {
        checkDecimals(decimals);
        journal.check();
        await(changeDecimals(symbol, decimals));
    }

    private static void checkDecimals(int decimals) {
        if (decimals < 0 || decimals > MAX_DECIMALS) throw new IllegalArgumentException("The decimals must be from 0 to " + MAX_DECIMALS);
    }

    synchronized
    private CompletableFuture<Void> changeDecimals(String symbol, int decimals) {
        getBook(symbol);
        this.decimals.put(symbol, decimals);
        return publish(new ExchangeUpdate.DecimalsChanged(symbol, decimals));
    }

    private CompletableFuture<Void> publish(ExchangeUpdate symbol) {
        return journal.append(new Journal.Entry(Instant.now(), symbol, List.of()), () -> dispatcher.publish(symbol));
    }

    synchronized
    private CompletableFuture<Void> addSymbol(String symbol, int decimals) {
        if (symbols.containsKey(symbol)) {
            throw new SymbolExistsException(symbol);
        }

        addBook(symbol, decimals);
        return publish(new ExchangeUpdate.SymbolCreated(symbol, decimals));
    }

    @Override
    synchronized
    public List<String> symbols() {
        return List.copyOf(symbols.keySet());
    }

    @Override
    synchronized
    public TraderConnection connectTrader(String participant) {
        Objects.requireNonNull(participant, "participant");
        var connection = new TraderConnectionImpl(this, participant);
        traderView.add(connection);
        dispatcher.publish(new ExchangeUpdate.Connected(participant));
        return connection;
    }

    synchronized
    void disconnectTrader(TraderConnectionImpl connection) {
        traderView.remove(connection);
        dispatcher.publish(new ExchangeUpdate.Disconnected(connection.getParticipant()));
    }

    @Override
    public EventSubscription subscribe(Consumer<ExchangeEvent> consumer) {
        journal.check();
        var listener = exchangeView.listener(consumer);
        CompletableFuture<Void> started;
        synchronized (this) {
            var created = decimals.entrySet().stream().map(s -> new ExchangeUpdate.SymbolCreated(s.getKey(), s.getValue())).toList();
            started = inOrder(() -> exchangeView.start(listener, created));
        }
        await(started);
        return listener;
    }

    @Override
    public EventSubscription subscribeSymbol(String symbol, Set<Class<? extends SymbolEvent>> types, Consumer<SymbolEvent> listener) {
        journal.check();
        var book = getBook(symbol);
        EventSymbolView.Subscribing subscribing;
        CompletableFuture<Void> started;
        synchronized (book) {
            subscribing = symbolView.subscribe(book, types, listener);
            started = inOrder(subscribing.start());
        }
        await(started);
        return subscribing.subscription();
    }

    SubmitResult submit(String participant, String symbol, Order order) {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(order, "order");
        journal.check();
        long orderId = nextOrderId.getAndIncrement();
        var book = findBook(symbol);
        if (book == null) {
            await(publish(List.of(new BookEvent.Rejected(symbol, participant, orderId, order, RejectReason.UNKNOWN_SYMBOL))));
            return new SubmitResult(orderId, RejectReason.UNKNOWN_SYMBOL, List.of());
        }
        var submission = book.submit(participant, orderId, order);
        await(submission.recorded());
        return new SubmitResult(orderId, null, List.copyOf(submission.selfTrades()));
    }

    boolean cancel(String participant, String symbol, long orderId) {
        Objects.requireNonNull(symbol, "symbol");
        journal.check();
        var book = findBook(symbol);
        if (book == null) {
            await(publish(List.of(new BookEvent.CancelRejected(symbol, participant, orderId, RejectReason.UNKNOWN_SYMBOL))));
            return false;
        }
        var result = book.cancel(participant, orderId);
        await(result.recorded());
        return result.ok();
    }

    boolean reduce(String participant, String symbol, long orderId, long newQty) {
        Objects.requireNonNull(symbol, "symbol");
        journal.check();
        var book = findBook(symbol);
        if (book == null) {
            await(publish(List.of(new BookEvent.ReduceRejected(symbol, participant, orderId, newQty, RejectReason.UNKNOWN_SYMBOL))));
            return false;
        }
        var result = book.reduce(participant, orderId, newQty);
        await(result.recorded());
        return result.ok();
    }

    synchronized
    List<Book> books() {
        return List.copyOf(symbols.values());
    }

    synchronized
    private Book findBook(String symbol) {
        return symbols.get(symbol);
    }

    Book getBook(String symbol) {
        var book = findBook(symbol);
        if (book == null) {
            throw new UnknownSymbolException(symbol);
        }
        return book;
    }
}
