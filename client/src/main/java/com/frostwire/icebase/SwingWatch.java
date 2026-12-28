package com.frostwire.icebase;

import java.awt.*;

final class SwingWatch {
    private final int threshold;
    private final boolean requested;
    private final boolean headless = GraphicsEnvironment.isHeadless();
    private volatile Thread edt;
    private volatile boolean pending, visible;
    private boolean reported;
    private long last, wall, posted;
    private Counters baseline;
    private final UiSamples samples = new UiSamples(SwingWatch::waiting,false);
    private long waited;

    String key() { return samples.key; }

    void excludeWait(long ms) { waited += ms; }

    SwingWatch(Config config) {
        threshold = config.threshold;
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

    enum Gap { NORMAL, WAKE, PROCESS_STALL }

    static Gap classify(long gap, long wallGap, long threshold) {
        if (Math.abs(wallGap - gap) > 1000 || gap > 120000) return Gap.WAKE;
        return gap >= threshold ? Gap.PROCESS_STALL : Gap.NORMAL;
    }

    String check(long now, Wire wire) {
        if (headless) return null;
        if (edt == null || !edt.isAlive()) {
            edt = dispatchThread();
            if (edt == null && (!requested || last != 0)) return null;
            pending = false;
            last = 0;
        }
        long clock = System.currentTimeMillis();
        long gap = now - last - waited;
        long wallGap = clock - wall - waited;
        Gap delay = classify(gap, wallGap, threshold);
        boolean reset = last == 0 || delay == Gap.WAKE;
        waited = 0;
        last = now;
        wall = clock;
        if (reset) {
            posted = now;
            samples.reset();
            if (pending) baseline = new Counters(edt);
        } else if (!reported && delay == Gap.PROCESS_STALL) {
            reported = true;
            samples.key = "process-stall";
            return strict(wire, "process-stall:java.awt.event.InvocationEvent", null, now);
        }
        if (!pending) {
            // Let AWT shut down when the last window closes.
            if (!reset && !visible && now - posted < 2000) return null;
            baseline = new Counters(edt);
            posted = now;
            samples.reset();
            reported = false;
            pending = true;
            EventQueue.invokeLater(this::probe);
            return null;
        }
        if (reported || now - posted < threshold || edt == null) return null;
        StackTraceElement[] frames = edt.getStackTrace();
        if (!samples.add(frames) || !pending) return null;
        reported = true;
        frames = samples.common;
        if (frames.length == 0) return wire.report("watchdog")
            .put("missed_heartbeats", Math.min(100, (now - posted) / threshold)).toString();
        String tag = "";
        for (StackTraceElement f : frames)
            if (f.getClassName().endsWith("RenderQueue")) tag = "render-queue:";
        return strict(wire, tag + "java.awt.event.InvocationEvent", frames, now);
    }

    private String strict(Wire wire, String event, StackTraceElement[] frames, long now) {
        Json json = wire.report("strictmode").put("violation_class", wire.tagged(event))
            .put("violation_count", Math.max(1, samples.matches)).put("stack_frames", wire.frames(frames));
        new Counters(edt).append(json, baseline, now - posted);
        return json.toString();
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
