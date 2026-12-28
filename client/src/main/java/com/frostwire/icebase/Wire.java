package com.frostwire.icebase;

import java.util.*;
import java.util.regex.Pattern;

final class Wire {
    static final String MAP_FIELD="r8_map_id";
    private static final Pattern CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]{0,199}");
    private static final Pattern METHOD = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]{0,159}|<init>|<clinit>");
    private final Config config;
    private String session = id();
    private final long started = System.nanoTime();

    Wire(Config config) { this.config = config; }

    static String id() { return UUID.randomUUID().toString().replace("-", ""); }

    void rotate() { session=id(); }

    private Json release() {
        return release(config.version,config.build);
    }

    private Json release(String version,String build) {
        return new Json().put("platform", config.app).put("app_version", version)
            .put("app_build", build);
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
        return report(type,config.version,config.build);
    }

    Json report(String type,String version,String build) {
        long mb = Runtime.getRuntime().maxMemory() >> 20;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String family = os.startsWith("mac") ? "macOS" : os.startsWith("win") ? "Windows"
            : os.startsWith("linux") ? "Linux" : "Other";
        Json json = release(version,build).put("schema_version", 1).put("report_nonce", id()).put("report_type", type)
            .put("os_name", config.mobile==null ? family : "Android")
            .put("os_version", config.mobile==null ? version("os.version") : config.mobile.osVersion())
            .put("runtime_version", version("java.version"))
            .put("cpu_count", String.valueOf(Runtime.getRuntime().availableProcessors()))
            .put("uptime_s", Math.min(315360000L, (System.nanoTime() - started) / 1000000000L))
            .put("memory_bucket", mb < 128 ? "lt_128m" : mb < 512 ? "128_512m" : mb < 2048 ? "512m_2g" : "gte_2g");
        config.fields.forEach(json::put);
        return json;
    }

    String tagged(String name) {
        return config.tag + name.substring(0,Math.min(name.length(),200-config.tag.length()));
    }

    String crash(Throwable t) {
        StackTraceElement[] stack = trace(t);
        Json json = report("crash").put("exception_class", tagged(type(t))).put("stack_frames", frames(stack));
        if (t.getClass()==NoClassDefFoundError.class || t.getClass()==ClassNotFoundException.class) {
            String name = t.getMessage();
            if (name!=null && name.length()<=200 && name.matches("[A-Za-z_$][A-Za-z0-9_$]*([./][A-Za-z_$][A-Za-z0-9_$]*)*"))
                json.put("missing_class",name);
        }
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
        StackTraceElement[] cause = last==t ? null : trace(last);
        if (last != t) json.put("cause_class", type(last)).put("cause_frames", frames(cause));
        map(json,stack,cause);
        return json.toString();
    }

    static String type(Throwable t) {
        String name = t.getClass().getName();
        return CLASS.matcher(name).matches() ? name : "java.lang.Throwable";
    }

    private static StackTraceElement[] trace(Throwable t) {
        try { return t.getStackTrace(); } catch (Throwable ignored) { return null; }
    }

    private boolean own(StackTraceElement f) {
        return config.own(f.getClassName());
    }

    static boolean valid(StackTraceElement f) {
        return f!=null && CLASS.matcher(f.getClassName()).matches() && METHOD.matcher(f.getMethodName()).matches();
    }

    static String mapFile(String file) {
        return file!=null && file.length()==74 && file.matches("r8-map-id-[0-9a-fA-F]{64}") ? file : null;
    }

    static String mapId(StackTraceElement[] stack) {
        if (stack!=null) for (int i=0;i<Math.min(512,stack.length);i++) {
            if (!valid(stack[i])) continue;
            String id=mapFile(stack[i].getFileName());
            if (id!=null) return id;
        }
        return null;
    }

    void map(Json json,StackTraceElement[] stack,StackTraceElement[] cause) {
        if (config.mapField==null) return;
        String id=mapId(stack);
        if (id==null) id=mapId(cause);
        if (id!=null) json.put(config.mapField,id);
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
            if (!valid(f)) continue;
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
