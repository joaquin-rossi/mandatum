package mandatum.server;

import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;

// Sends messages to one client from its own thread, in order. The exchange delivers every event from
// a single thread, so it must never wait for a client: one that falls too far behind is dropped.
public final class Outbox<T> {
    public interface Sender<T> {
        void send(T message) throws IOException;
    }

    private static final int MAX_PENDING = 10_000;

    private final LinkedBlockingQueue<T> pending = new LinkedBlockingQueue<>(MAX_PENDING);
    private final Sender<T> sender;
    private final Runnable onFailure;
    private final Thread thread;

    // onFailure: the client is gone or too slow
    public Outbox(Sender<T> sender, Runnable onFailure) {
        this.sender = sender;
        this.onFailure = onFailure;
        this.thread = Thread.ofVirtual().name("outbox").start(this::sendLoop);
    }

    public void add(T message) {
        if (thread.isAlive() && !pending.offer(message)) {
            close();
            Thread.startVirtualThread(onFailure);
        }
    }

    public void close() {
        thread.interrupt();
    }

    private void sendLoop() {
        try {
            while (true) sender.send(pending.take());
        } catch (InterruptedException e) {
            // Closed
        } catch (IOException | RuntimeException e) {
            onFailure.run();
        }
    }
}
