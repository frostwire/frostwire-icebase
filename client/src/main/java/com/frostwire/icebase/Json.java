package com.frostwire.icebase;

// Only validated ASCII tokens, numbers and nested objects enter the writer.
final class Json {
    private final StringBuilder out = new StringBuilder("{");

    Json put(String key, Object value) {
        if (out.length() > 1) out.append(',');
        out.append('"').append(key).append("\":");
        if (value instanceof String) out.append('"').append(((String)value).replace("\\","\\\\").replace("\"","\\\"")).append('"');
        else out.append(value);
        return this;
    }

    @Override public String toString() { return out.toString() + "}"; }
}
