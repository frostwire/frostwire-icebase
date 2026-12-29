package com.frostwire.icebase;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class TransportTest {
    @TempDir Path dir;
    private ServerSocket server;
    private Icebase options;

    @BeforeEach void listen() throws Exception {
        server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(3000);
        options = Icebase.configure().url("http://127.0.0.1:" + server.getLocalPort())
            .spool(dir.toString()).swing(false);
    }

    @AfterEach void stop() throws Exception {
        Icebase.stop();
        server.close();
    }

    private String request(Socket s) throws Exception {
        s.setSoTimeout(2000);
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), US_ASCII));
        int size = 0;
        for (String h; !(h = in.readLine()).isEmpty(); )
            if (h.startsWith("Content-Length: ")) size = Integer.parseInt(h.substring(16));
        assertTrue(size > 0 && size <= 65536);
        char[] chars = new char[size];
        for (int i = 0; i < size; i++) chars[i] = (char)in.read();
        return new String(chars);
    }

    @Test void slowAndroidHeartbeatAndQueuedReport() throws Exception {
        options.mobile = new Mobile() {
            public String osVersion() { return "36"; }
            public boolean active() { return true; }
            public boolean foreground() { return false; }
            public boolean probing() { return false; }
            public boolean rotate() { return false; }
            public long tick(Reporter reporter, Config config) { return 1000; }
            public void clear() {}
            public void consent(boolean on) {}
            public void close() {}
        };
        Transport transport = new Transport(new Config(options));
        slowReply(transport,true,200);
        slowReply(transport,false,202);
    }

    private void slowReply(Transport transport, boolean beat, int status) throws Exception {
        CompletableFuture<Boolean> result = CompletableFuture.supplyAsync(() -> {
            try { return transport.post("{}", beat); }
            catch (IOException e) { throw new CompletionException(e); }
        });
        try (Socket s = server.accept()) {
            assertEquals("{}", request(s));
            Thread.sleep(1700);
            assertFalse(result.isDone());
            s.getOutputStream().write(("HTTP/1.0 "+status+" OK\r\nContent-Length: 17\r\n\r\n{\"accepted\":true}").getBytes(US_ASCII));
            assertTrue(result.get(2, SECONDS));
        }
    }

    @Test void hangingServerDoesNotBlockCallers() throws Exception {
        options.install();
        try (Socket s = server.accept()) {
            assertTrue(request(s).contains("session_id"));
            Throwable error = new IllegalStateException();
            long start = System.nanoTime();
            for (int i = 0; i < 10000; i++) Icebase.report(error);
            long cost = System.nanoTime() - start;
            assertTrue(cost < MILLISECONDS.toNanos(200), "10,000 calls took " + cost + " ns");
            s.setSoTimeout(2000);
            assertEquals(-1, s.getInputStream().read());
        }
        try (Socket s = server.accept()) {
            assertTrue(request(s).contains("IllegalStateException"));
            assertNotNull(new Spool(new Config(options)).first());
        }
    }

    @Test void refusedConnectionAndGarbage() throws Exception {
        Transport transport = new Transport(new Config(options));
        for (String response : new String[]{"bad", "HTTP/1.1 202 OK\r\n\r\nnonsense",
            "HTTP/1.1 202 OK\r\n" + "x".repeat(8200) + "\r\n\r\n{\"accepted\":true}",
            "HTTP/1.1 307 Redirect\r\nLocation: http://localhost:" + server.getLocalPort() + "/\r\n\r\n",
            "HTTP/1.1 503 Busy\r\n\r\n"}) {
            CompletableFuture<Boolean> result = CompletableFuture.supplyAsync(() -> {
                try { return transport.post("{}", false); }
                catch (IOException e) { throw new CompletionException(e); }
            });
            try (Socket s = server.accept()) {
                assertEquals("{}", request(s));
                s.getOutputStream().write(response.getBytes(US_ASCII));
            }
            assertFalse(result.get(2, SECONDS));
        }
        server.close();
        assertThrows(ConnectException.class, () -> transport.post("{}", false));
    }

    @Test void readOnlySpoolFallsBackToMemory() throws Exception {
        Path parent = Files.createDirectory(dir.resolve("readonly"));
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("r-x------"));
        try {
            options.spool(parent.toString()).install();
            Icebase.report(new AssertionError());
            try (Socket s = server.accept()) { assertTrue(request(s).contains("session_id")); }
            try (Socket s = server.accept()) { assertTrue(request(s).contains("AssertionError")); }
        } finally {
            Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        }
    }
}
