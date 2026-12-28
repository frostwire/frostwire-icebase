package com.frostwire.icebase;

import android.os.*;

final class MainWatch {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Probe probe = new Probe();
    private volatile boolean pending;

    void check(boolean foreground) {
        long now=SystemClock.uptimeMillis(), elapsed=SystemClock.elapsedRealtime();
        boolean allowed=foreground && !Debug.isDebuggerConnected() && !Debug.waitingForDebugger();
        if (!allowed || !pending) {
            probe.tick(now,elapsed,false,null);
            if (allowed && !pending) {
                pending=true;
                if (!main.post(() -> pending=false)) pending=false;
            }
            return;
        }
        StackTraceElement[] stack=probe.due(now) ? main.getLooper().getThread().getStackTrace() : null;
        StackTraceElement[] common=probe.tick(now,elapsed,true,stack);
        if (common!=null && pending) Icebase.reportStall("other",common,null);
    }
}
