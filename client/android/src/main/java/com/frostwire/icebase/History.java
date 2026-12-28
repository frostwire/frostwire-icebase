package com.frostwire.icebase;

import java.io.*;
import java.nio.file.*;

final class History {
    final int pid;
    final long started, cursor;
    final String version, build;

    History(int pid,long started,long cursor,String version,String build) {
        this.pid=pid;
        this.started=started;
        this.cursor=cursor;
        this.version=version;
        this.build=build;
    }

    boolean fresh(long timestamp) { return timestamp>cursor; }

    String[] release(long timestamp,int process) {
        return pid==process && pid>0 && timestamp>=started ? new String[]{version,build} : null;
    }

    static String importance(int n) {
        if (n<=0) return "unknown";
        if (n<=100) return "foreground";
        if (n<=125) return "foreground_service";
        if (n<=200) return "visible";
        if (n<=230) return "perceptible";
        if (n<=350) return "service";
        return n<1000 ? "cached" : "gone";
    }

    static History load(Path path) {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(path))) {
            History h=new History(in.readInt(),in.readLong(),in.readLong(),in.readUTF(),in.readUTF());
            if (Config.releaseToken(h.version) && Config.releaseToken(h.build)) return h;
        } catch (IOException ignored) {}
        return new History(0,0,0,"0","0");
    }

    static Path temporary(Path path) {
        return path.resolveSibling(path.getFileName()+".tmp");
    }

    void save(Path path) throws IOException {
        Path temp=temporary(path);
        try (DataOutputStream out=new DataOutputStream(Files.newOutputStream(temp))) {
            out.writeInt(pid);
            out.writeLong(started);
            out.writeLong(cursor);
            out.writeUTF(version);
            out.writeUTF(build);
        }
        Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE);
    }
}
