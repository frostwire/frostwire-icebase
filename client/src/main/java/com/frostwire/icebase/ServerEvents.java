package com.frostwire.icebase;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

// Only the reporter daemon encodes events and touches the limits.
final class ServerEvents {
    private final Wire wire;
    private final Consumer<String> store;
    private final Map<String,Limits> limits = new HashMap<>();

    ServerEvents(Wire wire, Consumer<String> store) {
        this.wire = wire;
        this.store = store;
    }

    void send(String kind, StackTraceElement[] stack, long duration, Consumer<Json> fields) {
        java.util.StringJoiner frames = wire.frames(stack);
        if (frames.length() == 2 && !"process_stall".equals(kind)) return;
        if (!limits.computeIfAbsent(kind, k -> new Limits()).admit(Reporter.now(), frames.toString())) return;
        Json json = wire.report(kind).put("stack_frames", frames);
        if (duration > 0) json.put("stalled_ms", Math.min(duration, 86400000));
        if (fields != null) fields.accept(json);
        store.accept(json.toString());
    }

    int count() {
        int count = 0;
        for (Limits limit : limits.values()) {
            count += limit.count;
            limit.count = 0;
        }
        return count;
    }
}
