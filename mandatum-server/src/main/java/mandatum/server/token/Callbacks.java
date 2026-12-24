package mandatum.server.token;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

// What to run when something ends, by its id
public class Callbacks {
    private final Map<String, List<Runnable>> byId = new ConcurrentHashMap<>();

    // The returned action takes it back
    public Runnable add(String id, Runnable callback) {
        // Atomic with the removal in run(), so no callback is added to a list that already ran
        byId.compute(id, (i, callbacks) -> {
            if (callbacks == null) callbacks = new CopyOnWriteArrayList<>();
            callbacks.add(callback);
            return callbacks;
        });
        return () -> byId.computeIfPresent(id, (i, callbacks) -> {
            callbacks.remove(callback);
            return callbacks.isEmpty() ? null : callbacks;
        });
    }

    public void run(String id) {
        var callbacks = byId.remove(id);
        if (callbacks != null) callbacks.forEach(Runnable::run);
    }
}
