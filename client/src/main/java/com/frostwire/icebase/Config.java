package com.frostwire.icebase;

import java.net.URI;
import java.nio.file.Paths;
import java.util.*;
import java.util.jar.*;

final class Config {
    private static final Set<String> warnings = new HashSet<>();
    private static final String TOKEN = "[A-Za-z0-9_.-]{1,32}";
    private static final String RESERVED = " schema_version report_type platform app_version app_build report_nonce "
        + "stack_frames os_name os_version runtime_version cpu_count memory_bucket "
        + "missed_heartbeats exception_class cause_class cause_frames missing_class oom_kind violation_class "
        + "violation_count process operation stalled_ms panic_file panic_line panic_kind session_id crash_reports stall_reports "
        + "requests failed_requests stuck_requests pool_size queued_tasks deadlocked_threads ";

    static boolean releaseToken(String s) { return s.matches("(?!unknown$)" + TOKEN); }

    final Mobile mobile;
    final String mapField;
    final Fields optional;
    final String tag;
    final URI url;
    final String app, version, build, environment, key, spool, swing;
    final String[] packages, exclude;
    final int threshold, requestThreshold;
    final boolean enabled, preview, server, automatic, test;
    final Map<String,Object> fields;
    private final Map<String,String> overrides;

    Config(Icebase options) {
        mobile = options.mobile;
        mapField = options.mapField;
        overrides = new HashMap<>(options.values);
        fields = new HashMap<>(options.fields);

        String prefix = checked("tag", null, "[a-z][a-z0-9-]{0,31}", "");
        tag = prefix.isEmpty() ? "" : prefix + ":";
        URI destination = origin(value("url", null));
        String[] main = destination == null || mobile!=null ? new String[3] : mainInfo();
        String id = value("app", System.getProperty("spring.application.name",
            options.springName == null ? main[1] : options.springName));
        boolean valid = id != null && id.matches("(?!(?:all|other|unknown|default)$)[a-z][a-z0-9_-]{0,31}");
        app = valid ? id : "app";
        // Keep the default for existing clients. Never redirect an invalid explicit id.
        url = valid || value("app", null) == null ? destination : null;
        test = mobile == null && "true".equals(checked("test", null, "true|false", "false"));
        version = checked("version", main[2], "(?!unknown$)" + TOKEN, "0");
        build = checked("build", null, "(?!unknown$)" + TOKEN, "0");
        environment = checked("environment", null, TOKEN, "production");
        key = checked("key", null, "[a-zA-Z0-9._~+/=-]{1,256}", "");
        String prefixes = checked("packages", main[0],
            "[a-zA-Z_$][a-zA-Z0-9_$.]{0,126}\\.( [a-zA-Z_$][a-zA-Z0-9_$.]{0,126}\\.){0,15}", "");
        packages = prefixes.isEmpty() ? new String[0] : prefixes.split(" ");
        spool = checked("spool", null, "[^\\p{Cntrl}]{1,4096}",
            Paths.get(System.getProperty("user.home","."), ".icebase").toString());
        swing = checked("swing", null, "true|false|auto", "auto");
        enabled = Boolean.parseBoolean(checked("enabled", "true", "true|false", "false"));
        if (enabled && mobile == null) {
            if (destination == null) setup("Set ICEBASE_URL to the HTTPS origin and ICEBASE_APP to the registered app id.");
            else if (!valid) setup((url == null ? "Reporting off." : "Using app.") +
                " Set ICEBASE_APP to the registered app id.");
        }
        preview = Boolean.parseBoolean(checked("preview", "false", "true|false", "true"));
        String mode = checked("server", null, "true|false|auto", "auto");
        automatic = mode.equals("auto") && !swing.equals("true");
        server = mode.equals("true") || automatic && options.web;
        optional = new Fields(options,server);
        int seconds = Integer.parseInt(checked("stuck.seconds", null, "[1-9][0-9]{0,3}", "0"));
        if (seconds > 3600) { warn("stuck.seconds"); seconds = 0; }
        threshold = seconds == 0 ? 5000 : seconds * 1000;
        requestThreshold = seconds == 0 ? 30000 : threshold;
        String patterns = checked("exclude.paths",null,"/[^ *\\p{Cntrl}]{0,240}[*]?( /[^ *\\p{Cntrl}]{0,240}[*]?){0,15}","");
        exclude = patterns.isEmpty() ? new String[0] : patterns.split(" ");
    }

