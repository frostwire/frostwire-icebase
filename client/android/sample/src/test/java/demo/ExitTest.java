package demo;

import android.app.*;
import com.frostwire.icebase.*;
import java.io.*;
import java.nio.file.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,31,36},application=Application.class)
public class ExitTest {
    @After public void close() { Icebase.stop(); }

    private static void start(Application app) {
        IcebaseAndroid.configure(app).url("https://reports.invalid").app("android").install();
    }

    private static String rows(File root) throws Exception {
        StringBuilder result = new StringBuilder();
        for (File dir : root.listFiles(File::isDirectory)) {
            for (File f : dir.listFiles((base,name) -> name.endsWith(".json")))
                result.append(new String(Files.readAllBytes(f.toPath()))).append('\n');
        }
        return result.toString();
    }

    @Test public void replayOnce() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        File root=app.getNoBackupFilesDir();
        String trace="\"main\" tid=1\n  at demo.Ui.paint(Private.java:23)\n";
        // tid 7, thread 7, rel_pc 42. The absolute PC and path must stay local.
        byte[] nativeTrace={48,7,(byte)130,1,25,8,7,18,21,34,19,8,42,16,99,50,13,
            '/','p','r','i','v','a','t','e','/','a','.','s','o'};
        long time=System.currentTimeMillis()-5000;
        try (DataOutputStream out=new DataOutputStream(new FileOutputStream(new File(root,"icebase-android")))) {
            out.writeInt(12);
            out.writeLong(time-1000);
            out.writeLong(time-2000);
            out.writeUTF("old");
            out.writeUTF("41");
        }
        for (int kind : new int[]{ApplicationExitInfo.REASON_ANR,ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_LOW_MEMORY,ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE}) {
            Shadows.shadowOf(app.getSystemService(ActivityManager.class)).addApplicationExitInfo(
                ApplicationExitInfoBuilder.newBuilder().setPid(12).setProcessName(Application.getProcessName())
                    .setTimestamp(time+kind).setReason(kind).setImportance(100)
                    .setDescription("Input dispatching timed out private")
                    .setTraceInputStream(new ByteArrayInputStream(kind==ApplicationExitInfo.REASON_CRASH_NATIVE ? nativeTrace : trace.getBytes())).build());
        }
        for (int importance : new int[]{400,1000}) {
            Shadows.shadowOf(app.getSystemService(ActivityManager.class)).addApplicationExitInfo(
                ApplicationExitInfoBuilder.newBuilder().setPid(12).setProcessName(Application.getProcessName())
                    .setTimestamp(time+importance).setReason(ApplicationExitInfo.REASON_LOW_MEMORY)
                    .setImportance(importance).build());
        }
        start(app);
        for (int i=0;i<200 && rows(root).split("\n").length<5;i++) Thread.sleep(10);
        Icebase.stop();
        String data=rows(root);
        assertTrue(data,data.contains("\"reason\":\"low_memory\",\"importance\":\"foreground\""));
        assertFalse(data,data.contains("\"importance\":\"cached\""));
        assertFalse(data,data.contains("\"importance\":\"gone\""));
        assertEquals(data,5,data.split("\n").length);
        assertTrue(data,data.contains("\"violation_class\":\"input\""));
        assertTrue(data,data.contains("demo.Ui"));
        assertTrue(data,data.contains("\"report_type\":\"process_exit\""));
        assertTrue(data,data.contains("\"reason\":\"native\",\"importance\":\"foreground\""));
        assertEquals(android.os.Build.VERSION.SDK_INT>=31,data.contains("\"native_frames\":[{\"library\":\"a.so\",\"function\":\"\",\"build_id\":\"\",\"rel_pc\":\"2a\"}]"));
        assertTrue(data,data.contains("\"app_build\":\"41\""));
        assertFalse(data,data.toLowerCase().contains("private"));
        start(app);
        Thread.sleep(300);
        Icebase.stop();
        assertEquals(5,rows(root).split("\n").length);
        IcebaseAndroid.configure(app).url("https://reports.invalid").enabled(false).install();
        Thread.sleep(300);
        Icebase.stop();
        assertEquals("",rows(root));
        start(app);
        Thread.sleep(300);
        Icebase.stop();
        assertEquals("",rows(root));
    }
}
