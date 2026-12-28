package com.frostwire.icebase;

import io.netty.channel.DefaultEventLoop;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.*;

class ResourcesTest extends LiveServer {
    @Test void blockedWorkersAndLoop() throws Exception {
        serve("server");
        options().server(true).install();
        ThreadPoolExecutor pool = (ThreadPoolExecutor)Executors.newFixedThreadPool(2);
        ForkJoinPool fork = new ForkJoinPool(1);
        CountDownLatch probed = new CountDownLatch(1);
        DefaultEventLoop loop = new DefaultEventLoop((ThreadFactory) task -> {
            probed.countDown();
            return new Thread(task,"PRIVATE");
        });
        CountDownLatch entered = new CountDownLatch(4), release = new CountDownLatch(1);
        Runnable work = () -> {
            entered.countDown();
            try { release.await(20,SECONDS); } catch (InterruptedException ignored) {}
        };
        try {
            pool.prestartAllCoreThreads();
            Icebase.watchPool(pool);
            Icebase.watchPool(fork);
            Icebase.watchEventLoop(loop);
            // A probe must first learn the loop's owner.
            assertTrue(probed.await(5,SECONDS));
            loop.submit(() -> {}).sync();
            for (Executor executor : new Executor[]{pool,pool,fork,loop}) executor.execute(work);
            assertTrue(entered.await(5,SECONDS));
            pool.execute(() -> {});
            fork.execute(() -> {});
            await(() -> reports().contains("blocked_event_loop"));
            await(() -> query("icebase","SELECT count(*) FROM reports WHERE report_type='pool_exhausted'").equals("2"));
            String data = reports();
            assertTrue(data.contains("blockedWorkersAndLoop"),data);
            assertFalse(data.contains("PRIVATE"));
        } finally {
            release.countDown();
            pool.shutdownNow();
            fork.shutdownNow();
            loop.shutdownGracefully(0,1,SECONDS).sync();
        }
    }

    @Test void idleFullPool() {
        ThreadPoolExecutor pool = (ThreadPoolExecutor)Executors.newFixedThreadPool(2);
        try {
            pool.prestartAllCoreThreads();
            Resources resources = new Resources();
            resources.add(pool,false);
            ServerEvents events = new ServerEvents(new Wire(new Config(options())),json -> fail(json));
            for (int i=0;i<20;i++) resources.tick(500*i,false,events);
        } finally { pool.shutdownNow(); }
    }
}
