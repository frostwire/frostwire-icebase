package com.frostwire.icebase;

import android.app.*;
import android.os.Process;
import java.io.*;
import java.nio.file.*;
import java.util.*;

// Loaded only on API 30+. The exit list is newest first and may include other processes.
final class Exits {
    static void scan(Application app,Path path,Config config, Reporter reporter,long start) throws IOException {
        History history=History.load(path);
        // With no prior consent record, start here. Never resurrect exits from an opt-out.
        if (history.started==0) {
            new History(Process.myPid(),start,start,config.version,config.build).save(path);
            return;
        }
        long newest=history.cursor;
        ActivityManager manager=app.getSystemService(ActivityManager.class);
        List<ApplicationExitInfo> exits=manager.getHistoricalProcessExitReasons(null,0,16);
        for (int i=Math.min(16,exits.size())-1;i>=0;i--) {
            ApplicationExitInfo exit=exits.get(i);
            long time=exit.getTimestamp();
            if (!history.fresh(time) || time>start || !Application.getProcessName().equals(exit.getProcessName())) continue;
            newest=Math.max(newest,time);
            String[] release=history.release(time,exit.getPid());
            String importance=History.importance(exit.getImportance());
            String event;
            switch (exit.getReason()) {
                case ApplicationExitInfo.REASON_ANR:
                    reporter.historical(release,Anr.reason(exit.getDescription()),importance,Anr.read(trace(exit)));
                    continue;
                case ApplicationExitInfo.REASON_CRASH_NATIVE:
                    event="native";
                    break;
                case ApplicationExitInfo.REASON_LOW_MEMORY:
                    if (importance.equals("cached") || importance.equals("gone")) continue;
                    event="low_memory";
                    break;
                case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: event="excessive_resource"; break;
                case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: event="initialization"; break;
                default:
                    if (!Anr.reason(exit.getDescription()).equals("foreground_service")) continue;
                    event="foreground_service";
            }
            StringBuilder frames=null;
            if (event.equals("native") && android.os.Build.VERSION.SDK_INT>=31)
                frames=Tombstone.json(trace(exit));
            reporter.historical(release,event,importance,null,frames);
        }
        new History(Process.myPid(),start,newest,config.version,config.build).save(path);
    }

    private static InputStream trace(ApplicationExitInfo exit) {
        try { return exit.getTraceInputStream(); }
        catch (Exception ignored) { return null; }
    }
}
