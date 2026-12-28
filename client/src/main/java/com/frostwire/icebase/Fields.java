package com.frostwire.icebase;

import java.util.*;
import java.util.function.Supplier;

// A rule returns a safe JSON value or null. Never serialize an application object directly.
final class Fields {
    interface Rule { Object read(Object value); }
    private static final Map<String,Rule> DETAILS = new HashMap<>(), STALL = new HashMap<>();
    private static final Rule CPU = number(0,14745600000L);
    private static final Rule COUNT = number(1,1000000);
    private static final Rule ALLOC = number(0,Long.MAX_VALUE);
    static {
        DETAILS.put("os_arch", text(32));
        DETAILS.put("jre_version", text(64));
        DETAILS.put("java_vendor", text(64));
        DETAILS.put("max_memory_mb", text(16));
        DETAILS.put("heap_used_mb", number(0,1048576));
        DETAILS.put("thread_stack_mb", number(0,1048576));
        DETAILS.put("uptime_s", number(0,315360000));
        DETAILS.put("thread_count", number(0,1000000));
        DETAILS.put("thread_peak", number(0,1000000));
        DETAILS.put("thread_groups", v -> threads(v,false));
        STALL.put("gc_window_ms", number(1,3600000));
        STALL.put("gc_time_ms", number(0,3600000));
        STALL.put("gc_count", number(0,1000000));
        STALL.put("edt_cpu_ms", number(0,3600000));
        STALL.put("process_cpu_ms", CPU);
        STALL.put("system_cpu_pct", number(0,100));
        STALL.put("phys_free_mb", number(0,1L<<40));
        STALL.put("cpu_threads", v -> threads(v,true));
    }

    final Supplier<? extends Map<String,?>> supplier;
    private final Map<String,String> pairs = new HashMap<>();
    private final Map<String,Rule> rules = new HashMap<>(DETAILS);

    static boolean builtin(String name) { return DETAILS.containsKey(name) || STALL.containsKey(name); }

    Fields(Icebase options, boolean server) {
        supplier = options.supplier;
        options.declarations.forEach((key,rule) -> {
            if (server && rule instanceof Text) warn(key);
            else rules.put(key,rule);
        });
        options.pairs.forEach((a,b) -> {
            pairs.put(a,b);
            pairs.put(b,a);
        });
    }

    static boolean printable(String s, int max) {
        if (s == null || s.isEmpty() || s.length()>max) return false;
        for (int i=0;i<s.length();i++) if (s.charAt(i)<32 || s.charAt(i)>126) return false;
        return true;
    }

    private interface Text extends Rule {}

    private static Text text(int max) {
        return v -> v instanceof String && printable((String)v,max) ? v : null;
    }

    private static Rule number(long min,long max) {
        return v -> {
            if (!(v instanceof Integer || v instanceof Long)) return null;
            long n = ((Number)v).longValue();
            return n>=min && n<=max ? n : null;
        };
    }

    static Rule rule(String spec) {
        if (spec == null || spec.length()>105) return null;
        if (spec.equals("bool")) return v -> v instanceof Boolean ? v : null;
        if (spec.matches("enum:[A-Za-z0-9_.-]+(,[A-Za-z0-9_.-]+)*")) {
            List<String> choices = Arrays.asList(spec.substring(5).split(","));
            return v -> v instanceof String && choices.contains(v) ? v : null;
        }
        if (!spec.matches("(int|text|version):[0-9]{1,13}")) return null;
        long n = Long.parseLong(spec.substring(spec.indexOf(':')+1));
        if (spec.startsWith("int:"))
            return n <= (1L<<40) ? number(0,n) : null;
        if (n<1 || n>800) return null;
        if (spec.startsWith("text:")) return text((int)n);
        return v -> v instanceof String && ((String)v).length()<=n && ((String)v).matches("[A-Za-z0-9_.+-]+") ? v : null;
    }

    private static Object threads(Object value, boolean cpu) {
        if (!(value instanceof List)) return null;
        List<?> list = (List<?>)value;
        int n = list.size();
        if (n<0 || n>(cpu ? 5 : 8)) return null;
        StringJoiner result = new StringJoiner(",","[","]");
        for (int i=0;i<n;i++) {
            Map<?,?> item = (Map<?,?>)list.get(i);
            String name = (String)item.get("name");
            String key = cpu ? "cpu_ms" : "count";
            Object amount = (cpu ? CPU : COUNT).read(item.get(key));
            boolean alloc = !cpu && item.containsKey("alloc_mb");
            if (item.size()!=(alloc ? 3 : 2) || amount==null || name==null
                    || !name.matches("[A-Za-z_.$-]{1,40}")) return null;
            Json json = new Json().put("name",name).put(key,amount);
            if (alloc) {
                Object mb = ALLOC.read(item.get("alloc_mb"));
                if (mb==null) return null;
                json.put("alloc_mb",mb);
            }
            result.add(json.toString());
        }
        return result;
    }

    static void warn(String name) {
        Config.warn(name!=null && name.matches("[a-z][a-z0-9_]{0,47}") ? name : "field");
    }

    private static Map<String,Object> checked(Map<String,?> input, Map<String,Rule> table) {
        Map<String,Object> out = new LinkedHashMap<>();
        if (input == null) return out;
        int remaining = 64;
        for (Map.Entry<?,?> e : input.entrySet()) {
            if (--remaining<0) break;
            if (!(e.getKey() instanceof String)) continue;
            String name = (String)e.getKey();
            Rule rule = name.length()>48 ? null : table.get(name);
            Object value = null;
            try { if (rule != null) value = rule.read(e.getValue()); }
            catch (Throwable ignored) {}
            if (value == null) warn(name);
            else out.put(name,value);
        }
        return out;
    }

    static void measurements(Json json, Map<String,?> data) {
        Map<String,Object> values = checked(data,STALL);
        Long window = (Long)values.get("gc_window_ms"), time = (Long)values.get("gc_time_ms");
        if (window==null || time==null || time>window || !values.containsKey("gc_count")) {
            if (window!=null || time!=null || values.containsKey("gc_count"))
                warn(window==null ? "gc_window_ms" : time==null || time>window ? "gc_time_ms" : "gc_count");
            values.keySet().removeIf(k -> k.startsWith("gc_"));
        }
        values.forEach(json::put);
    }

    String enrich(String base) {
        Map<String,Object> values = checked(supplier.get(),rules);
        Object uptime = values.remove("uptime_s");
        if (uptime!=null) base = base.replaceFirst("\"uptime_s\":[0-9]+","\"uptime_s\":"+uptime);
        StringBuilder result = new StringBuilder(base.substring(0,base.length()-1));
        Set<String> done = new HashSet<>();
        for (String name : values.keySet()) {
            if (!done.add(name)) continue;
            Json extra = new Json().put(name,values.get(name));
            String mate = pairs.get(name);
            if (mate!=null) {
                if (!values.containsKey(mate)) { warn(mate); continue; }
                done.add(mate);
                extra.put(mate,values.get(mate));
            }
            String part = extra.toString();
            if (result.length()+part.length()<=Spool.BYTES) result.append(',').append(part,1,part.length()-1);
            else warn(name);
        }
        return result.append('}').toString();
    }
}
