package com.frostwire.icebase;

// Wall time includes deep sleep. A long gap in both clocks can be a frozen process.
final class Probe {
    private long start=-1, last, elapsed, next;
    private boolean reported;
    private final UiSamples samples = new UiSamples(frames -> frames.length==0 ||
        frames[0].getMethodName().equals("nativePollOnce"),true);

    boolean due(long now) { return start>=0 && !reported && now>=next && now-start>=5000; }

    StackTraceElement[] tick(long now,long real,boolean allowed,StackTraceElement[] frames) {
        if (!allowed || start<0 || now-last>1000 || Math.abs(real-elapsed-(now-last))>100) {
            start=now;
            samples.reset();
            next=now;
            reported=false;
        }
        last=now;
        elapsed=real;
        if (!allowed || !due(now)) return null;
        next=now+250;
        if (!samples.add(frames)) return null;
        reported=true;
        return samples.common;
    }
}
