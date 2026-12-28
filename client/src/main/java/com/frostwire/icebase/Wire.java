package com.frostwire.icebase;

import java.util.*;
import java.util.regex.Pattern;

final class Wire {
    private static final Pattern CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]{0,199}");
    private static final Pattern METHOD = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]{0,159}|<init>|<clinit>");
    private final Config config;
    private final String session = id();
    private final long started = System.nanoTime();

    Wire(Config config) { this.config = config; }

    static String id() { return UUID.randomUUID().toString().replace("-", ""); }

    private Json release() {
        return new Json().put("platform", config.app).put("app_version", config.version)
            .put("app_build", config.build);
    }

    String beat(int crashes, int stalls) {
        return beat(crashes, stalls, null);
    }

    String beat(int crashes, int stalls, Requests requests) {
        Json json = release().put("session_id", session).put("crash_reports", Math.min(1000, crashes));
        if (requests != null) requests.beat(json);
        if (stalls >= 0) json.put("stall_reports", Math.min(1000, stalls));
        return json.toString();
    }

    private static String version(String key) {
        String s = System.getProperty(key, "");
        return s.matches("[0-9][0-9._+\\-]{0,63}") ? s : "0";
    }

    Json report(String type) {
        long mb = Runtime.getRuntime().maxMemory() >> 20;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String family = os.startsWith("mac") ? "macOS" : os.startsWith("win") ? "Windows"
            : os.startsWith("linux") ? "Linux" : "Other";
        Json json = release().put("schema_version", 1).put("report_nonce", id()).put("report_type", type)
            .put("os_name", family).put("os_version", version("os.version"))
            .put("runtime_version", version("java.version"))
            .put("cpu_count", String.valueOf(Runtime.getRuntime().availableProcessors()))
            .put("uptime_s", Math.min(315360000L, (System.nanoTime() - started) / 1000000000L))
            .put("memory_bucket", mb < 128 ? "lt_128m" : mb < 512 ? "128_512m" : mb < 2048 ? "512m_2g" : "gte_2g");
        config.fields.forEach(json::put);
        return json;
    }

    String crash(Throwable t) {
        Json json = report("crash").put("exception_class", type(t)).put("stack_frames", frames(trace(t)));
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        seen.add(t);
        Throwable last = t;
        try {
            while (seen.size() < 16) {
                Throwable next = last.getCause();
                if (next == null || !seen.add(next)) break;
                last = next;
            }
        } catch (Throwable ignored) {}
        if (last != t) json.put("cause_class", type(last)).put("cause_frames", frames(trace(last)));
        return json.toString();
    }

    private static String type(Throwable t) {
        String name = t.getClass().getName();
        return CLASS.matcher(name).matches() ? name : "java.lang.Throwable";
    }

    private static StackTraceElement[] trace(Throwable t) {
        try { return t.getStackTrace(); } catch (Throwable ignored) { return null; }
    }

    private boolean own(StackTraceElement f) {
        return config.own(f.getClassName());
    }

    StringJoiner frames(StackTraceElement[] stack) {
        StringJoiner result = new StringJoiner(",", "[", "]");
        if (stack == null) return result;
        // Keep the throw site, reserving the final slot for a deep application caller.
        StackTraceElement tail = null;
        boolean found = false;
        int count = 0;
        for (int i = 0; i < Math.min(stack.length, 512); i++) {
            StackTraceElement f = stack[i];
            if (f == null || !CLASS.matcher(f.getClassName()).matches()
                || !METHOD.matcher(f.getMethodName()).matches()) continue;
            if (count == 63) {
                if (tail == null || own(f)) tail = f;
                if (found || own(f)) break;
                continue;
            }
            found |= own(f);
            result.add(frame(f));
            count++;
        }
        if (tail != null) result.add(frame(tail));
        return result;
    }

    private static String frame(StackTraceElement f) {
        return new Json().put("class", f.getClassName()).put("method", f.getMethodName())
            .put("line", Math.max(-2, f.getLineNumber())).toString();
    }
}