    boolean own(String name) {
        for (String prefix : packages) if (name.startsWith(prefix)) return true;
        return false;
    }

    private String value(String name, String fallback) {
        String prop = "icebase." + name;
        String env = prop.replace('.', '_').toUpperCase(Locale.ROOT);
        return overrides.getOrDefault(name, System.getProperty(prop, System.getenv().getOrDefault(env, fallback)));
    }

    private String checked(String name, String initial, String pattern, String fallback) {
        String s = value(name, initial);
        if (s == null) return fallback;
        if (s.length() <= 4096 && s.matches(pattern)) return s;
        warn(name);
        return fallback;
    }

    static synchronized void warn(String name) {
        try {
            if (warnings.size()<256 && warnings.add(name)) System.err.println("Icebase: invalid icebase." + name);
        } catch (Throwable ignored) {}
    }

    static synchronized void setup(String message) {
        try {
            if (warnings.add("setup")) System.err.println("Icebase: " + message);
        } catch (Throwable ignored) {}
    }

    static URI origin(String s) {
        if (s == null) return null;
        try {
            if (s.length() > 512) throw new IllegalArgumentException();
            URI u = URI.create(s);
            String h = u.getHost();
            if (h != null && u.getUserInfo() == null && u.getQuery() == null && u.getFragment() == null
                && u.getPort() != 0 && u.getPort() <= 65535 && u.getPath().matches("/?")
                && ("https".equals(u.getScheme()) || ("http".equals(u.getScheme())
                && ("127.0.0.1".equals(h) || "[::1]".equals(h) || "localhost".equalsIgnoreCase(h))))) return u;
        } catch (RuntimeException ignored) {}

        return null;
    }

    static boolean allowed(String k, Object v) {
        if (k == null || !k.matches("[a-z][a-z0-9_]{0,47}") || Wire.MAP_FIELD.equals(k) || Fields.builtin(k) || RESERVED.contains(" " + k + " ")) return false;
        if (v instanceof Long || v instanceof Integer) {
            long n = ((Number)v).longValue();
            return n >= 0 && n <= (1L << 40);
        }
        return v instanceof Boolean || (v instanceof String && ((String)v).matches(TOKEN));
    }

    private static String[] mainInfo() {
        String[] result = new String[3];
        try {
            String name = System.getProperty("sun.java.command", "").split(" ", 2)[0];
            if (name.endsWith(".jar")) {
                try (JarFile jar = new JarFile(name)) {
                    Attributes a = jar.getManifest().getMainAttributes();
                    name = a.getValue("Main-Class");
                    result[1] = a.getValue("Implementation-Title");
                    result[2] = a.getValue("Implementation-Version");
                }
            } else {
                for (StackTraceElement f : new Throwable().getStackTrace())
                    if ("main".equals(f.getMethodName()) && !f.getClassName().startsWith("sun.launcher."))
                        name = f.getClassName();
                name = name.substring(name.lastIndexOf('/') + 1);
                Package p = Class.forName(name, false, ClassLoader.getSystemClassLoader()).getPackage();
                if (p != null) {
                    result[1] = p.getImplementationTitle();
                    result[2] = p.getImplementationVersion();
                }
            }
            if (name.lastIndexOf('.') > 0) result[0] = name.substring(0, name.lastIndexOf('.') + 1);
        } catch (Throwable ignored) {}
        return result;
    }
}
