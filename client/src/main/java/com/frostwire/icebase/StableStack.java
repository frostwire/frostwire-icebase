package com.frostwire.icebase;

import java.util.Arrays;

// Exact samples detect blocking. A much longer busy request may only share callers.
final class StableStack {
    private StackTraceElement[] previous;
    private int matches;
    private StackTraceElement[] common;
    private int observations;

    static StackTraceElement[] shared(StackTraceElement[] a, StackTraceElement[] b) {
        int n = 0;
        while (n < a.length && n < b.length) {
            StackTraceElement x = a[a.length-1-n], y = b[b.length-1-n];
            if (!x.getClassName().equals(y.getClassName()) || !x.getMethodName().equals(y.getMethodName())) break;
            n++;
        }
        return Arrays.copyOfRange(b,b.length-n,b.length);
    }

    StackTraceElement[] request(StackTraceElement[] frames, long elapsed, Config config) {
        if (add(frames)) return frames;
        if (frames.length == 0) {
            observations = 0;
            return null;
        }
        common = observations++ == 0 ? Arrays.copyOfRange(frames,Math.max(0,frames.length-512),frames.length)
            : shared(common,frames);
        if (observations < 3 || elapsed < 4L*config.requestThreshold) return null;
        for (StackTraceElement f : common) {
            String name = f.getClassName();
            if (name.startsWith("javax.servlet.") || name.startsWith("jakarta.servlet.")) return common;
            if (config.own(name)) return common;
        }
        return null;
    }

    boolean add(StackTraceElement[] frames) {
        if (frames == null || frames.length == 0) {
            matches = 0;
            previous = null;
            return false;
        }
        if (frames.length > 64) frames = Arrays.copyOf(frames, 64);
        if (!Arrays.equals(previous, frames)) {
            previous = frames;
            matches = 0;
        }
        return ++matches >= 3;
    }
}
