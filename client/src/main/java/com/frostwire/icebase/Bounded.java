package com.frostwire.icebase;

import java.util.concurrent.*;

// A hung application callback must not strand the reporter or grow an unbounded backlog.
final class Bounded {
    private static final ThreadLocal<Boolean> inside = new ThreadLocal<>();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task,"Icebase callback");
            thread.setDaemon(true);
            thread.setContextClassLoader(null);
            return thread;
        });

    Bounded() { executor.allowCoreThreadTimeOut(true); }

    static boolean callback() { return inside.get()!=null; }

    <T> T call(Callable<T> task, long millis, T fallback) {
        Future<T> result = null;
        try {
            result = executor.submit(() -> {
                inside.set(true);
                try { return task.call(); }
                finally { inside.remove(); }
            });
            return result.get(millis, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            if (result!=null) {
                result.cancel(true);
                executor.purge();
            }
            return fallback;
        }
    }
}
