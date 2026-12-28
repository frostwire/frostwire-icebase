package com.frostwire.icebase;

import java.util.function.Predicate;

// Android requires agreement. Swing also recognizes busy work with a shared caller.
final class UiSamples {
    private final Predicate<StackTraceElement[]> idle;
    private final boolean exact;

    UiSamples(Predicate<StackTraceElement[]> idle, boolean exact) {
        this.idle=idle;
        this.exact=exact;
    }

    String key;
    int matches;
    StackTraceElement[] common;

    void reset() { matches = 0; }

    boolean add(StackTraceElement[] frames) {
        if (frames==null || idle.test(frames)) { reset(); return false; }
        if (exact && !java.util.Arrays.equals(common,frames)) reset();
        common = matches++ == 0 || exact ? frames : shared(common, frames);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(8, common.length); i++) s.append(place(common[i])).append(';');
        key = s.toString();
        return matches >= 3;
    }

    private static String place(StackTraceElement f) { return f.getClassName() + '#' + f.getMethodName(); }

    static StackTraceElement[] shared(StackTraceElement[] a, StackTraceElement[] b) {
        StackTraceElement[] outer = StableStack.shared(a,b);
        // Only the event loop in common: one long queue of work. The last sample says more.
        return outer.length == 0 || (!application(outer) && application(b)) ? b : outer;
    }

    private static boolean application(StackTraceElement[] frames) {
        for (StackTraceElement f : frames)
            if (!f.getClassName().matches("(java|javax|sun|jdk|com\\.sun)\\..*")) return true;
        return false;
    }

}
