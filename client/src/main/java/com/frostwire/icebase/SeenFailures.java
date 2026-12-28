package com.frostwire.icebase;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;

// Only the daemon visits application throwables. Identity avoids user equals/hashCode.
final class SeenFailures {
    private final ArrayDeque<WeakReference<Throwable>> recent = new ArrayDeque<>();

    boolean duplicate(Throwable failure) {
        Throwable[] chain = new Throwable[16];
        int length = 0;
        while (length < chain.length && failure != null) {
            for (WeakReference<Throwable> ref : recent) if (ref.get() == failure) return true;
            chain[length++] = failure;
            try { failure = failure.getCause(); } catch (Throwable ignored) { break; }
        }
        for (int i = 0; i < length; i++) {
            if (recent.size() == 256) recent.removeFirst();
            recent.addLast(new WeakReference<>(chain[i]));
        }
        return false;
    }
}
