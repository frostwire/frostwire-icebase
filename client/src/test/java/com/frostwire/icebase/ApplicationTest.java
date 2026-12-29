package com.frostwire.icebase;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApplicationTest extends LiveServer {
    private static final StackTraceElement[] TRACE = {new StackTraceElement("demo.Ui","paint",null,17)};

    private static String fingerprint(String input) throws Exception {
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test void externalDetector() throws Exception {
        serve();
        Thread caller = Thread.currentThread();
        AtomicInteger calls = new AtomicInteger();
        options().tag("dev").declare("note","text:800").details(() -> {
            if (caller != Thread.currentThread()) calls.incrementAndGet();
            return Map.of("note","a \"quote\" \\", "uptime_s",42,"thread_peak",1000001,
                "thread_groups",List.of(Map.of("name","worker","count",1,"alloc_mb",Long.MAX_VALUE)));
        }).install();
        for (int i=0;i<20;i++) Icebase.reportStall("draw",TRACE,Map.of(
            "gc_window_ms",5,"gc_count",2,"gc_time_ms",6,"process_cpu_ms",14745600000L,
            "system_cpu_pct",101,"cpu_threads",List.of(Map.of("name","ui","cpu_ms",7))));
        Icebase.reportStall(100);
        for (int i=0;i<12;i++) Icebase.reportStall("other"+i,null,null);
        await(() -> reports().lines().count()==10);
        Icebase.stop();
        assertEquals(10,calls.get());
        assertEquals(fingerprint("strictmode|app|dev:draw|demo.Ui::paint:17")+"\n"+fingerprint("watchdog|app|"),
            query("icebase","SELECT issue_fingerprint FROM reports ORDER BY id LIMIT 2"));
        assertEquals("10|10",query("icebase","SELECT count(*),count(distinct issue_fingerprint) FROM reports"));
        assertEquals("strictmode|dev:draw|17|42|14745600000|7|worker|a \"quote\" \\",query("icebase",
            "SELECT json_extract(payload_json,'$.report_type'),json_extract(payload_json,'$.violation_class'),"+
            "json_extract(payload_json,'$.stack_frames[0].line'),json_extract(payload_json,'$.uptime_s'),"+
            "json_extract(payload_json,'$.process_cpu_ms'),json_extract(payload_json,'$.cpu_threads[0].cpu_ms'),"+
            "json_extract(payload_json,'$.thread_groups[0].name'),json_extract(payload_json,'$.note') FROM reports ORDER BY id LIMIT 1"));
        assertEquals("100",query("icebase","SELECT json_extract(payload_json,'$.missed_heartbeats') FROM reports WHERE json_extract(payload_json,'$.report_type')='watchdog'"));
        assertFalse(reports().matches("(?s).*(gc_count|gc_window_ms|gc_time_ms|system_cpu_pct|thread_peak).*"));
    }

    @Test void pairedExtrasAndLimits() throws Exception {
        serve();
        options().declare("ready","bool+duration").declare("duration","int:5")
            .declare("note","text:800").details(() -> Map.of("ready",true,"duration",6,
                "note","x".repeat(801),"java_vendor","a".repeat(64),"thread_count",1000000)).install();
        Icebase.reportStall("work",TRACE,Map.of("gc_window_ms",3600000,"gc_count",0,
            "gc_time_ms",3600000,"system_cpu_pct",100,"phys_free_mb",1L<<40));
        await(() -> reports().contains("strictmode"));
        assertEquals("1000000|64|3600000|100|1099511627776",query("icebase",
            "SELECT json_extract(payload_json,'$.thread_count'),length(json_extract(payload_json,'$.java_vendor')),"+
            "json_extract(payload_json,'$.gc_time_ms'),json_extract(payload_json,'$.system_cpu_pct'),"+
            "json_extract(payload_json,'$.phys_free_mb') FROM reports"));
        assertFalse(reports().matches("(?s).*(ready|duration|note).*"));
        Icebase.stop();
        options().declare("ready","bool+duration").declare("duration","int:5")
            .details(() -> Map.of("ready",false,"duration",5)).install();
        Icebase.reportStall(4);
        await(() -> reports().contains("\"ready\":false"));
    }

    @Test void emergencyKinds() {
        Emergency emergency=new Emergency(new Wire(new Config(options())));
        String[] messages={"Java heap space","GC overhead limit exceeded","Metaspace","Compressed class space",
            "unable to create native thread","Direct buffer memory","Requested array size exceeds VM limit","private"};
        String[] kinds={"heap","gc_overhead","metaspace","compressed_class","native_thread","direct_buffer","array_size","other"};
        for (int i=0;i<messages.length;i++) {
            String payload=emergency.pick(new OutOfMemoryError(messages[i]));
            assertTrue(payload.contains("\"oom_kind\":\""+kinds[i]+"\""));
            assertFalse(payload.contains(messages[i]));
        }
    }

    @Test void singleIdentifierCanLeaveAsMissingClass() {
        String json = new Wire(new Config(options().app("app"))).crash(new ClassNotFoundException("ExampleIdentifier"));
        assertTrue(json.contains("\"missing_class\":\"ExampleIdentifier\""));
    }

    @Test void fatalReplay() throws Exception {
        serve();
        options().tag("dev").install();
        Icebase.reportNow(new NoClassDefFoundError("demo/Missing"));
        Icebase.reportNow(new ClassFormatError("demo/Invalid"));
        Icebase.reportNow(new ClassNotFoundException("private words"));
        Icebase.reportNow(new OutOfMemoryError("Java heap space"));
        Icebase.stop();
        assertEquals("",reports());
        options().install();
        await(() -> reports().lines().count()==4);
        assertEquals("dev:java.lang.ClassFormatError||\ndev:java.lang.ClassNotFoundException||\n"+
            "dev:java.lang.NoClassDefFoundError|demo/Missing|\ndev:java.lang.OutOfMemoryError||heap",
            query("icebase","SELECT json_extract(payload_json,'$.exception_class'),json_extract(payload_json,'$.missing_class'),json_extract(payload_json,'$.oom_kind') FROM reports ORDER BY 1"));
        assertFalse(reports().contains("private"));
    }

    @Test void exitFallsBackAfterBadRequest() throws Exception {
        // A desktop server understands the old crash but rejects process_exit.
        serve("desktop");
        Reporter reporter=new Reporter(new Config(options().tag("dev")));
        StringBuilder frames=new StringBuilder("[{\"library\":\"demo.so\",\"function\":\"draw\",\"build_id\":\"\",\"rel_pc\":\"12c\"}]");
        reporter.historical(new String[]{"old","41"},"native","foreground",null,frames);
        reporter.step(false);
        assertEquals("1|41|crash|dev:system-exit:foreground:native|[]",query("icebase",
            "SELECT count(*),app_build,report_type,json_extract(payload_json,'$.exception_class'),"+
            "json_extract(payload_json,'$.stack_frames') FROM reports"));
        assertFalse(reports().contains("demo.so"));
    }

    @Test void priorAndroidRelease() throws Exception {
        serve("android");
        String id="r8-map-id-"+"a".repeat(64);
        StackTraceElement frame=new StackTraceElement("a.b","c",id,611);
        Icebase options=options().version("new").build("43");
        options.mapField="r8_map_id";
        Reporter reporter=new Reporter(new Config(options));
        reporter.historical(new String[]{"old","42"},"input","foreground",new StackTraceElement[]{frame,frame});
        reporter.historical(null,"system","cached",null);
        reporter.step(false);
        Thread.sleep(120);
        reporter.step(false);
        assertEquals("old|42|input|"+id+"\n0|0||",query("icebase",
            "SELECT app_version,app_build,json_extract(payload_json,'$.violation_class'),"+
            "json_extract(payload_json,'$.r8_map_id') FROM reports ORDER BY id"));
        assertEquals(1,reports().split(id,-1).length-1);
        assertTrue(reports().contains("system-exit:cached:system"));
    }

    @Test void knownZeroAndOverflow() throws Exception {
        serve();
        Reporter quiet = new Reporter(new Config(options()));
        quiet.step(false);
        assertEquals("1|0",query("release-metrics","SELECT stall_known,stalled FROM session_hours"));
        Reporter busy = new Reporter(new Config(options()));
        for (int i=0;i<60;i++) busy.stall("fixed",TRACE,null,0);
        busy.step(false);
        assertEquals("2|1",query("release-metrics","SELECT sum(stall_known),sum(stalled) FROM session_hours"));
    }

    @Test void hungFatalAndThrowingDetails() throws Exception {
        options().details(() -> { throw new Error(); }).install();
        long start = System.nanoTime();
        Icebase.reportNow(new Error() {
            @Override public Throwable getCause() {
                try { Thread.sleep(60000); } catch (InterruptedException ignored) {}
                return null;
            }
        });
        assertTrue(System.nanoTime()-start<TimeUnit.MILLISECONDS.toNanos(650));
        Icebase.report(new Error());
        Icebase.stop();
        try (var paths = Files.walk(dir)) {
            assertEquals(2,paths.filter(p -> p.toString().endsWith(".json")).count());
        }
    }

    @Test void timeoutAndOptOut() throws Exception {
        serve("android");
        options().details(() -> {try { Thread.sleep(60000); } catch (InterruptedException ignored) {}
            return Map.of("thread_peak",7); }).install();
        Icebase.report(new Error());
        await(() -> reports().contains("java.lang.Error"));
        assertFalse(reports().contains("thread_peak"));
        Icebase.reportNow(new AssertionError());
        Icebase.stop();
        options().enabled(false).install();
        Icebase.reportStall(1);
        Icebase.reportNow(new Error());
        Icebase.stop();
        try (var paths = Files.walk(dir)) {
            assertFalse(paths.anyMatch(p -> p.toString().endsWith(".json")));
        }
        options().enabled(false).spool(dir.resolve("absent").toString()).install();
        Icebase.stop();
        assertFalse(Files.exists(dir.resolve("absent")));
    }
}
