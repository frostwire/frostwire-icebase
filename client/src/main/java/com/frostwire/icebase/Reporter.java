package com.frostwire.icebase;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

final class Reporter {
    boolean managed;
    private final Config config;
    private final Wire wire;
    private final Delivery delivery;
    private final Limits crashes = new Limits(), stalls = new Limits();
    private volatile ArrayBlockingQueue<Throwable> queue = new ArrayBlockingQueue<>(32);
    private final Workers workers = new Workers(this);
    private final Thread hook = new Thread(this::finish, "Icebase shutdown");
    private final String oom, overflow;
    private volatile byte[][] reserve = reserve();
    private volatile boolean enabled, closing, purge, exiting;
    private final AtomicReference<Throwable> emergency = new AtomicReference<>();
    private long nextBeat = Long.MIN_VALUE, nextProbe = Long.MIN_VALUE;
    private SwingWatch swing;
    private boolean watching;
    private ServerEvents events;
    private JvmWatch jvm;
    volatile Resources resources;
    private volatile Requests requests;
    private SeenFailures seen = new SeenFailures();

    Requests requests() { return enabled && !closing ? requests : null; }

    Reporter(Config config) throws Exception {
        this.config = config;
        resources = config.server ? new Resources() : null;
        wire = new Wire(config);
        delivery = new Delivery(config);
        // Resolve both classes while even the first instanceof can still allocate.
        oom = minimal(OutOfMemoryError.class.getName());
        overflow = minimal(StackOverflowError.class.getName());
        if (config.server && config.enabled) requests = new Requests(config);
        enabled = config.enabled;
        purge = !enabled;
    }

    // G1 can only allocate again once a whole region is free, 1 MB or more.
    // Small blocks are packed together with everything else, so freeing them is enough.
    private static byte[][] reserve() { return new byte[32][64 * 1024]; }

    private String minimal(String type) {
        return wire.report("crash").put("exception_class", type).put("stack_frames", new StringBuilder("[]")).toString();
    }

