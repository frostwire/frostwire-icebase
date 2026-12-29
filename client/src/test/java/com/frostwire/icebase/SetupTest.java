package com.frostwire.icebase;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SetupTest extends LiveServer {
    private static final String NOTICE = "Icebase: ICEBASE_TEST is on. Turn it off after checking the dashboard.";

    static class Demo {
        public static void main(String[] args) throws Exception {
            Icebase.start();
            Icebase.start();
            if (Boolean.getBoolean("exercise")) {
                Icebase.report(new IllegalStateException());
                Thread.sleep(1000);
            }
        }
    }

    private String run(String... settings) throws Exception {
        return launch("true",settings);
    }

    private String launch(String test, String... settings) throws Exception {
        List<String> command = new ArrayList<>(List.of(System.getProperty("java.home")+"/bin/java",
            "-cp",System.getProperty("client.jar")+java.io.File.pathSeparator+
                Path.of(SetupTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
            "-Dicebase.spool="+dir));
        command.addAll(List.of(settings));
        command.add(Demo.class.getName());
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("ICEBASE_TEST",test);
        Process p = builder.start();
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

    @Test void badTestSetting() throws Exception {
        for (String value : List.of("1","TRUE"))
            assertEquals(List.of("Icebase: invalid icebase.test"),
                launch(value,"-Dicebase.url="+url,"-Dicebase.app=app").lines().toList());
    }

    @Test void immediateExitCanMissAnUnregisteredId() throws Exception {
        serve();
        assertEquals("",launch("false","-Dicebase.url="+url,"-Dicebase.app=missing"));
        assertEquals("",reports());
    }

    @Test void testLeavesAllMemorySlotsFree() throws Exception {
        Icebase options = options().app("app");
        options.values.put("test","true");
        Reporter reporter = new Reporter(new Config(options));
        var field = Reporter.class.getDeclaredField("queue");
        field.setAccessible(true);
        assertEquals(32,((java.util.concurrent.BlockingQueue<?>)field.get(reporter)).remainingCapacity());
    }

    @Test void testCannotEvictAnOfflineReport() throws Exception {
        Spool spool = new Spool(new Config(options().app("app")));
        List<Path> files = new ArrayList<>();
        for (int i = 0; i < Spool.MAX; i++) files.add(spool.save("{\"id\":"+i+"}"));
        run("-Dicebase.url="+url,"-Dicebase.app=app");
        for (Path file : files) assertTrue(Files.exists(file));
    }

    @Test void guidance() throws Exception {
        warning("ICEBASE_URL");
        warning("ICEBASE_URL","-Dicebase.url=https://localhost/PRIVATE");
        warning("ICEBASE_APP","-Dicebase.url="+url,"-Dicebase.app=PRIVATE","-Dicebase.preview=true");
        serve();
        for (String app : List.of("missing","")) {
            String log = app.isEmpty() ? run("-Dicebase.url="+url) : run("-Dicebase.url="+url,"-Dicebase.app="+app);
            assertEquals(2,log.lines().count(),log);
            assertEquals(1,log.lines().filter(NOTICE::equals).count(),log);
            assertTrue(log.contains("ICEBASE_APP"),log);
            assertFalse(log.contains("PRIVATE"),log);
        }
    }

    @Test void testLaunchSendsOnlyTheSample() throws Exception {
        serve();
        run("-Dicebase.url="+url,"-Dicebase.app=app","-Dexercise=true");
        assertTrue(reports().contains("IcebaseTestCrash"),reports());
        assertEquals("",query("release-metrics","SELECT platform,crashed,stalled FROM session_hours"));
        assertEquals("1",query("icebase","SELECT count(*) FROM reports"));
    }

    @Test void oneTestOnImmediateExit() throws Exception {
        serve();
        assertEquals(List.of(NOTICE),run("-Dicebase.url="+url,"-Dicebase.app=app").lines().toList());
        assertTrue(reports().contains("\"exception_class\":\"IcebaseTestCrash\""),reports());
        assertEquals("1",query("icebase","SELECT count(*) FROM reports"));
        assertEquals("",run("-Dicebase.url="+url,"-Dicebase.app=app","-Dicebase.enabled=false"));
        assertEquals("1",query("icebase","SELECT count(*) FROM reports"));
    }
}
