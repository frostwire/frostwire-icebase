package com.frostwire.icebase;

import java.util.function.Predicate;

// One outstanding probe per event loop. Only the UI thread acknowledges it.
abstract class UiWatch {
    private final int threshold;
    private final String event;
    private final UiSamples samples;
    volatile Thread edt;
    volatile boolean pending, visible = true;
    long last;
    private boolean reported;
    private long wall, posted, waited;
    private Counters baseline;

    UiWatch(Config config, String event, Predicate<StackTraceElement[]> idle) {
        threshold = config.threshold;
        this.event = event;
        samples = new UiSamples(idle,false);
    }

    abstract void post() throws Exception;

    String key() { return samples.key; }
    void excludeWait(long ms) { waited += ms; }

    enum Gap { NORMAL, WAKE, PROCESS_STALL }

    static Gap classify(long gap, long wallGap, long threshold) {
        if (Math.abs(wallGap - gap) > 1000 || gap > 120000) return Gap.WAKE;
        return gap >= threshold ? Gap.PROCESS_STALL : Gap.NORMAL;
    }

    String sample(long now, Wire wire) throws Exception {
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
            return strict(wire, "process-stall:" + event, null, now);
        }
        if (!pending) {
            // Let AWT shut down when the last window closes.
            if (!reset && !visible && now - posted < 2000) return null;
            baseline = new Counters(edt);
            posted = now;
            samples.reset();
            reported = false;
            pending = true;
            post();
            return null;
        }
        if (reported || now - posted < threshold || edt == null) return null;
        StackTraceElement[] frames = edt.getStackTrace();
        if (!samples.add(frames) || !pending || !edt.isAlive()) return null;
        reported = true;
        frames = samples.common;
        if (frames.length == 0) return wire.report("watchdog")
            .put("missed_heartbeats", Math.min(100, (now - posted) / threshold)).toString();
        String tag = "";
        for (StackTraceElement f : frames)
            if (f.getClassName().endsWith("RenderQueue")) tag = "render-queue:";
        return strict(wire, tag + event, frames, now);
    }

    private String strict(Wire wire, String event, StackTraceElement[] frames, long now) {
        Json json = wire.report("strictmode").put("violation_class", wire.tagged(event))
            .put("violation_count", Math.max(1, samples.matches)).put("stack_frames", wire.frames(frames));
        new Counters(edt).append(json, baseline, now - posted);
        return json.toString();
    }

}
