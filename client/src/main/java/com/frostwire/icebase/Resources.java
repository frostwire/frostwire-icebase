package com.frostwire.icebase;

import java.lang.ref.WeakReference;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReferenceArray;

// Each target is registered once, weakly, and sampled by the daemon.
final class Resources {
    private final AtomicReferenceArray<Watch> targets = new AtomicReferenceArray<>(64);
    private long next = Long.MIN_VALUE;

    abstract static class Watch extends WeakReference<Object> {
        long start;
        boolean reported;
        StableStack samples = new StableStack();

        Watch(Object target) { super(target); }

        void reset(long now) {
            reported = false;
            start = now;
            samples = new StableStack();
        }

        abstract void check(Object target, long now, ServerEvents events) throws Exception;
    }

    synchronized void add(Object target, boolean loop) {
        if (target == null) return;
        int empty = -1;
        for (int i=0;i<targets.length();i++) {
            Watch old = targets.get(i);
            if (old != null && old.get() == target) return;
            if (old == null || old.get() == null) empty = i;
        }
        if (empty >= 0) targets.set(empty, loop ? new Loop(target) : new PoolWatch(target));
    }

    void tick(long now, boolean reset, ServerEvents events) {
        if (!reset && now < next) return;
        next = now + 250;
        for (int i=0;i<targets.length();i++) {
            Watch watch = targets.get(i);
            Object target = watch == null ? null : watch.get();
            if (target == null) continue;
            try {
                if (reset) watch.reset(now);
                else watch.check(target,now,events);
            } catch (Throwable ignored) { targets.compareAndSet(i,watch,null); }
        }
    }

    private static final class Loop extends Watch implements Runnable {
        private volatile boolean pending;
        private long nextProbe = Long.MIN_VALUE;
        private WeakReference<Thread> owner;

        Loop(Object target) { super(target); }

        @Override public void run() {
            owner = new WeakReference<>(Thread.currentThread());
            pending = false;
        }

        @Override void check(Object target, long now, ServerEvents events) {
            if (!pending) {
                if (now < nextProbe) return;
                nextProbe = now + 1000;
                reset(now);
                pending = true;
                ((Executor)target).execute(this);
            } else if (!reported && now-start >= 1000 && owner != null) {
                Thread thread = owner.get();
                if (thread == null || !thread.isAlive()) return;
                StackTraceElement[] stack = thread.getStackTrace();
                if (samples.add(stack) && pending) {
                    reported = true;
                    events.send("blocked_event_loop",stack,now-start,null);
                }
            }
        }
    }
}
