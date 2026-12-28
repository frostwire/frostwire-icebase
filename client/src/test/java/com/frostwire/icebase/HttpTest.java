package com.frostwire.icebase;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpTest {
    @org.junit.jupiter.api.io.TempDir Path root;

    @Test void applications() {
        List<String> cases = new ArrayList<>(List.of("two","three","four","jetty","flux","warFirst","warLast","disabled"));
        if (Runtime.version().feature()>=21) cases.add("virtual");
        assertAll(cases.parallelStream().map(name -> () -> run(name)));
    }

    private void run(String name) throws Exception {
        LiveServer live = new LiveServer() {};
        live.dir = Files.createDirectory(root.resolve(name));
        live.address();
        Path log = live.dir.resolve("output");
        String libs = switch(name) {
            case "warFirst","warLast","virtual","disabled" -> "three";
            default -> name;
        };
        try {
            live.serve("server");
            ProcessBuilder b = new ProcessBuilder(System.getProperty("java.home")+"/bin/java",
                "-Xmx192m","-XX:ActiveProcessorCount=3","-Djava.io.tmpdir="+live.dir,
                "-Dspring.threads.virtual.enabled="+name.equals("virtual"),
                "-Dicebase.enabled="+!name.equals("disabled"),"-Dicebase.app=app",
                "-Dicebase.url="+live.url,"-Dicebase.spool="+live.dir,"-Dicebase.stuck.seconds=1",
                "-cp",System.getProperty("http."+libs),"demo.Site",name);
            Process child = b.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try { assertTrue(child.waitFor(50,TimeUnit.SECONDS),name); }
            finally { if (child.isAlive()) child.destroyForcibly().waitFor(); }
            assertEquals(0,child.exitValue(),() -> name+read(log));
            String data = live.reports();
            String counts = live.query("release-metrics","SELECT sum(requests),sum(failed_requests),sum(stuck_requests) FROM request_hours");
            boolean flux = name.equals("flux");
            assertAll(name,
                () -> assertEquals(flux ? "12|4|1" : name.equals("three") ? "15|4|1" : "14|4|1",counts,name),
                () -> assertEquals(flux ? "1" : "3",live.query("icebase","SELECT count(*) FROM reports WHERE report_type='crash'"),name),
                () -> assertTrue(data.contains("\"method\":\"broken\""),name),
                () -> assertTrue(flux || data.contains("\"method\":\"handled\""),name),
                () -> assertTrue(flux || data.contains("UnsupportedOperationException"),name),
                () -> assertTrue(data.contains("\"method\":\"slow\""),name),
                () -> assertFalse(data.contains("PRIVATE"),name));
            Files.delete(log);
            try (var files = Files.walk(live.dir)) {
                for (Path file : files.filter(Files::isRegularFile).toList())
                    assertFalse(read(file).contains("PRIVATE"),name+" "+file);
            }
        } finally { live.close(); }
    }

    private static String read(Path file) {
        try { return Files.readString(file,java.nio.charset.StandardCharsets.ISO_8859_1); }
        catch (Exception e) { throw new AssertionError(e); }
    }
}
