package com.frostwire.icebase;

// Resolve all strings and build the JSON before the heap fills up.
final class Emergency {
    private static final String[] KINDS = {"other","heap","gc_overhead","metaspace",
        "compressed_class","native_thread","direct_buffer","array_size"};
    private final String[] oom = new String[KINDS.length];
    private final String overflow;

    Emergency(Wire wire) {
        overflow = minimal(wire,StackOverflowError.class).toString();
        for (int i=0;i<oom.length;i++)
            oom[i] = minimal(wire,OutOfMemoryError.class).put("oom_kind",KINDS[i]).toString();
    }

    private static Json minimal(Wire wire, Class<?> type) {
        return wire.report("crash").put("exception_class",wire.tagged(type.getName()))
            .put("stack_frames",new StringBuilder("[]"));
    }

    String pick(Throwable t) {
        if (t instanceof StackOverflowError) return overflow;
        if (!(t instanceof OutOfMemoryError)) return null;
        if (t.getClass()==OutOfMemoryError.class) {
            String s = t.getMessage();
            if (s==null) return oom[0];
            if (s.equals("Java heap space") || s.startsWith("Failed to allocate a ")) return oom[1];
            if (s.equals("GC overhead limit exceeded")) return oom[2];
            if (s.equals("Metaspace")) return oom[3];
            if (s.equals("Compressed class space")) return oom[4];
            if (s.startsWith("unable to create native thread") || s.startsWith("unable to create new native thread")) return oom[5];
            if (s.equals("Direct buffer memory") || s.startsWith("Cannot reserve ") && s.contains("direct buffer memory")) return oom[6];
            if (s.equals("Requested array size exceeds VM limit")) return oom[7];
        }
        return oom[0];
    }
}
