package com.frostwire.icebase;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Process-wide crash reporting. Configure before starting, once per JVM. */
public final class Icebase {
    private static volatile Reporter active;
    final Map<String,String> values = new HashMap<>();
    final Map<String,Object> fields = new HashMap<>();

    final Map<String,String> pairs = new HashMap<>();
    final Map<String,Fields.Rule> declarations = new HashMap<>();
    Supplier<? extends Map<String,?>> supplier;
    String springName;
    boolean web;
    Mobile mobile;
    String mapField;

    static void wake() {
        Reporter reporter = active;
        if (reporter!=null) reporter.wake();
    }

    private Icebase() {}

    /** Creates a configuration builder.
     * @return a new configuration with no overrides */
    public static Icebase configure() { return new Icebase(); }

    /** Starts from properties and environment. Repeated starts are harmless. */
    public static void start() { configure().install(); }

    /** Java agent entry point. Does not transform classes.
     * @param ignored agent options are unused
     */
    public static void premain(String ignored) { start(); }

    /** Starts with these overrides. Without a valid URL nothing is installed. */
    public void install() {
        synchronized (Icebase.class) {
            try {
                if (active != null) {
                    if (web) active.web();
                    return;
                }
                Config config = new Config(this);
                if (config.url == null) return;
                Reporter reporter = new Reporter(config);
                reporter.managed = web;
                reporter.start();
                active = reporter;
            } catch (Throwable ignored) {}
        }
    }

    /** Queues a caught failure without waiting for storage or delivery.
     * @param failure throwable to examine asynchronously, or null to ignore
     */
    public static void report(Throwable failure) {
        try {
            Reporter r = active;
            if (r != null) r.offer(failure);
        } catch (Throwable ignored) {}
    }

    /** Queues a UI stall from an application detector.
     * @param event fixed printable ASCII event name
     * @param stack UI stack, or null
     * @param measurements optional counters, immutable after submission
     */
    public static void reportStall(String event, StackTraceElement[] stack, Map<String,?> measurements) {
        try {
            Reporter r = active;
            if (r != null) r.stall(event, stack, measurements, 0);
        } catch (Throwable ignored) {}
    }

    /** Reports an unresponsive UI without a stack.
     * @param missed number of missed heartbeats from 1 to 100
     */
    public static void reportStall(int missed) {
        try {
            Reporter r = active;
            if (r != null && missed > 0 && missed <= 100) r.stall(null, null, null, missed);
        } catch (Throwable ignored) {}
    }

    /** Saves a fatal failure locally for the next start. Bypasses rate limits.
     * @param failure exception about to end the process
     */
    public static void reportNow(Throwable failure) {
        try {
            Reporter r = active;
            if (r != null) r.fatal(failure);
        } catch (Throwable ignored) {}
    }

    /** Supplies optional fields on a background thread.
     * @param source supplier of envelope values and declared extras
     * @return this configuration
     */
    public Icebase details(Supplier<? extends Map<String,?>> source) {
        supplier = source;
        return this;
    }

    /** Declares a dynamic field registered on the server.
     * @param name field name
     * @param rule server type and limit without the display label
     * @return this configuration
     */
    public Icebase declare(String name, String rule) {
        int plus = rule==null ? -1 : rule.indexOf('+');
        String mate = plus<0 ? null : rule.substring(plus+1);
        Fields.Rule check = Fields.rule(plus<0 ? rule : rule.substring(0,plus));
        if (Config.allowed(name, true) && check != null && !fields.containsKey(name)
                && (mate==null || Config.allowed(mate,true) && !mate.equals(name))
                && (fields.size()+declarations.size()<16 || declarations.containsKey(name))) {
            declarations.put(name, check);
            if (mate==null) pairs.remove(name);
            else pairs.put(name,mate);
        } else Fields.warn(name);
        return this;
    }

    /** Prefixes top-level exception and violation classes.
     * @param value lowercase tag without the colon
     * @return this configuration
     */
    public Icebase tag(String value) { return set("tag", value); }

    /** Changes consent. Disabling discards pending reports on the worker.
     * @param enabled true to allow future reporting
     */
    public static void setEnabled(boolean enabled) {
        try {
            Reporter r = active;
            if (r != null) r.enable(enabled);
        } catch (Throwable ignored) {}
    }

