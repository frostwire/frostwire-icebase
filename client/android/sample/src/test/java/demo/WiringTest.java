package demo;

import android.app.Application;
import com.frostwire.icebase.*;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={26,30,31,36}, application=Application.class)
public class WiringTest {
    @Test @Config(sdk=30) public void stuckCallbackStillChains() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        Thread.UncaughtExceptionHandler old=Thread.getDefaultUncaughtExceptionHandler();
        AtomicBoolean chained=new AtomicBoolean();
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread,error) -> chained.set(true));
            IcebaseAndroid.configure(app).url("https://reports.invalid").details(() -> {
                try { Thread.sleep(60000); } catch (InterruptedException ignored) {}
                throw new Error();
            }).install();
            long start=System.nanoTime();
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(),new Error());
            assertTrue(chained.get());
            assertTrue(System.nanoTime()-start<650000000L);
        } finally {
            Icebase.stop();
            Thread.setDefaultUncaughtExceptionHandler(old);
        }
    }

    @Test public void repeatedInstallationCost() {
        Application app=RuntimeEnvironment.getApplication();
        Thread.UncaughtExceptionHandler old=Thread.getDefaultUncaughtExceptionHandler();
        long[] elapsed=new long[11];
        try {
            Thread.setDefaultUncaughtExceptionHandler((t,e) -> {});
            for (int i=0;i<elapsed.length;i++) {
                IcebaseAndroid builder=IcebaseAndroid.configure(app).url("https://reports.invalid");
                long start=System.nanoTime();
                builder.install();
                elapsed[i]=System.nanoTime()-start;
                Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(),new Error());
                Icebase.stop();
            }
            java.util.Arrays.sort(elapsed);
            System.out.println("install 11 runs median ns "+elapsed[5]+" max ns "+elapsed[10]);
        } finally {
            Icebase.stop();
            Thread.setDefaultUncaughtExceptionHandler(old);
        }
    }

    @Test public void fatalBeforeFirstActivity() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        File root = app.getNoBackupFilesDir();
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        AtomicBoolean chained = new AtomicBoolean();
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread,error) -> chained.set(true));
            long start = System.nanoTime();
            IcebaseAndroid builder=IcebaseAndroid.configure(app).url("https://reports.invalid").app("android");
            long install=System.nanoTime();
            builder.install();
            long end=System.nanoTime();
            System.out.println("install ns " + (end-install));
            System.out.println("configure and install ns " + (end-start));
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(),new Error("private"));
            assertTrue(chained.get());
            try (var paths = Files.walk(root.toPath())) {
                String json = new String(Files.readAllBytes(paths.filter(p -> p.toString().endsWith(".json")).findFirst().get()));
                assertTrue(json,json.contains("\"app_build\":\"42\""));
                assertFalse(json.contains("private"));
            }
        } finally {
            Icebase.stop();
            Thread.setDefaultUncaughtExceptionHandler(old);
        }
    }
}
