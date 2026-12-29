package com.frostwire.icebase;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SetupTest extends LiveServer {
    static class Demo {
        public static void main(String[] args) {
            Icebase.start();
            Icebase.start();
        }
    }

    private String run(String... settings) throws Exception {
        List<String> command = new ArrayList<>(List.of(System.getProperty("java.home")+"/bin/java",
            "-cp",System.getProperty("client.jar")+java.io.File.pathSeparator+
                Path.of(SetupTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
            "-Dicebase.spool="+dir,"-Dicebase.test=true"));
        command.addAll(List.of(settings));
        command.add(Demo.class.getName());
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            assertTrue(p.waitFor(8,TimeUnit.SECONDS));
            String log = new String(p.getInputStream().readAllBytes());
            assertEquals(0,p.exitValue(),log);
            return log;
        } finally { p.destroyForcibly(); }
    }

    private void warning(String key, String... settings) throws Exception {
        String log = run(settings);
        assertEquals(1,log.lines().count(),log);
        assertTrue(log.contains(key),log);
        assertFalse(log.contains("PRIVATE"),log);
    }

    @Test void guidance() throws Exception {
        warning("ICEBASE_URL");
        warning("ICEBASE_URL","-Dicebase.url=https://localhost/PRIVATE");
        warning("ICEBASE_APP","-Dicebase.url="+url,"-Dicebase.app=PRIVATE","-Dicebase.preview=true");
        serve();
        warning("ICEBASE_APP","-Dicebase.url="+url,"-Dicebase.app=missing");
        warning("ICEBASE_APP","-Dicebase.url="+url);
    }

    @Test void oneTestOnImmediateExit() throws Exception {
        serve();
        assertEquals("",run("-Dicebase.url="+url,"-Dicebase.app=app"));
        assertTrue(reports().contains("\"exception_class\":\"IcebaseTestCrash\""),reports());
        assertEquals("1",query("icebase","SELECT count(*) FROM reports"));
        assertEquals("",run("-Dicebase.url="+url,"-Dicebase.app=app","-Dicebase.enabled=false"));
        assertEquals("1",query("icebase","SELECT count(*) FROM reports"));
    }
}
