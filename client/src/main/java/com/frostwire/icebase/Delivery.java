package com.frostwire.icebase;

import java.nio.file.Files;
import java.nio.file.Path;

// Only the daemon handles retries and delivery.
final class Delivery {
    private final Transport transport;
    private final Spool spool;
    private final boolean preview;
    private long nextSend = Long.MIN_VALUE;
    private int retries;
    private String fallback;

    Delivery(Config config) throws Exception {
        transport = new Transport(config);
        spool = new Spool(config);
        preview = config.preview;
    }

    void cancel() { transport.cancel(); }

    void clear() {
        spool.clear();
        fallback = null;
        retries = 0;
        nextSend = Long.MIN_VALUE;
        transport.resume();
    }

    void defer(String json) throws Exception {
        if (preview) System.err.println(json);
        else spool.defer(json);
    }

    void store(String json) {
        if (preview) {
            System.err.println(json);
            return;
        }
        try { spool.save(json); }
        catch (Exception failure) { fallback = json; }
        if (retries == 0) nextSend = Long.MIN_VALUE;
    }

    boolean post(String json, boolean beat) {
        if (preview) {
            System.err.println(json);
            return true;
        }
        try { return transport.post(json, beat); }
        catch (Exception ignored) { return false; }
    }

    long deadline() { return preview ? Long.MAX_VALUE : nextSend; }

    void send(long now) {
        if (preview || now < nextSend) return;
        try {
            Path file = fallback == null ? spool.first() : null;
            String data = file == null ? fallback : spool.read(file);
            if (file == null && data == null) {
                nextSend = Long.MAX_VALUE;
                return;
            }
            if (data == null || transport.post(data, false)) {
                if (file != null) Files.deleteIfExists(file);
                else fallback = null;
                retries = 0;
                nextSend = now + 100;
                return;
            }
        } catch (Exception ignored) {}
        nextSend = System.nanoTime() / 1000000L + Limits.delay(retries);
        retries = Math.min(8, retries + 1);
    }
}
