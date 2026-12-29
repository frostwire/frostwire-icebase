package com.frostwire.icebase;

import java.util.concurrent.atomic.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

final class Reporter {
    private static final String TEST_STATE = "com.frostwire.icebase.testState";
    private boolean testPending;
    boolean managed;
    private final Config config;
    private final Wire wire;
    private final Delivery delivery;
    private final Limits crashes = new Limits(), stalls = new Limits();
    private volatile ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(32);
    private final Workers workers = new Workers(this);
    private final Thread hook = new Thread(this::finish, "Icebase shutdown");
    private final Emergency minimal;
    private final Bounded callbacks = new Bounded(), fatalEncoder = new Bounded();
    private volatile AtomicInteger external = new AtomicInteger();
    private volatile boolean detector;
    private volatile byte[][] reserve = reserve();
    private volatile boolean enabled, closing, purge, exiting;
    private final AtomicReference<Throwable> emergency = new AtomicReference<>();
    private long lastBeat = Long.MIN_VALUE, nextProbe = Long.MIN_VALUE;
    private int beatFailures;
    private SwingWatch swing;
    private FxWatch fx;
    private long nextFx = Long.MIN_VALUE;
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
        minimal = new Emergency(wire);
        if (config.server && config.enabled) requests = new Requests(config);
        enabled = config.enabled;
        purge = !enabled;
    }

    // G1 can only allocate again once a whole region is free, 1 MB or more.
    // Small blocks are packed together with everything else, so freeing them is enough.
    private static byte[][] reserve() { return new byte[32][64 * 1024]; }

    void stall(String event, StackTraceElement[] stack, java.util.Map<String,?> data, int missed) {
        ArrayBlockingQueue<Object> batch = queue;
        if (!enabled || closing || Bounded.callback()) return;
        if (missed==0 && !Fields.printable(event,200)) return;
        detector = true;
        external.updateAndGet(n -> Math.min(1000,n+1));
        batch.offer(new Stall(event,stack,data,missed));
    }

    void fatal(Throwable t) throws Exception {
        Object generation = queue;
        if (config.test || !enabled || closing || t==null) return;
        String json = minimal.pick(t);
        if (json!=null) reserve = null;
        else {
            if (Bounded.callback()) return;
            String fallback = wire.report("crash").put("exception_class",wire.tagged(Wire.type(t)))
                .put("stack_frames",new StringBuilder("[]")).toString();
            json = fatalEncoder.call(() -> {
                String crash = wire.crash(t);
                return config.optional.supplier==null ? crash : callbacks.call(() -> config.optional.enrich(crash),300L,crash);
            },400L,fallback);
        }
        if (enabled && generation==queue && !purge) delivery.defer(json);
    }

    void historical(String[] release,String event,String importance,StackTraceElement[] stack) {
        historical(release,event,importance,stack,null);
    }

    void historical(String[] release,String event,String importance,StackTraceElement[] stack,StringBuilder frames) {
        String version=release==null ? "0" : release[0], build=release==null ? "0" : release[1];
        boolean anr=stack!=null;
        Json json=wire.report(anr ? "strictmode" : "process_exit",version,build);
        if (anr) {
            json.put("violation_class",wire.tagged(event)).put("violation_count",1);
            json.put("stack_frames",wire.frames(stack));
            wire.map(json,stack,null);
        } else {
            // Keep these last so an old server can be retried from the same spool file.
            json.put("reason",event).put("importance",importance);
            if (frames!=null) json.put("native_frames",frames);
        }
        if (enabled && !purge) delivery.store(json.toString());
    }

    void wake() { queue.offer(this); }

    void start() throws Throwable {
        if (config.mobile!=null) {
            workers.thread.start();
            return;
        }
        if (enabled && config.test) {
            // WARs can replace every client class. Keep only JDK strings across redeploys.
            try {
                Object state = System.getProperties().putIfAbsent(TEST_STATE,"pending");
                testPending = state == null || "pending".equals(state);
                if (state == null)
                    System.err.println("Icebase: ICEBASE_TEST is on. Turn it off after checking the dashboard.");
            } catch (SecurityException ignored) {}
        }
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            workers.join();
        } catch (Throwable failure) {
            stop();
            throw failure;
        }
    }

    void uncaught(Thread thread, Throwable error, Thread.UncaughtExceptionHandler previous) {
        try {
            if (!macFxExit(thread,error)) offer(error);
        } catch (Throwable ignored) {}
        if (previous != null) previous.uncaughtException(thread, error);
        else {
            // What Java prints without a default handler.
            try {
                System.err.print("Exception in thread \"" + thread.getName() + "\" ");
                error.printStackTrace();
            } catch (Throwable ignored) {}
        }
    }

    // A queued runLater can reach Glass after Platform.exit() detaches the main thread.
    private static boolean macFxExit(Thread thread, Throwable error) {
        if (error.getClass() != RuntimeException.class || !"InvokeLaterDispatcher".equals(thread.getName())
                || !"Main Java thread is detached".equals(error.getMessage())) return false;
        StackTraceElement[] frames = error.getStackTrace();
        return frames.length > 0 && "com.sun.glass.ui.mac.MacApplication".equals(frames[0].getClassName())
            && "_submitForLaterInvocation".equals(frames[0].getMethodName());
    }

    void offer(Throwable t) {
        if (t == null || !enabled || closing || Thread.currentThread() == workers.thread) return;
        if (t instanceof OutOfMemoryError || t instanceof StackOverflowError) {
            reserve = null;
            if (!emergency.compareAndSet(null, t)) queue.offer(t);
            else if (config.mobile!=null) wake();
        } else if (!Bounded.callback()) queue.offer(t);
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
        if (config.mobile!=null) {
            config.mobile.consent(on);
            wake();
        }
        if (!on) {
            requests = null;
            purge = true;
            ArrayBlockingQueue<Object> old = queue;
            queue = new ArrayBlockingQueue<>(32);
            old.offer(this);
            external = new AtomicInteger();
            detector = false;
            emergency.set(null);
            delivery.cancel();
        }
    }

    void stop() {
        if (config.mobile!=null) {
            config.mobile.close();
            closing=true;
            wake();
            finish();
            return;
        }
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
                testPending = false;
                delivery.clear();
                if (config.mobile!=null) config.mobile.clear();
                crashes.reset();
                stalls.reset();
                lastBeat = Long.MIN_VALUE;
                beatFailures = 0;
                swing = null;
                fx = null;
                nextFx = Long.MIN_VALUE;
                jvm = null;
                if (resources != null) resources.tick(now(),true,events);
                events = null;
                seen = new SeenFailures();
                watching = false;
            }
            ArrayBlockingQueue<Object> batch = queue;
            if (purge) return true;
            Object t = emergency.getAndSet(null);
            if (t == null && !closing && wait && !testPending) {
                if (jvm != null) try { jvm.arm(); } catch (Throwable ignored) { jvm = null; }
                long delay=100;
                if (config.mobile!=null) {
                    delay=enabled ? mobileDelay(now()) : Long.MAX_VALUE;
                }
                t = batch.poll(delay, TimeUnit.MILLISECONDS);
                if (jvm != null && enabled && !purge) try {
                    Requests active = requests;
                    if (jvm.wake() && active != null) {
                        active.resume(now());
                        resources.tick(now(),true,events);
                    }
                } catch (Throwable ignored) {}
            } else if (t == null) t = batch.poll();
            if (batch != queue) return true;
            if (config.test) {
                if (testPending && enabled && !purge && (!closing || exiting)) sendTest();
                return !closing;
            }
            if (enabled && t instanceof Throwable) capture((Throwable)t);
            if (enabled && t instanceof Stall) {
                String json = ((Stall)t).encode(wire,stalls);
                if (json!=null) store(json);
            }
            if (closing) {
                if (queue.isEmpty() && emergency.get() == null && !purge) {
                    if (enabled && exiting) {
                        delivery.send(now());
                        if (resources != null || crashes.count + stalls.count + external.get() > 0) heartbeat();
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
        String json = minimal.pick(t);
        boolean emergencyReport = json!=null;
        if (!emergencyReport) {
            if (resources != null && seen.duplicate(t)) return;
            json = wire.crash(t);
        }
        String key = emergencyReport ? json : json.substring(json.indexOf("\"exception_class\""));
        boolean admitted = false;
        for (int i = 0; i < 5; i++) {
            try {
                if (admitted || (admitted = crashes.admit(now(), key))) {
                    if (emergencyReport && enabled && !purge) delivery.store(json);
                    else store(json);
                }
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
        if (config.optional.supplier!=null && enabled && !purge)
            json = callbacks.call(enrich(json),2000L,json);
        if (enabled && !purge) delivery.store(json);
    }

    private Callable<String> enrich(String base) {
        return () -> config.optional.enrich(base);
    }

    private void sendTest() {
        testPending = false;
        if (!System.getProperties().replace(TEST_STATE,"pending","sent")) return;
        // A test gets one attempt and no space in either queue.
        delivery.post(wire.report("crash").put("exception_class","IcebaseTestCrash")
            .put("stack_frames",wire.frames(null)).toString(),false);
    }

    private void heartbeat() {
        if (events != null) stalls.count = Math.min(1000, stalls.count + events.count());
        stalls.count = Math.min(1000,stalls.count+external.getAndSet(0));
        boolean known = detector || watching || resources!=null || config.swing.equals("false");
        if (delivery.post(wire.beat(crashes.count, known ? stalls.count : -1, requests),true)) {
            crashes.count = stalls.count = beatFailures = 0;
        } else beatFailures = Math.min(3, beatFailures + 1);
    }

    // Keep the normal minute deadline for new counts. Only quiet service
    // sessions can wait four minutes between live updates.
    private long beatDeadline() {
        if (lastBeat==Long.MIN_VALUE) return Long.MIN_VALUE;
        boolean quiet=config.mobile!=null && !config.mobile.foreground()
            && (beatFailures==0 || beatFailures>=3)
            && crashes.count==0 && stalls.count==0 && external.get()==0;
        return lastBeat + (quiet ? 240000 : 60000);
    }

    long mobileDelay(long now) {
        long poll=config.mobile.tick(this,config);
        if (!config.mobile.active()) return Long.MAX_VALUE;
        if (config.mobile.foreground()) return poll;
        long due=Math.min(beatDeadline(),delivery.deadline());
        return due<=now ? 0 : due-now;
    }

    void tick(long now) {
        if (config.mobile!=null) {
            if (!config.mobile.active()) return;
            if (config.mobile.rotate()) {
                wire.rotate();
                lastBeat=Long.MIN_VALUE;
                beatFailures=0;
                stalls.reset();
                crashes.reset();
            }
        }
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
        if (resources == null && config.mobile == null && now >= nextFx && !config.swing.equals("false")) {
            try {
                if (fx == null) fx = new FxWatch(config);
                String json = fx.check(now,wire);
                nextFx = now + (fx.edt == null ? 1000 : 250);
                watching |= fx.edt != null;
                if (json != null && stalls.admit(now,fx.key())) store(json);
            } catch (Throwable unavailable) { nextFx = Long.MAX_VALUE; }
        }
        if (now >= beatDeadline() && enabled && !purge && !closing) {
            lastBeat = now;
            heartbeat();
            if (reserve == null) reserve = reserve();
        }
        if (enabled && !purge && !closing) delivery.send(now);
        // Network delays on our one daemon are not process stalls.
        long elapsed = now() - now;
        if (swing != null) swing.excludeWait(elapsed);
        if (fx != null) fx.excludeWait(elapsed);
    }
}
