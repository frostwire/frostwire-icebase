package com.frostwire.icebase;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.awt.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class ServerTest {
    @TempDir Path dir;
    private Process server;
    private int port;
    private String url;

    @BeforeEach void address() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        url = "http://127.0.0.1:" + port;
    }

    @AfterEach void close() throws Exception {
        Icebase.stop();
        if (server != null) server.destroyForcibly().waitFor();
    }

    private void serve() throws Exception {
        Path file = Files.writeString(dir.resolve("test.toml"),
            "[[app]]\nid = \"app\"\nkind = \"desktop\"\nfield.batch = \"bool Batch\"\n");
        ProcessBuilder b = new ProcessBuilder("../icebase", "serve", "--config", file.toString()).inheritIO();
        b.environment().put("ICEBASE_PORT", Integer.toString(port));
        b.environment().put("ICEBASE_DATA_DIR", dir.toString());
        byte[] key = new byte[32];
        new Random().nextBytes(key);
        b.environment().put("ICEBASE_PRESENCE_HASH_KEY_B64", Base64.getEncoder().encodeToString(key));
        server = b.start();
        await(() -> {
            assertTrue(server.isAlive());
            try (Socket s = new Socket("127.0.0.1", port)) { return true; }
            catch (Exception unavailable) { return false; }
        });
    }

    static void await(BooleanSupplier done) {
        long start = System.nanoTime();
        while (!done.getAsBoolean()) {
            if (System.nanoTime() - start > SECONDS.toNanos(8)) fail("condition timed out");
            java.util.concurrent.locks.LockSupport.parkNanos(MILLISECONDS.toNanos(25));
        }
    }

    private String query(String db, String sql) {
        Path file = dir.resolve(db + ".sqlite3");
        if (!Files.exists(file)) return "";
        try {
            Process p = new ProcessBuilder("sqlite3", "-readonly", file.toString(), sql).start();
            String result = new String(p.getInputStream().readAllBytes()).trim();
            return p.waitFor() == 0 ? result : "";
        } catch (Exception e) { throw new AssertionError(e); }
    }

    private String reports() { return query("icebase", "SELECT payload_json FROM reports"); }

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

    private Icebase options() {
        return Icebase.configure().url(url).spool(dir.toString()).swing(false).field("batch", true);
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
            options().swing(true).stuckSeconds(1).install();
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
