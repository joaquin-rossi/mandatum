package mandatum.internal;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

import mandatum.CancelReason;
import mandatum.Currency;
import mandatum.EventSubscription;
import mandatum.Exchange;
import mandatum.ExchangeAdmin;
import mandatum.ExchangeEvent;
import mandatum.ExchangeHistory;
import mandatum.Order;
import mandatum.RejectReason;
import mandatum.SubmitResult;
import mandatum.SymbolEvent;
import mandatum.SymbolExistsException;
import mandatum.TraderConnection;
import mandatum.UnknownSymbolException;

class ExchangeImpl implements Exchange {
    private static final int MAX_DECIMALS = 8;
    // An expired order never trades, but it may stay on the book this much longer
    private static final Duration EXPIRY_CHECK = Duration.ofMillis(100);

    private final Map<String, Book> symbols = new LinkedHashMap<>();
    private final Map<String, Integer> decimals = new LinkedHashMap<>();
    private final Map<String, Currency> currencies = new HashMap<>();
    private volatile boolean paused;
    private String announcement;
    private final AtomicLong nextOrderId = new AtomicLong();
    private final AtomicLong nextTradeId = new AtomicLong();
    private final EventTraderView traderView = new EventTraderView();
    private final EventSymbolView symbolView = new EventSymbolView();
    private final EventExchangeView exchangeView = new EventExchangeView();
    private final EventDispatcher dispatcher = new EventDispatcher();
    private final ExchangeAdmin admin = new ExchangeAdminImpl(this);

