package com.frostwire.icebase;

import java.lang.reflect.*;
import java.util.concurrent.*;

final class FxWatch extends UiWatch {
    // Even after startup, runLater can wait on toolkit locks. Never wait for
    // it on the reporter, or start another worker if the first is stuck.
    private static final ThreadPoolExecutor posts = new ThreadPoolExecutor(0, 1, 2, TimeUnit.SECONDS,
        new SynchronousQueue<>(), task -> {
            Thread t = new Thread(null, task, "Icebase JavaFX", 256 * 1024);
            t.setDaemon(true);
            t.setContextClassLoader(null);
            return t;
        });

    private final Method runLater;
    private volatile boolean stopped;

    FxWatch(Config config) throws ReflectiveOperationException {
        super(config, "javafx.application.Platform.runLater", frames -> frames.length == 0);
        Class<?> platform;
        try {
            platform = Class.forName("javafx.application.Platform", false,
                Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException absent) {
            platform = Class.forName("javafx.application.Platform", false, FxWatch.class.getClassLoader());
        }
        runLater = platform.getMethod("runLater", Runnable.class);
    }

    @Override void post() {
        try { posts.execute(this::submit); }
        catch (RejectedExecutionException busy) { pending = false; }
    }

    private void submit() {
        try {
            runLater.invoke(null, (Runnable) () -> {
                edt = Thread.currentThread();
                pending = false;
            });
        } catch (InvocationTargetException failure) {
            // Before startup runLater throws. After exit it silently discards work.
            if (!(failure.getCause() instanceof IllegalStateException)) stopped = true;
            pending = false;
        } catch (Throwable unavailable) { stopped = true; }
    }

    String check(long now, Wire wire) throws Exception {
        if (stopped) return null;
        if (edt == null) {
            if (!pending) {
                pending = true;
                post();
            }
            return null;
        }
        if (!edt.isAlive()) {
            stopped = true;
            edt = null;
            return null;
        }
        return sample(now,wire);
    }
}
