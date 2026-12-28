package com.frostwire.icebase;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.*;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class CoreTest {
    @TempDir Path dir;
    Icebase options() {
        return Icebase.configure().url("http://127.0.0.1").spool(dir.toString()).swing(false);
    }
    Wire wire() { return new Wire(new Config(options())); }

    @AfterEach void stop() { Icebase.stop(); }

    @Test void secureOriginsOnly() {
        for (String s : new String[]{"http://example.invalid", "http://localhost.example.invalid",
            "http://localhost@other.invalid", "file:///tmp", "https://example.invalid?key=x",
            "https://example.invalid:65536", "https://example.invalid/path"})
            assertNull(Config.origin(s), s);
        for (String s : new String[]{"https://example.invalid","http://127.0.0.1:8787","http://[::1]/","http://localhost"})
            assertNotNull(Config.origin(s), s);
    }

    @Test void precedenceAndBadConfiguration() {
        PrintStream old = System.err;
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        String prior = System.setProperty("icebase.app", "prop");
        try {
            System.setErr(new PrintStream(log));
            assertEquals("prop", new Config(options()).app);
            assertEquals("explicit", new Config(options().app("explicit")).app);
            for (int i = 0; i < 3; i++) {
                Config c = new Config(options().stuckSeconds(-9));
                assertEquals(5000, c.threshold);
            }
            assertEquals(1, log.toString().lines().filter(l -> l.contains("icebase.stuck.seconds")).count());
            assertFalse(log.toString().contains("-9"));
        } finally {
            System.setErr(old);
            if (prior == null) System.clearProperty("icebase.app");
            else System.setProperty("icebase.app", prior);
        }
    }

    @Test void privacyAndHostileStacks() {
        class Broken extends RuntimeException {
            Throwable cause;
            @Override public Throwable getCause() { return cause; }
            @Override public StackTraceElement[] getStackTrace() { throw new AssertionError(); }
            @Override public String getMessage() { throw new AssertionError(); }
        }
        Broken a = new Broken(), b = new Broken();
        a.cause = b;
        b.cause = a;
        String json = wire().crash(a);
        assertTrue(json.contains("\"cause_frames\":[]"));
        assertTrue(json.contains("\"stack_frames\":[]"));
        StackTraceElement[] huge = new StackTraceElement[100000];
        Arrays.fill(huge, new StackTraceElement("example.Test", "run", "PRIVATE", -10));
        huge[0] = null;
        huge[1] = new StackTraceElement("bad/PRIVATE", "run", null, 0);
        huge[2] = new StackTraceElement("example.Ok", "PRIVATE\n", null, 0);
        huge[200] = new StackTraceElement("mine.Deep", "<init>", "PRIVATE", 7);
        Throwable t = new RuntimeException("PRIVATE", new IllegalStateException("PRIVATE", new Error())) {
            @Override public StackTraceElement[] getStackTrace() { return huge; }
        };
        json = new Wire(new Config(options().packages("mine."))).crash(t);
        assertFalse(json.contains("PRIVATE"));
        assertTrue(json.contains("\"cause_class\":\"java.lang.Error\""));
        assertTrue(json.contains("mine.Deep"));
        assertTrue(json.contains("\"line\":-2"));
        assertEquals(64, json.substring(0, json.indexOf("cause_class")).split("\"method\"").length - 1);
        assertTrue(json.length() <= 65536);
    }

    @Test void extrasCannotOverrideBuiltins() {
        String json = new Wire(new Config(options().field("platform", "bad").field("session_id", "bad")
            .field("bad_name", "bad path").field("batch", true).field("depth", 17L)
            .field("mode", "small"))).crash(new Error());
        assertFalse(json.contains("bad"));
        assertTrue(json.contains("\"depth\":17"));
        assertTrue(json.contains("\"batch\":true"));
        assertTrue(json.contains("\"mode\":\"small\""));
    }

    @Test void heartbeatIdentityAndCaps() {
        Wire w = wire();
        String a = w.beat(2000, 2000);
        assertEquals(a, w.beat(1000, 1000));
        assertNotEquals(a, wire().beat(1000, 1000));
        assertTrue(a.matches(".*\"session_id\":\"[0-9a-f]{32}\".*"));
        assertTrue(a.contains("\"crash_reports\":1000"));
        assertTrue(a.contains("\"stall_reports\":1000"));
        assertFalse(w.beat(0, -1).contains("stall_reports"));
    }

    @Test void limitsAndBackoff() {
        Limits l = new Limits();
        assertTrue(l.admit(0, "a"));
        assertFalse(l.admit(1, "a"));
        assertEquals(2, l.count);
        for (int i = 1; i < 10; i++) assertTrue(l.admit(i, "" + i));
        assertFalse(l.admit(59999, "new"));
        assertTrue(l.admit(60000, "a"));
        Set<Long> values = new HashSet<>();
        for (int i = 0; i < 32; i++) {
            long n = Limits.delay(2);
            values.add(n);
            assertTrue(n >= 4000 && n < 6000);
            assertTrue(Limits.delay(3) > n);
            assertTrue(Limits.delay(1000) < 384000);
        }
        assertTrue(values.size() > 1);
    }

    @Test void privateBoundedQueuesAndSharedParent() throws Exception {
        Spool a = new Spool(new Config(options().app("first")));
        Spool b = new Spool(new Config(options().app("second")));
        Path other = b.save("other");
        Path old = a.save("old");
        Files.setLastModifiedTime(old, FileTime.fromMillis(System.currentTimeMillis() - DAYS.toMillis(8)));
        assertNull(a.first());
        assertFalse(Files.exists(old));
        for (int i = 0; i < 35; i++) a.save("event" + i);
        try (var files = Files.list(old.getParent())) { assertEquals(32, files.count()); }
        assertThrows(IOException.class, () -> a.save("a".repeat(65537)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(old.getParent())));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(a.first())));
        Path modified = a.first();
        Files.writeString(modified, "changed");
        assertNull(a.read(modified));
        a.clear();
        assertEquals("other", b.read(other));
        assertNull(a.first());
    }

    @Test void previousHandlerChainedAndRestored() throws Exception {
        Thread.UncaughtExceptionHandler prior = Thread.getDefaultUncaughtExceptionHandler();
        CountDownLatch chained = new CountDownLatch(1);
        Thread.UncaughtExceptionHandler handler = (thread, error) -> chained.countDown();
        Thread.setDefaultUncaughtExceptionHandler(handler);
        try {
            options().preview(true).install();
            Thread t = new Thread(() -> { throw new Error(); });
            t.start();
            assertTrue(chained.await(1, SECONDS));
            t.join();
            Icebase.stop();
            assertSame(handler, Thread.getDefaultUncaughtExceptionHandler());
        } finally { Thread.setDefaultUncaughtExceptionHandler(prior); }
    }

    @Test void previewAndEmergencyReports() throws Exception {
        PrintStream old = System.err;
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(log));
            options().preview(true).install();
            Icebase.report(new OutOfMemoryError("PRIVATE"));
            ServerTest.await(() -> log.toString().contains("OutOfMemoryError"));
            Icebase.report(new StackOverflowError("PRIVATE"));
            Icebase.stop();
        } finally { System.setErr(old); }
        assertTrue(log.toString().contains("\"exception_class\":\"java.lang.StackOverflowError\""));
        assertFalse(log.toString().contains("PRIVATE"));
        try (var files = Files.list(dir)) { assertEquals(0, files.count()); }
    }

    private static StackTraceElement[] stack(String... places) {
        return java.util.Arrays.stream(places).map(p -> new StackTraceElement(p.substring(0, p.indexOf('#')),
            p.substring(p.indexOf('#') + 1), null, 1)).toArray(StackTraceElement[]::new);
    }

    @Test void samplesOfABusyThreadShareTheSlowMethod() {
        UiSamples samples = new UiSamples(SwingWatch::waiting,false);
        String slow = "demo.Table#rebuild", loop = "java.awt.EventQueue#dispatchEvent";
        assertFalse(samples.add(stack("java.util.HashMap#get", "demo.Row#a", slow, loop)));
        assertFalse(samples.add(stack("demo.Row#b", slow, loop)));
        assertFalse(samples.add(stack("java.awt.EventQueue#getNextEvent")));
        assertFalse(samples.add(stack("demo.Row#a", slow, loop)));
        assertFalse(samples.add(stack("demo.Row#b", slow, loop)));
        assertTrue(samples.add(stack("java.lang.String#hashCode", "demo.Row#c", slow, loop)));
        assertEquals("rebuild", samples.common[0].getMethodName());
        assertEquals(2, samples.common.length);
        // Nothing but the event loop in common: keep a complete stack.
        assertEquals(2, UiSamples.shared(stack("demo.A#run", loop), stack("demo.B#run", loop)).length);
    }

    @Test void homeOfSomebodyElse() throws Exception {
        String home = System.getProperty("user.home");
        System.setProperty("user.home", "/");
        try {
            Spool spool = new Spool(new Config(options()));
            assertTrue(Files.exists(spool.save("{}")));
        } finally { System.setProperty("user.home", home); }
    }

    @Test void hostileFailureCannotReenter() throws Exception {
        Throwable broken = new RuntimeException() {
            @Override public Throwable getCause() {
                Icebase.report(new AssertionError());
                throw new Error();
            }
        };
        options().install();
        Icebase.report(broken);
        Icebase.stop();
        Spool spool = new Spool(new Config(options()));
        Path first = spool.first();
        assertNotNull(first);
        assertTrue(spool.read(first).contains(broken.getClass().getName()));
        Files.delete(first);
        assertNull(spool.first());
    }

    @Test void nestedLoopsAndSleep() {
        for (String[] pair : new String[][]{{"java.awt.Dialog","show"}, {"java.awt.WaitDispatchSupport","enter"},
            {"java.awt.EventQueue","getNextEvent"},{"java.awt.SecondaryLoop","enter"}})
            assertTrue(SwingWatch.waiting(stack(pair[0] + "#" + pair[1])));
        assertFalse(SwingWatch.waiting(stack("demo.Ui#run")));
        assertEquals(SwingWatch.Gap.WAKE, SwingWatch.classify(300, 60000, 5000));
        assertEquals(SwingWatch.Gap.PROCESS_STALL, SwingWatch.classify(7000, 7000, 5000));
    }
}