    private final Journal journal;
    private final InstantSource clock;
    private final ScheduledExecutorService expirer = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "order-expirer");
        thread.setDaemon(true);
        return thread;
    });

    ExchangeImpl() {
        this(null, InstantSource.system());
    }

    // Restores what is recorded in the file, if any; null to keep everything only in memory
    ExchangeImpl(Path file, InstantSource clock) {
        this.clock = clock;
        journal = file == null ? new MemoryJournal() : new SqliteJournal(file);
        restore(journal.recovered());
        dispatcher.addBookListener(traderView);
        dispatcher.addBookListener(symbolView);
        dispatcher.addExchangeListener(exchangeView);
        var unused = expirer.scheduleWithFixedDelay(this::expire, 0, EXPIRY_CHECK.toMillis(), TimeUnit.MILLISECONDS);
    }

    // Also those that expired while the exchange was closed
    private void expire() {
        journal.check();
        var now = now();
        for (var book : books()) book.expire(now).forEach(this::await);
    }

    // As precise as it is recorded
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private void restore(Journal.State state) {
        paused = state.exchange().paused();
        announcement = state.exchange().announcement();
        for (var s : state.symbols()) addBook(s.symbol(), s.decimals(), s.currency()).setPaused(s.paused());
        state.lastPrices().forEach((symbol, price) -> getBook(symbol).restore(price));
        for (var order : state.openOrders()) getBook(order.symbol()).restore(order);
        nextOrderId.set(state.nextOrderId());
        nextTradeId.set(state.nextTradeId());
    }

    // Called holding the book's lock, so a book's operations are recorded and notified in order.
    private CompletableFuture<Void> publish(List<BookEvent> events) {
        var time = now();
        return journal.append(new Journal.Entry(time, null, events), seq -> dispatcher.publish(seq, time, events));
    }

    // Runs the action after the events of the operations already made and before the next ones
    CompletableFuture<Void> inOrder(LongConsumer action) {
        return journal.append(null, action);
    }

    void await(CompletableFuture<Void> done) {
        journal.await(done);
    }

    private Book addBook(String symbol, int decimals, Currency currency) {
        this.decimals.put(symbol, decimals);
        currencies.put(symbol, currency);
        var book = new Book(symbol, nextTradeId::getAndIncrement, () -> paused, this::publish);
        symbols.put(symbol, book);
        return book;
    }

    @Override
    public void close() {
        expirer.shutdown();
        journal.close();
    }

    @Override
    public void check() {
        journal.check();
    }

    @Override
    public ExchangeAdmin admin() {
        return admin;
    }

    @Override
    public ExchangeHistory history() {
        return journal.history();
    }

    void createSymbol(String symbol, int decimals, Currency currency) {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(currency, "currency");
        checkDecimals(decimals);
        journal.check();
        await(addSymbol(symbol, decimals, currency));
    }

    void setDecimals(String symbol, int decimals) {
        checkDecimals(decimals);
        journal.check();
        await(changeDecimals(symbol, decimals));
    }

    void setCurrency(String symbol, Currency currency) {
        Objects.requireNonNull(currency, "currency");
        journal.check();
        await(changeCurrency(symbol, currency));
    }

    void setPaused(String symbol, boolean paused) {
        journal.check();
        await(changePaused(symbol, paused));
    }

    void setPaused(boolean paused) {
        journal.check();
        await(changePaused(paused));
    }

    void setAnnouncement(String announcement) {
        journal.check();
        await(changeAnnouncement(announcement));
    }

    private static void checkDecimals(int decimals) {
        if (decimals < 0 || decimals > MAX_DECIMALS) throw new IllegalArgumentException("The decimals must be from 0 to " + MAX_DECIMALS);
    }

    private synchronized CompletableFuture<Void> changeDecimals(String symbol, int decimals) {
        getBook(symbol);
        this.decimals.put(symbol, decimals);
        return publish(new ExchangeUpdate.DecimalsChanged(symbol, decimals));
    }

    private synchronized CompletableFuture<Void> changeCurrency(String symbol, Currency currency) {
        getBook(symbol);
        currencies.put(symbol, currency);
        return publish(new ExchangeUpdate.CurrencyChanged(symbol, currency));
    }

    // Holding the book's lock too, so its operations are recorded and notified on the right side of the change
    private synchronized CompletableFuture<Void> changePaused(String symbol, boolean paused) {
        var book = getBook(symbol);
        synchronized (book) {
            book.setPaused(paused);
            return publish(new ExchangeUpdate.PausedChanged(symbol, paused));
        }
    }

    // The same, with every book
    private synchronized CompletableFuture<Void> changePaused(boolean paused) {
        return holding(symbols.values().iterator(), () -> {
            this.paused = paused;
            return publish(new ExchangeUpdate.ExchangeStatus(paused, announcement));
        });
    }

    private synchronized CompletableFuture<Void> changeAnnouncement(String announcement) {
        this.announcement = announcement;
        return publish(new ExchangeUpdate.ExchangeStatus(paused, announcement));
    }

    private static <T> T holding(Iterator<Book> books, Supplier<T> action) {
        if (!books.hasNext()) return action.get();
        synchronized (books.next()) {
            return holding(books, action);
        }
    }

    private CompletableFuture<Void> publish(ExchangeUpdate update) {
        return journal.append(new Journal.Entry(now(), update, List.of()), seq -> dispatcher.publish(update));
    }

    private synchronized CompletableFuture<Void> addSymbol(String symbol, int decimals, Currency currency) {
        if (symbols.containsKey(symbol)) {
            throw new SymbolExistsException(symbol);
        }

        addBook(symbol, decimals, currency);
        return publish(new ExchangeUpdate.SymbolCreated(symbol, decimals, currency, false));
    }

    @Override
    public synchronized List<String> symbols() {
        return List.copyOf(symbols.keySet());
    }

    @Override
    public synchronized TraderConnection connectTrader(String participant) {
        Objects.requireNonNull(participant, "participant");
        var connection = new TraderConnectionImpl(this, participant);
        traderView.add(connection);
        dispatcher.publish(new ExchangeUpdate.Connected(participant));
        return connection;
    }

    synchronized void disconnectTrader(TraderConnectionImpl connection) {
        traderView.remove(connection);
        dispatcher.publish(new ExchangeUpdate.Disconnected(connection.getParticipant()));
    }

    @Override
    public EventSubscription subscribe(Consumer<ExchangeEvent> consumer) {
        journal.check();
        var listener = exchangeView.listener(consumer);
        CompletableFuture<Void> started;
        synchronized (this) {
            var created = decimals.entrySet().stream()
                .map(s -> new ExchangeUpdate.SymbolCreated(s.getKey(), s.getValue(), currencies.get(s.getKey()), getBook(s.getKey()).isPaused())).toList();
            var status = new ExchangeUpdate.ExchangeStatus(paused, announcement);
            started = inOrder(seq -> exchangeView.start(listener, status, created));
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
            started = inOrder(seq -> subscribing.start().run());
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
            return new SubmitResult(orderId, RejectReason.UNKNOWN_SYMBOL, 0, List.of());
        }
        return result(orderId, book.submit(participant, orderId, order, now()));
    }

    SubmitResult replace(String participant, String symbol, long orderId, Long newQty, Long newPrice) {
        Objects.requireNonNull(symbol, "symbol");
        if (newPrice != null && newPrice <= 0) throw new IllegalArgumentException("price must be > 0: " + newPrice);
        journal.check();
        var book = findBook(symbol);
        if (book == null) {
            await(publish(List.of(new BookEvent.ReplaceRejected(symbol, participant, orderId, newQty, newPrice, RejectReason.UNKNOWN_SYMBOL))));
            return new SubmitResult(orderId, RejectReason.UNKNOWN_SYMBOL, 0, List.of());
        }
        return result(orderId, book.replace(participant, orderId, newQty, newPrice, now()));
    }

    private SubmitResult result(long orderId, Book.Submission submission) {
        await(submission.recorded());
        return new SubmitResult(orderId, submission.rejection(), submission.filled(), List.copyOf(submission.selfTrades()));
    }

    boolean cancel(String participant, String symbol, long orderId, CancelReason reason) {
        Objects.requireNonNull(symbol, "symbol");
        journal.check();
        var book = findBook(symbol);
        if (book == null) {
            await(publish(List.of(new BookEvent.CancelRejected(symbol, participant, orderId, RejectReason.UNKNOWN_SYMBOL))));
            return false;
        }
        var result = book.cancel(participant, orderId, reason);
        await(result.recorded());
        return result.ok();
    }

    List<Long> cancelAll(String participant, CancelReason reason) {
        return cancelAll(participant, books(), reason);
    }

    List<Long> cancelAll(String participant, String symbol, CancelReason reason) {
        return cancelAll(participant, List.of(getBook(symbol)), reason);
    }

    List<Long> clear(String symbol, CancelReason reason) {
        journal.check();
        var cancellation = getBook(symbol).clear(reason);
        await(cancellation.recorded());
        return cancellation.orderIds();
    }

    private List<Long> cancelAll(String participant, List<Book> books, CancelReason reason) {
        journal.check();
        var cancellations = books.stream().map(b -> b.cancelAll(participant, reason)).toList();
        cancellations.forEach(c -> await(c.recorded()));
        return cancellations.stream().flatMap(c -> c.orderIds().stream()).toList();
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

    synchronized List<Book> books() {
        return List.copyOf(symbols.values());
    }

    private synchronized Book findBook(String symbol) {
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