    void start() throws Throwable {
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            workers.join();
        } catch (Throwable failure) {
            stop();
            throw failure;
        }
    }

    void uncaught(Thread thread, Throwable error, Thread.UncaughtExceptionHandler previous) {
        try { offer(error); } catch (Throwable ignored) {}
        if (previous != null) previous.uncaughtException(thread, error);
        else {
            // What Java prints without a default handler.
            try {
                System.err.print("Exception in thread \"" + thread.getName() + "\" ");
                error.printStackTrace();
            } catch (Throwable ignored) {}
        }
    }

    void offer(Throwable t) {
        if (t == null || !enabled || closing || Thread.currentThread() == workers.thread) return;
        if (t instanceof OutOfMemoryError || t instanceof StackOverflowError) {
            reserve = null;
            if (!emergency.compareAndSet(null, t)) queue.offer(t);
        } else queue.offer(t);
    }

    // An agent or main method can start before the container initializes.
    synchronized void web() {
        if (!config.automatic || resources != null) return;
        if (enabled) requests = new Requests(config);
        resources = new Resources();
    }

    synchronized void enable(boolean on) {
        if (on && resources != null && requests == null) requests = new Requests(config);
        enabled = on;
        if (!on) {
            requests = null;
            purge = true;
            queue = new ArrayBlockingQueue<>(32);
            emergency.set(null);
            delivery.cancel();
        }
    }

    void stop() {
        try { Runtime.getRuntime().removeShutdownHook(hook); }
        catch (IllegalStateException shutdown) { return; }
        catch (Throwable ignored) {}
        workers.leave();
    }

    void finish() {
        exiting = Thread.currentThread() == hook;
        closing = true;
        if (!exiting) delivery.cancel();
        if (workers.thread.getState() == Thread.State.NEW) workers.drain();
        else if (Thread.currentThread() != workers.thread) {
            try { workers.thread.join(1500); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    boolean step(boolean wait) {
        try {
            if (purge) {
                purge = false;
                delivery.clear();
                crashes.reset();
                stalls.reset();
                nextBeat = Long.MIN_VALUE;
                swing = null;
                jvm = null;
                if (resources != null) resources.tick(now(),true,events);
                events = null;
                seen = new SeenFailures();
                watching = false;
            }
            ArrayBlockingQueue<Throwable> batch = queue;
            if (purge) return true;
            Throwable t = emergency.getAndSet(null);
            if (t == null && !closing && wait) {
                if (jvm != null) try { jvm.arm(); } catch (Throwable ignored) { jvm = null; }
                t = batch.poll(100, TimeUnit.MILLISECONDS);
                if (jvm != null && enabled && !purge) try {
                    Requests active = requests;
                    if (jvm.wake() && active != null) {
                        active.resume(now());
                        resources.tick(now(),true,events);
                    }
                } catch (Throwable ignored) {}
            } else if (t == null) t = batch.poll();
            if (batch != queue) return true;
            if (enabled && t != null) capture(t);
            if (closing) {
                if (queue.isEmpty() && emergency.get() == null && !purge) {
                    if (enabled && exiting) {
                        delivery.send(now());
                        if (resources != null || crashes.count + stalls.count > 0) heartbeat();
                    }
                    return false;
                }
                return true;
            }
            if (enabled) tick(now());
        } catch (Throwable ignored) {
            if (closing) return false;
        }
        return true;
    }

    private void capture(Throwable t) {
        String json;
        if (t instanceof OutOfMemoryError) json = oom;
        else if (t instanceof StackOverflowError) json = overflow;
        else {
            if (resources != null && seen.duplicate(t)) return;
            json = wire.crash(t);
        }
        // Group by type, frames and cause, excluding timestamps and the nonce.
        String key = json == oom || json == overflow ? json : json.substring(json.indexOf("\"exception_class\""));
        boolean admitted = false;
        for (int i = 0; i < 5; i++) {
            try {
                if (admitted || (admitted = crashes.admit(now(), key))) store(json);
                return;
            } catch (OutOfMemoryError full) {
                // The thread that ran out may still be letting go of its memory.
                reserve = null;
                LockSupport.parkNanos(20000000L);
            }
        }
    }

    static long now() { return System.nanoTime() / 1000000L; }

    private void store(String json) {
        if (enabled && !purge) delivery.store(json);
    }

    private void heartbeat() {
        if (events != null) stalls.count = Math.min(1000, stalls.count + events.count());
        if (delivery.beat(wire.beat(crashes.count, watching || resources != null ? stalls.count : -1, requests)))
            crashes.count = stalls.count = 0;
    }

    private void tick(long now) {
        if (resources != null) {
            if (events == null) {
                events = new ServerEvents(wire, this::store);
                try { jvm = new JvmWatch(events); } catch (Throwable ignored) {}
            }
            Requests active = requests;
            resources.tick(now,false,events);
            if (active != null) active.sample(now,events);
            if (jvm != null) try { jvm.deadlocks(now); } catch (Throwable ignored) {}
        }
        if ((resources == null || config.swing.equals("true")) && now >= nextProbe && !config.swing.equals("false")) {
            nextProbe = now + 250;
            try {
                if (swing == null) swing = new SwingWatch(config);
                String json = swing.check(now, wire);
                // Only back off if this pass did not discover an EDT.
                if (!swing.watching()) nextProbe = now + 2000;
                watching |= swing.active();
                if (json != null && stalls.admit(now, swing.key())) store(json);
            } catch (Throwable ignored) { nextProbe = now + 30000; }
        }
        if (now >= nextBeat && enabled && !purge && !closing) {
            nextBeat = now + 60000;
            heartbeat();
            if (reserve == null) reserve = reserve();
        }
        if (enabled && !purge && !closing) delivery.send(now);
        // Network delays on our one daemon are not process stalls.
        if (swing != null) swing.excludeWait(now() - now);
    }
}
