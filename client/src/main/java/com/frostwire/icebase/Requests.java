package com.frostwire.icebase;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

final class Requests {
    private static final int SIZE = 8192;
    private final AtomicReferenceArray<Call> slots = new AtomicReferenceArray<>(SIZE);
    private final AtomicLong completed = new AtomicLong(), failed = new AtomicLong(), stuck = new AtomicLong();
    private final Config config;
    private int cursor;
    private long next = Long.MIN_VALUE, resumed = Long.MIN_VALUE;

    Requests(Config config) { this.config = config; }

    static final class Call {
        final Thread thread = Thread.currentThread();
        final long start = Reporter.now();
        final BooleanSupplier streaming;
        int index;
        StableStack samples;

        Call(BooleanSupplier streaming) { this.streaming = streaming; }
    }

    boolean excluded(String path) {
        if (path == null || path.length() > 8192) return true;
        for (String pattern : config.exclude) {
            if (pattern.endsWith("*") ? path.regionMatches(0,pattern,0,pattern.length()-1) : path.equals(pattern))
                return true;
        }
        return false;
    }

    boolean patterns() { return config.exclude.length != 0; }

    Call begin(BooleanSupplier streaming) {
        Call call = new Call(streaming);
        int index = ThreadLocalRandom.current().nextInt(SIZE);
        for (int i = 0; i < 4; i++) {
            call.index = (index+i) & (SIZE-1);
            if (slots.compareAndSet(call.index,null,call)) return call;
        }
        return null;
    }

    void detach(Call call) {
        if (call != null) slots.compareAndSet(call.index,call,null);
    }

    void end(Call call, boolean error) {
        detach(call);
        completed.incrementAndGet();
        if (error) failed.incrementAndGet();
    }

    void beat(Json json) {
        json.put("requests", take(completed)).put("failed_requests", take(failed))
            .put("stuck_requests", take(stuck));
    }

    private static long take(AtomicLong value) { return Math.min(1000000000, value.getAndSet(0)); }

    void resume(long now) { resumed = now; }

    void sample(long now, ServerEvents events) {
        if (now < next) return;
        next = now + 250;
        int budget = 32;
        for (int i = 0; i < SIZE && budget > 0; i++) {
            int index = cursor++ & (SIZE-1);
            Call call = slots.get(index);
            if (call == null || now - Math.max(call.start,resumed) < config.requestThreshold) continue;
            budget--;
            try {
                if (call.streaming.getAsBoolean()) {
                    slots.compareAndSet(index,call,null);
                    continue;
                }
                if (call.samples == null) call.samples = new StableStack();
                StackTraceElement[] frames = call.thread.getStackTrace();
                frames = call.samples.request(frames,now-Math.max(call.start,resumed),config);
                if (frames != null && slots.compareAndSet(index,call,null)) {
                    stuck.incrementAndGet();
                    events.send("stuck_request", frames, now - call.start, null);
                }
            } catch (Throwable ignored) { slots.compareAndSet(index,call,null); }
        }
    }
}
