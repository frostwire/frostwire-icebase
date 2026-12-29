package com.frostwire.icebase;

import java.lang.management.*;
import java.util.*;

final class Counters {
    private long collections, millis, process = -1, edt = -1;
    private boolean gcAvailable;
    private int system = -1;

    Counters(Thread thread) {
        try {
            for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                collections += Math.max(0, gc.getCollectionCount());
                millis += Math.max(0, gc.getCollectionTime());
            }
            gcAvailable = true;
            if (thread != null) edt = ManagementFactory.getThreadMXBean().getThreadCpuTime(thread.getId());
        } catch (LinkageError | RuntimeException unavailable) { return; }
        try {
            com.sun.management.OperatingSystemMXBean os =
                (com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
            process = os.getProcessCpuTime();
            double load = os.getSystemCpuLoad();
            if (load >= 0 && load <= 1) system = (int)(load * 100);
        } catch (Throwable ignored) {}
    }

    void append(Json json, Counters old, long elapsed) {
        Map<String,Object> values=new HashMap<>();
        if (gcAvailable && old.gcAvailable) {
            long window=Math.max(1,elapsed);
            values.put("gc_window_ms",window);
            values.put("gc_count",Math.max(0,collections-old.collections));
            values.put("gc_time_ms",Math.min(window,Math.max(0,millis-old.millis)));
        }
        cpu(values,"process_cpu_ms",old.process,process);
        cpu(values,"edt_cpu_ms",old.edt,edt);
        if (system>=0) values.put("system_cpu_pct",system);
        Fields.measurements(json,values);
    }

    private static void cpu(Map<String,Object> values,String key,long before,long after) {
        if (before>=0 && after>=before) values.put(key,(after-before)/1000000);
    }
}
