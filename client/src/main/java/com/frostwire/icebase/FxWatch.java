package com.frostwire.icebase;

import java.lang.reflect.Method;

final class FxWatch extends UiWatch {
    private final Method runLater;
    private boolean stopped;

    FxWatch(Config config) throws ReflectiveOperationException {
        super(config, "javafx.application.Platform.runLater", frames -> false);
        Class<?> platform = Class.forName("javafx.application.Platform", false, FxWatch.class.getClassLoader());
        runLater = platform.getMethod("runLater", Runnable.class);
    }

    @Override void post() throws ReflectiveOperationException {
        runLater.invoke(null, (Runnable) () -> {
            edt = Thread.currentThread();
            pending = false;
        });
    }

    String check(long now, Wire wire) throws Exception {
        if (stopped) return null;
        if (edt == null) {
            // Before startup runLater throws. After exit it silently discards work.
            // Only an acknowledged probe identifies a live application thread.
            if (!pending) {
                pending = true;
                try { post(); }
                catch (java.lang.reflect.InvocationTargetException unavailable) {
                    pending = false;
                    if (!(unavailable.getCause() instanceof IllegalStateException)) throw unavailable;
                }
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
