package com.frostwire.icebase;

import android.app.Application;
import android.content.Context;
import android.os.*;
import java.util.Map;
import java.util.function.Supplier;

/** Android entry point. Install in the main process at Application startup. */
public final class IcebaseAndroid {
    private static volatile AndroidRuntime current;
    private final Context context;
    String url, name="android", version, build, tag;
    boolean enabled=true, maps;
    Supplier<? extends Map<String,?>> details;
    final Map<String,String> declarations=new java.util.HashMap<>();

    private IcebaseAndroid(Context context) { this.context=context; }

    /** Starts configuration.
     * @param context application
     * @return new builder */
    public static IcebaseAndroid configure(Context context) { return new IcebaseAndroid(context); }
    /** Sets the destination.
     * @param value Icebase origin
     * @return this builder */
    public IcebaseAndroid url(String value) { url=value; return this; }
    /** Sets the application id.
     * @param value registered Android application id
     * @return this builder */
    public IcebaseAndroid app(String value) { name=value; return this; }
    /** Overrides the version.
     * @param value release override
     * @return this builder */
    public IcebaseAndroid version(String value) { version=value; return this; }
    /** Overrides the build.
     * @param value build override
     * @return this builder */
    public IcebaseAndroid build(String value) { build=value; return this; }
    /** Sets consent.
     * @param value initial consent
     * @return this builder */
    public IcebaseAndroid enabled(boolean value) { enabled=value; return this; }
    /** Tags reports.
     * @param value development tag
     * @return this builder */
    public IcebaseAndroid tag(String value) { tag=value; return this; }
    /** Includes validated R8 map IDs.
     * @param value true to send a full map ID from the stack when available
     * @return this builder */
    public IcebaseAndroid mapIds(boolean value) { maps=value; return this; }
    /** Supplies dynamic fields.
     * @param value optional report fields
     * @return this builder */
    public IcebaseAndroid details(Supplier<? extends Map<String,?>> value) { details=value; return this; }
    /** Declares an extra.
     * @param field dynamic extra name
     * @param rule server field type and limit
     * @return this builder */
    public IcebaseAndroid declare(String field,String rule) { declarations.put(field,rule); return this; }

    /** Installs once. All package, history and disk work runs in the background. */
    public void install() {
        synchronized (IcebaseAndroid.class) {
            if (current!=null || context==null || url==null) return;
            try {
                Application app=(Application)(context instanceof Application ? context : context.getApplicationContext());
                current=new AndroidRuntime(app,this);
                current.start();
            } catch (Throwable ignored) { if (current!=null) current.close(); }
        }
    }

    static synchronized void release(AndroidRuntime runtime) {
        if (current==runtime) current=null;
    }

    /** Changes consent even while startup is still in progress.
     * @param value whether reporting is allowed */
    public static void setEnabled(boolean value) {
        AndroidRuntime runtime=current;
        if (runtime!=null) runtime.changeConsent(value);
    }

    /** Marks ongoing work such as a foreground service.
     * @param value true from start until work ends */
    public static void working(boolean value) {
        AndroidRuntime c=current;
        if (c!=null) {
            c.state.working(value,SystemClock.elapsedRealtime());
            Icebase.wake();
        }
    }

}
