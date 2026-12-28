package com.frostwire.icebase;

final class ActivityState {
    private int started;
    private boolean working, rotate;
    private long idle;

    synchronized boolean foreground() { return started>0; }
    synchronized boolean active() { return working || started>0; }

    synchronized void activity(int delta,long now) {
        boolean before=active();
        started=Math.max(0,started+delta);
        change(before,now);
    }

    synchronized void working(boolean value,long now) {
        boolean before=active();
        working=value;
        change(before,now);
    }

    private void change(boolean before,long now) {
        if (before && !active()) idle=now;
        if (!before && active() && idle>0 && now-idle>=1800000) rotate=true;
    }

    synchronized boolean takeRotation() {
        boolean result=rotate;
        rotate=false;
        return result;
    }
}