    /** Restores the previous handler and requests a bounded local flush. */
    public static synchronized void stop() {
        Reporter r = active;
        active = null;
        try { if (r != null) r.stop(); } catch (Throwable ignored) {}
    }

    private Icebase set(String name, String value) {
        values.put(name, value == null ? "" : value);
        return this;
    }

    /** Sets the server address.
     * @param value HTTPS origin or loopback HTTP origin
     * @return this configuration
     */
    public Icebase url(String value) { return set("url", value); }

    /** Selects an application.
     * @param value registered application id
     * @return this configuration
     */
    public Icebase app(String value) { return set("app", value); }

    /** Sets the application version.
     * @param value release token
     * @return this configuration
     */
    public Icebase version(String value) { return set("version", value); }

    /** Sets the build identifier.
     * @param value build token
     * @return this configuration
     */
    public Icebase build(String value) { return set("build", value); }

    /** Identifies application frames.
     * @param value space-separated own package prefixes ending in dots
     * @return this configuration
     */
    public Icebase packages(String value) { return set("packages", value); }

    /** Separates deployments on disk.
     * @param value local deployment label for queue isolation
     * @return this configuration
     */
    public Icebase environment(String value) { return set("environment", value); }

    /** Configures proxy authentication.
     * @param value optional bearer credential for a reverse proxy
     * @return this configuration
     */
    public Icebase key(String value) { return set("key", value); }

    /** Selects the spool location.
     * @param value private parent directory for queued reports
     * @return this configuration
     */
    public Icebase spool(String value) { return set("spool", value); }

    /** Sets the freeze threshold.
     * @param value Request or UI freeze threshold from 1 through 3600 seconds
     * @return this configuration
     */
    public Icebase stuckSeconds(int value) { return set("stuck.seconds", String.valueOf(value)); }

    /** Sets initial consent.
     * @param value initial reporting consent
     * @return this configuration
     */
    public Icebase enabled(boolean value) { return set("enabled", String.valueOf(value)); }

    /** Controls local preview.
     * @param value true for JSON on standard error only
     * @return this configuration
     */
    public Icebase preview(boolean value) { return set("preview", String.valueOf(value)); }

    /** Discovers public executors after embedded server startup.
     * @param server Tomcat, Jetty Server or Netty event loop group
     */
    public static void watchServer(Object server) { Containers.discover(server); }

    /** Monitors a ThreadPoolExecutor, ForkJoinPool or supported container pool.
     * @param pool running pool
     */
    public static void watchPool(Object pool) { watch(pool,false); }

    /** Posts a small probe to a single-threaded event loop.
     * @param loop one event loop, not a group
     */
    public static void watchEventLoop(java.util.concurrent.Executor loop) { watch(loop,true); }

    private static void watch(Object target, boolean loop) {
        try {
            Reporter r = active;
            if (r != null && r.resources != null) r.resources.add(target,loop);
        } catch (Throwable ignored) {}
    }

    private static int filters;
    private static boolean managed;

    static synchronized void attach(Icebase options) {
        if (filters++ == 0) managed = active == null || active.managed;
        options.install();
    }

    static synchronized void detach() {
        if (--filters == 0 && managed) stop();
    }

    static boolean serverInstalled() {
        Reporter r = active;
        return r != null && r.resources != null;
    }

    static Requests requests() {
        Reporter r = active;
        return r == null ? null : r.requests();
    }

    /** Excludes exact paths and trailing-star prefixes from stuck detection.
     * @param value space-separated paths, up to sixteen
     * @return this configuration
     */
    public Icebase excludePaths(String value) { return set("exclude.paths", value); }

    /** Overrides server API detection.
     * @param value true to enable the server adapter
     * @return this configuration
     */
    public Icebase server(boolean value) { return set("server", String.valueOf(value)); }

    /** Overrides UI detection.
     * @param value true to request Swing monitoring, false to disable both Swing and JavaFX probes
     * @return this configuration
     */
    public Icebase swing(boolean value) { return set("swing", String.valueOf(value)); }

    /** Declares a fixed field also registered in the server configuration.
     * @param name lowercase field name
     * @param value Boolean, nonnegative Integer or Long, or a short enum token
     * @return this configuration
     */
    public Icebase field(String name, Object value) {
        if (Config.allowed(name, value) && !declarations.containsKey(name) && (fields.size()+declarations.size() < 16 || fields.containsKey(name)))
            fields.put(name, value);
        else Config.warn("field");
        return this;
    }
}
