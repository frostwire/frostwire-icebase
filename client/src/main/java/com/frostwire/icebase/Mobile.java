package com.frostwire.icebase;

// Android owns the handler and lifecycle. Only the reporter thread calls tick.
interface Mobile {
    String osVersion();
    boolean active();
    boolean foreground();
    boolean probing();
    boolean rotate();
    long tick(Reporter reporter, Config config);
    void clear();
    void consent(boolean on);
    void close();
}
