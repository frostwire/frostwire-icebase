package com.frostwire.icebase;

import java.awt.*;

final class SwingWatch extends UiWatch {
    private final boolean requested;
    private final boolean headless = GraphicsEnvironment.isHeadless();

    SwingWatch(Config config) {
        super(config, "java.awt.event.InvocationEvent", SwingWatch::waiting);
        requested = config.swing.equals("true");
    }

    boolean watching() { return requested || edt != null; }

    boolean active() { return !headless && edt != null; }

    private static Thread dispatchThread() {
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        while (group.getParent() != null) group = group.getParent();
        Thread[] threads = new Thread[Math.min(4096, group.activeCount() + 32)];
        int n = group.enumerate(threads);
        for (int i = 0; i < n; i++)
            if (threads[i].getClass().getName().equals("java.awt.EventDispatchThread")) return threads[i];
        return null;
    }

    private void probe() {
        try {
            edt = Thread.currentThread();
            visible = false;
            for (Window w : Window.getWindows()) if (w.isDisplayable()) { visible = true; break; }
        } catch (Throwable ignored) {}
        finally { pending = false; }
    }

    @Override void post() { EventQueue.invokeLater(this::probe); }

    String check(long now, Wire wire) throws Exception {
        if (headless) return null;
        if (edt == null || !edt.isAlive()) {
            edt = dispatchThread();
            if (edt == null && (!requested || last != 0)) return null;
            pending = false;
            last = 0;
        }
        return sample(now,wire);
    }

    // Idle, or a modal dialog's own event loop, which keeps handling events.
    static boolean waiting(StackTraceElement[] frames) {
        for (StackTraceElement f : frames) {
            String c = f.getClassName(), m = f.getMethodName();
            if ((c.equals("java.awt.EventQueue") && m.startsWith("getNextEvent"))
                || (c.equals("java.awt.Dialog") && m.equals("show"))
                || c.endsWith("WaitDispatchSupport") || c.endsWith("SecondaryLoop")) return true;
        }
        return false;
    }
}
