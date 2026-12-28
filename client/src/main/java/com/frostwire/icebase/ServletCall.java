package com.frostwire.icebase;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.IntSupplier;

// No request object or metadata crosses the wire boundary.
final class ServletCall {
    private final Requests requests;
    private Requests.Call call;
    private final IntSupplier status;

    ServletCall(Requests requests, Supplier<String> path, Supplier<String> upgrade,
                Supplier<String> accept, BooleanSupplier async, Supplier<String> content, IntSupplier status) {
        this.requests = requests;
        this.status = status;
        try {
            if (requests.patterns() && requests.excluded(path.get())) return;
            if (websocket(upgrade.get()) || stream(accept.get()) || async.getAsBoolean()) return;
            call = requests.begin(() -> async.getAsBoolean() || stream(content.get()));
        } catch (Throwable ignored) {}
    }

    static boolean websocket(String value) {
        if (value == null || value.length() > 4096) return false;
        for (int from=0; from<value.length();) {
            int end = value.indexOf(',',from);
            if (end < 0) end = value.length();
            if ("websocket".equalsIgnoreCase(value.substring(from,end).trim())) return true;
            from = end+1;
        }
        return false;
    }

    private static boolean stream(String value) {
        if (value == null) return false;
        if (value.length() > 4096) return true;
        for (int i = 0; i <= value.length()-17; i++)
            if (value.regionMatches(true,i,"text/event-stream",0,17)) return true;
        return false;
    }

    static final String KEY = ServletCall.class.getName();
    private volatile Throwable observed;

    private boolean done;
    volatile boolean escaped, async;

    void destroyed() {
        // Jetty leaves the original dispatch before entering the error page.
        if (!async && (!escaped || status.getAsInt() >= 400)) finish(null);
    }

    void remember(Throwable error) {
        if (error != null && observed == null) observed = error;
    }

    void detach() { requests.detach(call); }

    synchronized void finish(Throwable failure) {
        if (done) return;
        done = true;
        boolean error = false;
        try {
            int code = status.getAsInt();
            Throwable cause = observed == null ? failure : observed;
            error = code >= 500
                && !Disconnect.matches(cause) && (failure == cause || !Disconnect.matches(failure));
            if (error && cause != null && requests == Icebase.requests()) Icebase.report(cause);
        } catch (Throwable ignored) {}
        requests.end(call,error);
    }
}
