package com.frostwire.icebase;

import android.app.Application;
import android.content.pm.PackageInfo;
import android.os.*;
import java.nio.file.*;
import java.util.concurrent.*;

final class AndroidRuntime implements Application.ActivityLifecycleCallbacks, Mobile, Runnable, Thread.UncaughtExceptionHandler {
    private final IcebaseAndroid options;
    private final long start=System.currentTimeMillis();
    final ActivityState state=new ActivityState();
    private final CountDownLatch fatal=new CountDownLatch(1), saved=new CountDownLatch(1);
    private final Application app;
    private final Thread.UncaughtExceptionHandler previous;
    private volatile boolean closed, enabled, scanned;
    private volatile Throwable failure;
    private volatile boolean installed;
    private MainWatch watch;
    private Path history;

    AndroidRuntime(Application app, IcebaseAndroid options) {
        this.options=options;
        this.app=app;
        enabled=options.enabled;
        previous=Thread.getDefaultUncaughtExceptionHandler();
    }

    void start() {
        app.registerActivityLifecycleCallbacks(this);
        Thread.setDefaultUncaughtExceptionHandler(this);
        Thread thread=new Thread(this,"Icebase startup");
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((t,e) -> {});
        thread.start();
    }

    // Reuse the startup thread so an exhausted heap need not create a crash writer.
    @Override public void run() {
        try {
            initialize();
            fatal.await();
            if (!closed && enabled) Icebase.reportNow(failure);
        } catch (Throwable ignored) {}
        finally { saved.countDown(); }
    }

    @Override public void uncaughtException(Thread thread, Throwable error) {
        try {
            if (enabled && !closed) {
                failure=error;
                fatal.countDown();
                saved.await(480,TimeUnit.MILLISECONDS);
            }
        } catch (Throwable ignored) {}
        finally { if (previous!=null) previous.uncaughtException(thread,error); }
    }

    @SuppressWarnings("deprecation") // API 26 has only the int package flags and version code.
    private void initialize() {
        try {
            String version=options.version, build=options.build, name=options.name, tag=options.tag;
            String pkg=app.getPackageName();
            if (version==null || build==null) try {
                PackageInfo info=app.getPackageManager().getPackageInfo(pkg,0);
                if (version==null) version=info.versionName;
                if (build==null) build=String.valueOf(Build.VERSION.SDK_INT>=28 ? info.getLongVersionCode() : info.versionCode);
            } catch (Exception ignored) {}
            Path root=app.getNoBackupFilesDir().toPath();
            history=root.resolve("icebase-"+(name.matches("[a-z][a-z0-9_-]{0,31}") ? name : "app"));
            Icebase core=Icebase.configure().url(options.url).app(name).spool(root.toString())
                .version(version).build(build).packages(pkg+".").swing(false).server(false).details(options.details);
            core.mobile=this;
            if (tag!=null) core.tag(tag);
            if (options.maps) core.mapField=Wire.MAP_FIELD;
            options.declarations.forEach(core::declare);
            if (!closed) {
                boolean initial=enabled;
                core.enabled(initial).install();
                installed=true;
                if (initial!=enabled) Icebase.setEnabled(enabled);
                // A state change before install published the reporter could not wake it.
                Icebase.wake();
            }
        } catch (Throwable ignored) {}
    }

    @Override public void onActivityStarted(android.app.Activity activity) { change(1); }
    @Override public void onActivityStopped(android.app.Activity activity) { change(-1); }
    private void change(int delta) {
        state.activity(delta,SystemClock.elapsedRealtime());
        Icebase.wake();
    }
    @Override public void onActivityCreated(android.app.Activity a,Bundle b) {}
    @Override public void onActivityPaused(android.app.Activity a) {}
    @Override public void onActivityResumed(android.app.Activity a) {}
    @Override public void onActivityDestroyed(android.app.Activity a) {}
    @Override public void onActivitySaveInstanceState(android.app.Activity a,Bundle b) {}

    @Override public String osVersion() { return String.valueOf(Build.VERSION.SDK_INT); }
    @Override public boolean active() { return enabled && failure==null && state.active(); }
    @Override public boolean foreground() { return state.foreground(); }
    @Override public boolean probing() { return Build.VERSION.SDK_INT<30 && foreground(); }
    @Override public boolean rotate() { return state.takeRotation(); }
    void changeConsent(boolean on) {
        enabled=on;
        if (installed) Icebase.setEnabled(on);
    }

    @Override public void consent(boolean on) { enabled=on; }
    @Override public void clear() {
        scanned=false;
        try {
            Files.deleteIfExists(History.temporary(history));
            Files.deleteIfExists(history);
        } catch (Exception ignored) {}
    }
    @Override public long tick(Reporter reporter,Config config) {
        if (!scanned && Build.VERSION.SDK_INT>=30 && failure==null) {
            scanned=true;
            try { Exits.scan(app,history,config,reporter,start); } catch (Throwable ignored) {}
        }
        if (watch==null && probing()) watch=new MainWatch();
        if (watch!=null) watch.check(active() && foreground());
        return watch==null ? 1000 : 250;
    }
    @Override public void close() {
        closed=true;
        fatal.countDown();
        IcebaseAndroid.release(this);
        if (Thread.getDefaultUncaughtExceptionHandler()==this) Thread.setDefaultUncaughtExceptionHandler(previous);
        if (app!=null) app.unregisterActivityLifecycleCallbacks(this);
    }
}
