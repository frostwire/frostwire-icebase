package com.frostwire.icebase;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

final class Limits {
    private final Set<String> keys = new HashSet<>();
    private long window;

    int count;

    void reset() { keys.clear(); count = 0; }

    boolean admit(long now, String key) {
        if (keys.isEmpty() || now - window >= 60000) {
            window = now;
            keys.clear();
        }
        count = Math.min(1000, count + 1);
        return keys.size() < 10 && keys.add(key);
    }

    static long delay(int attempts) {
        long base = 1000L << Math.min(8, attempts);
        return base + ThreadLocalRandom.current().nextLong(base / 2);
    }
}
