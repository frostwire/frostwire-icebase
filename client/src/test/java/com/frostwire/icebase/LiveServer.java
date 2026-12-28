package com.frostwire.icebase;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class LiveServer {
    @TempDir Path dir;
    Process server;
    int port;
    String url;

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

    void serve() throws Exception { serve("desktop"); }

    void serve(String kind) throws Exception {
        Path file = Files.writeString(dir.resolve("test.toml"),
            "[[app]]\nid = \"app\"\nkind = \"" + kind + "\"\n" +
            "field.r8_map_id = \"text:74 Map\"\n" +
            "field.ready = \"bool+duration Ready\"\n" +
            "field.duration = \"int:5 Duration\"\n" +
            "field.note = \"text:800 Note\"\n" +
            "field.batch = \"bool Batch\"\n");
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

    String query(String db, String sql) {
        Path file = dir.resolve(db + ".sqlite3");
        if (!Files.exists(file)) return "";
        try {
            Process p = new ProcessBuilder("sqlite3", "-readonly", file.toString(), sql).start();
            String result = new String(p.getInputStream().readAllBytes()).trim();
            return p.waitFor() == 0 ? result : "";
        } catch (Exception e) { throw new AssertionError(e); }
    }

    String reports() { return query("icebase", "SELECT payload_json FROM reports"); }

    Icebase options() {
        return Icebase.configure().url(url).spool(dir.toString()).swing(false).field("batch", true);
    }

}
