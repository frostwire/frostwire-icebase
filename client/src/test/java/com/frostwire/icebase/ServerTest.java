package com.frostwire.icebase;

import org.junit.jupiter.api.*;
import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class ServerTest extends LiveServer {
    public static class Crash {
        private static final ArrayList<byte[]> retained = new ArrayList<>();

        private static void overflow() { overflow(); }

        public static void main(String[] args) {
            if (!args[0].equals("agent")) Icebase.start();
            if (args[0].equals("heap")) {
                while (true) retained.add(new byte[16384]);
            }
            if (args[0].equals("stack")) overflow();
            Thread.currentThread().setName("PRIVATE");
            throw new IllegalStateException("PRIVATE", new ArithmeticException("PRIVATE"));
        }
    }

    private void child(String mode) throws Exception {
        boolean agent = mode.equals("agent");
        String jar = System.getProperty("client.jar");
        String classes = Paths.get(Crash.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        ProcessBuilder b = new ProcessBuilder(System.getProperty("java.home") + "/bin/java",
            agent ? "-javaagent:" + jar : "-Dicebase.swing=false", "-cp", classes + java.io.File.pathSeparator + jar,
            Crash.class.getName(), mode);
        b.command().add(1, "-Xmx32m");
        b.environment().put("ICEBASE_URL", url);
        b.environment().put("ICEBASE_APP", "ignored");
        b.command().add(1, "-Dicebase.app=app");
        b.environment().put("ICEBASE_SPOOL", dir.toString());
        Path err = dir.resolve("child.log");
        Process p = b.redirectError(err.toFile()).start();
        try { assertTrue(p.waitFor(10, SECONDS)); }
        finally { if (p.isAlive()) p.destroyForcibly(); }
        assertEquals(1, p.exitValue());
        String expected = mode.equals("heap") ? "OutOfMemoryError" :
            mode.equals("stack") ? "StackOverflowError" : "IllegalStateException";
        String printed = Files.readString(err);
        assertTrue(printed.contains(expected), printed);
        assertTrue(printed.contains("Exception in thread \""), printed);
    }

    @Test void agentCrashOfflineThenReplay() throws Exception {
        child("agent");
        assertNotNull(new Spool(new Config(options())).first());
        serve();
        options().install();
        verifyCrash();
    }

    @Test void childCrashAndHeartbeat() throws Exception {
        serve();
        child("direct");
        verifyCrash();
        await(() -> query("release-metrics", "SELECT platform FROM session_hours WHERE crashed=1").contains("app"));
    }

    @Test void exhaustedHeapAndStack() throws Exception {
        serve();
        child("heap");
        child("stack");
        // A dying process waits a moment for its report to be sent. The next start sends what is left.
        options().install();
        await(() -> reports().contains("OutOfMemoryError") && reports().contains("StackOverflowError"));
        assertEquals("2", query("icebase", "SELECT count(*) FROM reports"));
    }

    private void verifyCrash() {
        await(() -> reports().contains("java.lang.IllegalStateException"));
        String data = reports();
        assertTrue(data.contains("\"cause_class\":\"java.lang.ArithmeticException\""), data);
        assertTrue(data.contains("\"method\":\"main\""), data);
        assertFalse(data.contains("PRIVATE"));
        assertEquals("1", query("icebase", "SELECT count(*) FROM reports"));
    }

    @Test void optOutErasesBacklogAndReenableWorks() throws Exception {
        Spool spool = new Spool(new Config(options()));
        Path old = spool.save(new Wire(new Config(options())).crash(new ArithmeticException()));
        options().enabled(false).install();
        await(() -> !Files.exists(old));
        serve();
        Icebase.report(new IllegalArgumentException());
        Icebase.setEnabled(true);
        Icebase.report(new IndexOutOfBoundsException());
        await(() -> reports().contains("IndexOutOfBoundsException"));
        Icebase.setEnabled(false);
        Icebase.report(new NullPointerException());
        Icebase.setEnabled(true);
        Icebase.report(new AssertionError());
        await(() -> reports().contains("AssertionError"));
        assertTrue(reports().contains("\"batch\":true"));
        assertEquals("2", query("icebase", "SELECT count(*) FROM reports"));
    }

    @Test void jvmSignals() throws Exception {
        serve("server");
        Config config = new Config(options().server(true));
        Transport transport = new Transport(config);
        JvmWatch watch = new JvmWatch(new ServerEvents(new Wire(config), json -> {
            try { assertTrue(transport.post(json, false)); }
            catch (Exception e) { throw new AssertionError(e); }
        }));
        assertFalse(JvmWatch.late(1200, 1200, true));
        assertFalse(JvmWatch.late(2000, 8000, false));
        assertFalse(JvmWatch.late(150000, 150000, false));
        assertFalse(JvmWatch.late(100, 100, false));
        watch.arm();
        assertFalse(new CountDownLatch(1).await(2, SECONDS));
        assertTrue(watch.wake());
        assertTrue(reports().contains("gc_time_ms"));
        assertTrue(reports().contains("process_stall"));

        var a = new java.util.concurrent.locks.ReentrantLock();
        var b = new java.util.concurrent.locks.ReentrantLock();
        CountDownLatch both = new CountDownLatch(2);
        Thread x = locker(a,b,both), y = locker(b,a,both);
        try {
            await(() -> a.hasQueuedThread(y) && b.hasQueuedThread(x));
            watch.deadlocks(0);
            watch.deadlocks(59000);
            assertTrue(reports().contains("deadlock"));
            assertTrue(reports().contains("locker"));
            assertFalse(reports().contains("PRIVATE"));
            assertEquals("2", query("icebase", "SELECT count(*) FROM reports"));
        } finally {
            x.interrupt();
            y.interrupt();
            x.join(2000);
            y.join(2000);
        }
    }

    private static Thread locker(java.util.concurrent.locks.Lock first, java.util.concurrent.locks.Lock next,
                                 CountDownLatch both) {
        Thread t = new Thread(() -> {
            first.lock();
            try {
                both.countDown();
                both.await();
                next.lockInterruptibly();
                next.unlock();
            } catch (InterruptedException ignored) {
            } finally { first.unlock(); }
        }, "PRIVATE");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static volatile double sink;
    private static void sines() { for (int i = 1; i < 20000; i++) sink += Math.sin(i); }
    private static void words() { for (int i = 1; i < 20000; i++) sink += Integer.toString(i).hashCode(); }
    private static void slowPaint(CountDownLatch release) {
        while (release.getCount() > 0) { sines(); words(); }
    }

    @Test void realFreeze() throws Exception {
        freeze(release -> {
            try { release.await(12, SECONDS); } catch (InterruptedException ignored) {}
        }, "CountDownLatch");
    }

    @Test void realBusyFreeze() throws Exception { freeze(ServerTest::slowPaint, "slowPaint"); }

    private void freeze(java.util.function.Consumer<CountDownLatch> work, String culprit) throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "Headless JVM, skipping real EDT freeze only");
        serve();
        Frame frame = new Frame();
        EventQueue.invokeAndWait(() -> frame.setVisible(true));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        try {
            Icebase.configure().url(url).spool(dir.toString()).stuckSeconds(1).install();
            EventQueue.invokeLater(() -> {
                entered.countDown();
                work.accept(release);
            });
            assertTrue(entered.await(2, SECONDS));
            await(() -> reports().contains("\"strictmode\""));
            String data = reports();
            for (String field : new String[]{"gc_time_ms","gc_count","gc_window_ms","process_cpu_ms",culprit})
                assertTrue(data.contains(field), data);
            assertFalse(data.contains("process-stall:"));
        } finally {
            release.countDown();
            Icebase.stop();
            EventQueue.invokeAndWait(frame::dispose);
        }
    }
}
