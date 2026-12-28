package com.frostwire.icebase;

import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

final class Reporter implements Thread.UncaughtExceptionHandler {
    private final Config config;
    private final Wire wire;
    private final Delivery delivery;
    private final Limits crashes = new Limits(), stalls = new Limits();
    private volatile ArrayBlockingQueue<Throwable> queue = new ArrayBlockingQueue<>(32);
    private final Thread worker = new Thread(this::run, "Icebase");
    private final Thread hook = new Thread(this::finish, "Icebase shutdown");
    private final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
    private final String oom, overflow;
    private volatile byte[][] reserve = reserve();
    private volatile boolean enabled, closing, purge, exiting;
    private final AtomicReference<Throwable> emergency = new AtomicReference<>();
    private long nextBeat = Long.MIN_VALUE, nextProbe = Long.MIN_VALUE;
    private SwingWatch swing;
    private boolean watching;

    Reporter(Config config) throws Exception {
        this.config = config;
        wire = new Wire(config);
        delivery = new Delivery(config);
        // Resolve both classes while even the first instanceof can still allocate.
        oom = minimal(OutOfMemoryError.class.getName());
        overflow = minimal(StackOverflowError.class.getName());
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
        worker.setDaemon(true);
        worker.setUncaughtExceptionHandler((thread, error) -> {});
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            Thread.setDefaultUncaughtExceptionHandler(this);
            worker.start();
        } catch (Throwable failure) {
            stop();
            throw failure;
        }
    }

    @Override public void uncaughtException(Thread thread, Throwable error) {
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
        if (t == null || !enabled || closing || Thread.currentThread() == worker) return;
        if (t instanceof OutOfMemoryError || t instanceof StackOverflowError) {
            reserve = null;
            if (!emergency.compareAndSet(null, t)) queue.offer(t);
        } else queue.offer(t);
    }

    synchronized void enable(boolean on) {
        enabled = on;
        if (!on) {
            purge = true;
            queue = new ArrayBlockingQueue<>(32);
            emergency.set(null);
            delivery.cancel();
        }
    }

    void stop() {
        if (Thread.getDefaultUncaughtExceptionHandler() == this) Thread.setDefaultUncaughtExceptionHandler(previous);
        try { Runtime.getRuntime().removeShutdownHook(hook); } catch (Throwable ignored) {}
        finish();
    }

    private void finish() {
        exiting = Thread.currentThread() == hook;
        closing = true;
        if (!exiting) delivery.cancel();
        if (Thread.currentThread() != worker) {
            try { worker.join(1500); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private void run() {
        for (;;) {
            try {
                if (purge) {
                    purge = false;
                    delivery.clear();
                    crashes.reset();
                    stalls.reset();
                    nextBeat = Long.MIN_VALUE;
                    swing = null;
                    watching = false;
                }
                ArrayBlockingQueue<Throwable> batch = queue;
                if (purge) continue;
                Throwable t = emergency.getAndSet(null);
                if (t == null) t = closing ? batch.poll() : batch.poll(100, TimeUnit.MILLISECONDS);
                if (batch != queue) continue;
                if (enabled && t != null) capture(t);
                if (closing) {
                    if (queue.isEmpty() && emergency.get() == null && !purge) {
                        if (enabled && exiting) {
                            delivery.send(now());
                            if (crashes.count + stalls.count > 0) heartbeat();
                        }
                        return;
                    }
                    continue;
                }
                if (enabled) tick(now());
            } catch (Throwable ignored) {
                if (closing) return;
            }
        }
    }

    private void capture(Throwable t) {
        String json;
        if (t instanceof OutOfMemoryError) json = oom;
        else if (t instanceof StackOverflowError) json = overflow;
        else json = wire.crash(t);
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

    private static long now() { return System.nanoTime() / 1000000L; }

    private void store(String json) {
        if (enabled && !purge) delivery.store(json);
    }

    private void heartbeat() {
        if (delivery.beat(wire.beat(crashes.count, watching ? stalls.count : -1)))
            crashes.count = stalls.count = 0;
    }

    private void tick(long now) {
        if (now >= nextProbe && !config.swing.equals("false")) {
            nextProbe = now + 250;
            try {
                if (swing == null) swing = new SwingWatch(config);
                // Looking for a user interface lists every thread. A server has many and no window.
                if (!swing.watching()) nextProbe = now + 2000;
                String json = swing.check(now, wire);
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
