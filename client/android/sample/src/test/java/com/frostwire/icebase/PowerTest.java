package com.frostwire.icebase;

import android.app.Application;
import android.os.Build;
import java.util.*;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk={26,36},application=Application.class,
    shadows=PowerTest.Link.class)
public class PowerTest {
    // Reuse one simulated link for all posts in a run. Only the timeout test
    // needs a real socket. In production each post requests Connection: close.
    @Implements(value=Transport.class,isInAndroidSdk=false)
    public static class Link {
        @Implementation protected boolean post(String json,boolean beat) {
            bodies.add(json);
            return !reject;
        }
    }

    private static final Queue<String> bodies=new ArrayDeque<>();
    private static boolean reject;
    private AndroidRuntime runtime;
    private Reporter reporter;

    @Before public void setup() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        bodies.clear();
        reject=false;
        runtime=new AndroidRuntime(app,IcebaseAndroid.configure(app));
        runtime.state.working(true,1);
        Icebase options=Icebase.configure().url("https://reports.invalid")
            .spool(app.getNoBackupFilesDir().toString()).swing(false).server(false);
        options.mobile=runtime;
        reporter=new Reporter(new Config(options));
    }

    @Test public void serviceHour() {
        int wakes=0;
        for (long now=0;now<3600000;) {
            reporter.tick(now);
            long wait=reporter.mobileDelay(now);
            assertTrue(wait>0);
            now+=wait;
            wakes++;
        }
        System.out.println("service wakes "+wakes+" posts "+bodies.size());
        assertEquals(15,bodies.size());
        assertEquals(15,wakes);
    }

    @Implements(value=Reporter.class,isInAndroidSdk=false)
    public static class StartingWorker {
        static int wakes;
        @Implementation protected void start() {
            // Activity starts after the worker goes idle, before publication.
            Icebase.wake();
        }
        @Implementation protected void wake() { wakes++; }
    }

    @Test @org.robolectric.annotation.Config(shadows=StartingWorker.class)
    public void wakeAfterInstall() {
        Application app=RuntimeEnvironment.getApplication();
        AndroidRuntime startup=new AndroidRuntime(app,IcebaseAndroid.configure(app).url("https://reports.invalid"));
        StartingWorker.wakes=0;
        try {
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(startup,"initialize");
            assertEquals(1,StartingWorker.wakes);
        } finally { Icebase.stop(); }
    }

    @Test public void quietFailures() {
        reporter.tick(0);
        String first=bodies.remove();
        reject=true;
        reporter.tick(240000);
        assertEquals(60000,reporter.mobileDelay(240000));
        reporter.tick(299999);
        assertEquals(1,bodies.size());
        reject=false;
        reporter.tick(300000);
        assertEquals(240000,reporter.mobileDelay(300000));
        reject=true;
        for (long now=540000;now<=660000;now+=60000) {
            reporter.tick(now);
            assertEquals(now<660000 ? 60000 : 240000,reporter.mobileDelay(now));
        }
        assertEquals(5,bodies.size());
        for (String body : bodies) assertEquals(first,body);
    }

    @Test public void transitions() {
        assertEquals(0,reporter.mobileDelay(0));
        reporter.tick(0);
        String first=bodies.remove();
        runtime.onActivityStarted(null);
        assertEquals(Build.VERSION.SDK_INT<30 ? 250 : 1000,reporter.mobileDelay(10000));
        reporter.tick(60000);
        assertEquals(first,bodies.remove());
        runtime.onActivityStopped(null);
        assertEquals(230000,reporter.mobileDelay(70000));
        runtime.state.working(false,70000);
        assertEquals(Long.MAX_VALUE,reporter.mobileDelay(70000));
        runtime.state.working(true,1870000);
        reporter.tick(1870000);
        assertNotEquals(first,bodies.remove());
    }

    @Test public void countsAndQueue() {
        long now=Reporter.now();
        reporter.tick(now);
        String first=bodies.remove();
        reporter.offer(new IllegalArgumentException());
        reporter.stall("freeze",new StackTraceElement[0],null,0);
        reporter.step(false);
        assertTrue(bodies.remove().contains("IllegalArgumentException"));
        reporter.step(false);
        reporter.tick(now+1000);
        assertTrue(bodies.remove().contains("freeze"));
        reporter.tick(now+2000);
        assertEquals(58000,reporter.mobileDelay(now+2000));
        reject=true;
        reporter.tick(now+60000);
        String counted=first.replace("reports\":0","reports\":1");
        assertEquals(counted,bodies.remove());
        assertEquals(60000,reporter.mobileDelay(now+60000));
        reject=false;
        reporter.tick(now+120000);
        assertEquals(counted,bodies.remove());
        assertEquals(240000,reporter.mobileDelay(now+120000));
    }

    @Test public void retryBeforeNextBeat() {
        long now=Reporter.now();
        reporter.tick(now);
        bodies.remove();
        reject=true;
        reporter.historical(null,"native","foreground",null);
        reporter.tick(now);
        String report=bodies.remove();
        long delay=reporter.mobileDelay(now);
        assertTrue(delay>=1000 && delay<10000);
        reject=false;
        reporter.tick(now+delay);
        assertEquals(report,bodies.remove());
        reporter.tick(now+delay+100);
        assertEquals(240000-delay-100,reporter.mobileDelay(now+delay+100));
    }
}
