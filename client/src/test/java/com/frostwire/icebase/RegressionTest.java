package com.frostwire.icebase;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.*;

class RegressionTest {
    final Config config = new Config(Icebase.configure().server(true).packages("demo.").stuckSeconds(1));
    final Requests requests = new Requests(config);
    final List<String> reports = new ArrayList<>();
    final ServerEvents events = new ServerEvents(new Wire(config),reports::add);

    @Test void desktopWithLibraries() throws Exception {
        Class.forName("io.netty.channel.EventLoop");
        Class.forName("javax.servlet.http.HttpServlet");
        assertFalse(new Config(Icebase.configure()).server);
    }

    @Test void disconnect() {
        for (IOException cause : List.of(new IOException("Broken pipe"), new IOException("Connection reset by peer"),
                new org.apache.catalina.connector.ClientAbortException("PRIVATE"))) {
            new ServletCall(requests, () -> "/", () -> null, () -> null, () -> false, () -> null, () -> 500)
                .finish(new RuntimeException(cause));
        }
        Json beat = new Json();
        requests.beat(beat);
        assertEquals("{\"requests\":3,\"failed_requests\":0,\"stuck_requests\":0}",beat.toString());
    }

    @Test void statusWins() {
        for (int status : List.of(200,400,403,404,499,500,503)) {
            ServletCall call = new ServletCall(requests, () -> "/", () -> null, () -> null,
                () -> false, () -> null, () -> status);
            call.finish(new IllegalStateException());
            call.finish(null);
        }
        Json beat = new Json();
        requests.beat(beat);
        assertEquals("{\"requests\":7,\"failed_requests\":2,\"stuck_requests\":0}",beat.toString());
    }

    @Test void upgrade() {
        for (String header : List.of("h2c","WebSocket","h2c, websocket"))
            new ServletCall(requests, () -> "/", () -> header, () -> null, () -> false, () -> null, () -> 200);
        long start = Reporter.now();
        for (int i=0;i<8;i++) requests.sample(start+1001+i*250,events);
        Json beat = new Json();
        requests.beat(beat);
        assertTrue(beat.toString().contains("\"stuck_requests\":1"),beat.toString());
    }

    @Test void movingStack() throws Exception {
        Thread thread = new Thread() {
            int sample;
            public void run() { requests.begin(() -> false); }
            public StackTraceElement[] getStackTrace() {
                return new StackTraceElement[]{
                    new StackTraceElement("demo.Changing","work"+sample++,null,1),
                    new StackTraceElement("demo.Handler","loop",null,sample),
                    new StackTraceElement("java.lang.Thread","run",null,1)};
            }
        };
        thread.start();
        thread.join();
        long now = Reporter.now();
        for (int i=0;i<12;i++) requests.sample(now+1000+i*250,events);
        assertTrue(reports.isEmpty());
        for (int i=0;i<12;i++) requests.sample(now+4000+i*250,events);
        assertEquals(1,reports.size());
        assertTrue(reports.get(0).contains("demo.Handler"));
        assertFalse(reports.get(0).contains("Changing"));
    }

    @Test void cadence() {
        Resources resources = new Resources();
        int[] probes = {0};
        Executor loop = task -> { probes[0]++; task.run(); };
        resources.add(loop,true);
        for (int i=0;i<12;i++) resources.tick(i*250,false,events);
        assertEquals(3,probes[0]);
    }

    @Test void elastic() throws Exception {
        saturated(new ThreadPoolExecutor(2,Integer.MAX_VALUE,60,SECONDS,new LinkedBlockingQueue<>()));
    }

    @Test void scheduled() throws Exception { saturated(new ScheduledThreadPoolExecutor(2)); }

    @Test void shortBurst() throws Exception { saturated((ThreadPoolExecutor)Executors.newFixedThreadPool(2)); }

    private void saturated(ThreadPoolExecutor pool) throws Exception {
        CountDownLatch ready = new CountDownLatch(2), release = new CountDownLatch(1);
        try {
            for (int i=0;i<2;i++) pool.execute(() -> {
                ready.countDown();
                try { release.await(); } catch (InterruptedException ignored) {}
            });
            assertTrue(ready.await(3,SECONDS));
            Resources resources = new Resources();
            resources.add(pool,false);
            if (pool instanceof ScheduledThreadPoolExecutor timer) timer.schedule(() -> {},1,DAYS);
            for (int i=0;i<30;i++) resources.tick(i*250,false,events);
            assertTrue(reports.isEmpty());
            pool.execute(() -> {});
            pool.execute(() -> {});
            for (int i=30;i<50;i++) resources.tick(i*250,false,events);
            assertTrue(reports.isEmpty());
            for (int i=50;i<60;i++) resources.tick(i*250,false,events);
            assertEquals(1,reports.size());
            assertTrue(reports.get(0).contains("\"queued_tasks\":2"),reports.get(0));
        } finally { release.countDown(); pool.shutdownNow(); pool.awaitTermination(2,SECONDS); }
    }
}
