package demo;

import android.app.Application;
import com.frostwire.icebase.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={26,36},application=Application.class)
public class PresenceTest {
    @After public void close() { Icebase.stop(); }

    @Test public void consentAndService() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        File root=app.getNoBackupFilesDir();
        try (ServerSocket local=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            String url="http://127.0.0.1:"+local.getLocalPort();
            IcebaseAndroid.configure(app).url(url).enabled(false).install();
            IcebaseAndroid.working(true);
            local.setSoTimeout(300);
            assertThrows(SocketTimeoutException.class,local::accept);
            Icebase.reportNow(new Error());
            Icebase.stop();
            assertEquals(0,root.list().length);
            IcebaseAndroid.configure(app).url(url).install();
            assertThrows(SocketTimeoutException.class,local::accept);
            IcebaseAndroid.working(true);
            local.setSoTimeout(3000);
            try (Socket beat=local.accept()) {
                beat.setSoTimeout(2000);
                BufferedReader in=new BufferedReader(new InputStreamReader(beat.getInputStream()));
                String path=in.readLine();
                assertTrue(path,path.startsWith("POST /presence.php "));
                int length=0;
                String header;
                while (!(header=in.readLine()).isEmpty())
                    if (header.startsWith("Content-Length: ")) length=Integer.parseInt(header.substring(16));
                assertTrue(length>0 && length<=512);
                char[] chars=new char[length];
                for (int i=0;i<length;i++) chars[i]=(char)in.read();
                String json=new String(chars);
                assertTrue(json,json.contains("\"stall_reports\":0"));
                assertTrue(json,json.contains("\"app_build\":\"42\""));
                System.out.println("heartbeat body bytes "+length);
                beat.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: 17\r\n\r\n{\"accepted\":true}".getBytes());
            }
            IcebaseAndroid.working(false);
        }
    }
}
