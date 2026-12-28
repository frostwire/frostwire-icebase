package com.frostwire.icebase;

import java.lang.Thread.UncaughtExceptionHandler;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.Map.Entry;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

// The default handler is already process-wide. Share only JDK objects across WAR loaders.
// Each deployment prepares its own thread so a handoff releases the old loader.
final class Workers implements UncaughtExceptionHandler, Runnable,
        Supplier<CopyOnWriteArrayList<Entry<Thread,UncaughtExceptionHandler>>> {
    private static final String LOCK = Workers.class.getName().intern();
    private final Reporter reporter;
    final Thread thread;
    private UncaughtExceptionHandler previous;
    private CopyOnWriteArrayList<Entry<Thread,UncaughtExceptionHandler>> group;

    Workers(Reporter reporter) {
        this.reporter = reporter;
        thread = new Thread(this::loop,"Icebase");
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((t,e) -> {});
    }

    @Override public CopyOnWriteArrayList<Entry<Thread,UncaughtExceptionHandler>> get() { return group; }

    @SuppressWarnings("unchecked")
    void join() {
        synchronized (LOCK) {
            UncaughtExceptionHandler current = Thread.getDefaultUncaughtExceptionHandler();
            if (current instanceof Supplier && current.getClass().getName().equals(LOCK)) {
                group = (CopyOnWriteArrayList<Entry<Thread,UncaughtExceptionHandler>>)((Supplier<?>)current).get();
            } else {
                group = new CopyOnWriteArrayList<>();
                group.add(new SimpleImmutableEntry<>(null,current));
            }
            // Resolve the predecessor before an exhausted VM enters the handler.
            previous = group.get(0).getValue();
            group.add(new SimpleImmutableEntry<>(thread,this));
            if (group.size()==2) {
                Thread.setDefaultUncaughtExceptionHandler(this);
                thread.start();
            }
        }
    }

    void leave() {
        synchronized (LOCK) {
            if (group == null) return;
            boolean leader = group.get(1).getValue()==this;
            group.removeIf(entry -> entry.getValue()==this);
            reporter.finish();
            if (!leader) return;
            Entry<Thread,UncaughtExceptionHandler> next = group.get(group.size()>1 ? 1 : 0);
            if (Thread.getDefaultUncaughtExceptionHandler()==this)
                Thread.setDefaultUncaughtExceptionHandler(next.getValue());
            if (next.getKey()!=null) next.getKey().start();
        }
    }

    private void loop() {
        while (reporter.step(true)) {
            if (group==null || group.size() <= 2) continue;
            try {
                for (Entry<Thread,UncaughtExceptionHandler> peer : group)
                    if (peer.getKey()!=null && peer.getValue()!=this) ((Runnable)peer.getValue()).run();
            } catch (Throwable ignored) {}
        }
    }

    private boolean finished;

    @Override public synchronized void run() {
        if (!finished) finished = !reporter.step(false);
    }

    // A follower has no running thread to join when its application stops.
    synchronized void drain() {
        while (!finished) run();
    }

    @Override public void uncaughtException(Thread thread, Throwable error) {
        if (group.size() > 2) try {
            ClassLoader loader = thread.getContextClassLoader();
            for (Entry<Thread,UncaughtExceptionHandler> peer : group)
                if (peer.getKey()!=null && peer.getValue()!=this && peer.getValue().getClass().getClassLoader()==loader) {
                    peer.getValue().uncaughtException(thread,error);
                    return;
                }
        } catch (Throwable ignored) {}
        reporter.uncaught(thread,error,previous);
    }
}
