package com.frostwire.icebase;

import java.lang.management.*;

final class Counters {
    private long collections, millis, process = -1, edt = -1;
    private int system = -1;

    Counters(Thread thread) {
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            collections += Math.max(0, gc.getCollectionCount());
            millis += Math.max(0, gc.getCollectionTime());
        }
        if (thread != null) edt = ManagementFactory.getThreadMXBean().getThreadCpuTime(thread.getId());
        try {
            com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
            process = os.getProcessCpuTime();
            double load = os.getSystemCpuLoad();
            if (load >= 0 && load <= 1) system = (int)(load * 100);
        } catch (Throwable ignored) {}
    }

    void append(Json json, Counters old, long elapsed) {
        long window = Math.min(3600000, Math.max(1, elapsed));
        json.put("gc_window_ms", window)
            .put("gc_count", Math.min(1000000, Math.max(0, collections - old.collections)))
            .put("gc_time_ms", Math.min(window, Math.max(0, millis - old.millis)));
        cpu(json, "process_cpu_ms", old.process, process, 14745600000L);
        cpu(json, "edt_cpu_ms", old.edt, edt, window);
        if (system >= 0) json.put("system_cpu_pct", system);
    }

    private static void cpu(Json json, String key, long before, long after, long max) {
        if (before >= 0 && after >= before) json.put(key, Math.min(max, (after - before) / 1000000));
    }
}
