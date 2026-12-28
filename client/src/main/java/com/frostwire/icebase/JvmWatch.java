package com.frostwire.icebase;

import java.lang.management.*;
import java.util.Arrays;
import java.util.List;

final class JvmWatch {
    private final ServerEvents events;
    private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
    private long nextCheck = Long.MIN_VALUE;
    private long start, wall, collections, millis;
    private final boolean debugging;

    JvmWatch(ServerEvents events) {
        this.events = events;
        boolean debug = false;
        try {
            for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments())
                if (arg.startsWith("-agentlib:jdwp") || arg.startsWith("-Xrunjdwp")) debug = true;
        } catch (Throwable ignored) {}
        debugging = debug;
    }

    void deadlocks(long now) {
        if (now < nextCheck) return;
        nextCheck = now + 60000;
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long[] ids = threads.isSynchronizerUsageSupported()
            ? threads.findDeadlockedThreads() : threads.findMonitorDeadlockedThreads();
        if (ids == null || ids.length == 0) return;
        // Report each distinct wait site, without thread ids, names or lock descriptions.
        for (ThreadInfo info : threads.getThreadInfo(Arrays.copyOf(ids, Math.min(32, ids.length)), 64))
            if (info != null) events.send("deadlock", info.getStackTrace(), 0,
                j -> j.put("deadlocked_threads", Math.min(1000000, ids.length)));
    }

    private long gc(boolean time) {
        long sum = 0;
        for (GarbageCollectorMXBean bean : collectors)
            sum += Math.max(0, time ? bean.getCollectionTime() : bean.getCollectionCount());
        return sum;
    }

    // Bracket just the timed poll. Transport, stack capture and disk access can all block.
    void arm() {
        collections = gc(false);
        millis = gc(true);
        wall = System.currentTimeMillis();
        start = Reporter.now();
    }

    static boolean late(long elapsed, long wallElapsed, boolean debugging) {
        return !debugging && elapsed >= 1100 && elapsed <= 120000 && Math.abs(elapsed - wallElapsed) <= 1000;
    }

    boolean wake() {
        long elapsed = Reporter.now() - start;
        if (!late(elapsed, System.currentTimeMillis() - wall, debugging)) return elapsed >= 1100;
        long time = Math.max(0, gc(true) - millis);
        long count = Math.max(0, gc(false) - collections);
        // A stack sampled after a JVM pause cannot identify the cause.
        events.send("process_stall", null, elapsed - 100, j -> j.put("gc_window_ms", elapsed)
            .put("gc_time_ms", Math.min(time, elapsed)).put("gc_count", Math.min(count, 1000000)));
        return true;
    }
}
