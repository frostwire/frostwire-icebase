package com.frostwire.icebase;

import java.util.*;

final class Stall {
    final String event;
    final StackTraceElement[] stack;
    final Map<String,?> measurements;
    final int missed;

    Stall(String event, StackTraceElement[] stack, Map<String,?> measurements, int missed) {
        this.event = event;
        this.stack = stack==null ? null : Arrays.copyOf(stack,Math.min(stack.length,512));
        this.measurements = measurements;
        this.missed = missed;
    }

    String encode(Wire wire, Limits limits) {
        if (missed>0) return limits.distinct(Reporter.now(),"watchdog") ?
            wire.report("watchdog").put("missed_heartbeats",missed).toString() : null;
        StringJoiner frames = wire.frames(stack);
        if (!limits.distinct(Reporter.now(),event+"|"+frames)) return null;
        Json json = wire.report("strictmode").put("violation_class",wire.tagged(event))
            .put("violation_count",1).put("stack_frames",frames);
        wire.map(json,stack,null);
        try { Fields.measurements(json,measurements); } catch (Throwable ignored) {}
        return json.toString();
    }
}
