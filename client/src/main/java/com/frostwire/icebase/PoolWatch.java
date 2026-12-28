package com.frostwire.icebase;

import java.util.concurrent.*;
import java.util.*;

final class PoolWatch extends Resources.Watch {
    private Thread[] workers;
    private int size;
    private long queued;
    private boolean busy;

    PoolWatch(Object pool) { super(pool); }

    private boolean full(Object pool) throws Exception {
        if (pool instanceof ForkJoinPool) {
            ForkJoinPool p = (ForkJoinPool)pool;
            size = p.getParallelism();
            queued = p.getQueuedSubmissionCount() + p.getQueuedTaskCount();
            return !p.isShutdown() && queued > 0 && p.getActiveThreadCount() >= size;
        }
        if (pool instanceof ThreadPoolExecutor) {
            ThreadPoolExecutor p = (ThreadPoolExecutor)pool;
            size = p.getPoolSize();
            queued = p.getQueue().size();
            if (p.isShutdown() || queued == 0 || size < p.getCorePoolSize() || p.getActiveCount() < size)
                return false;
            if (p instanceof ScheduledThreadPoolExecutor) {
                // The delayed queue is ordered by deadline. Bound inspection of a large timer queue.
                Object first = p.getQueue().peek();
                if (!(first instanceof Delayed) || ((Delayed)first).getDelay(TimeUnit.NANOSECONDS) > 0)
                    return false;
                queued = 1;
            }
            return true;
        }
        return container(pool);
    }

    private boolean container(Object pool) throws Exception {
        if (pool.getClass().getName().startsWith("org.eclipse.jetty.")) {
            size = (int)Containers.call(pool,"getMaxThreads");
            queued = (int)Containers.call(pool,"getQueueSize");
            return queued > 0 && (int)Containers.call(pool,"getBusyThreads") >= size;
        }
        size = (int)Containers.call(pool,"getMaximumPoolSize");
        queued = ((Queue<?>)Containers.call(pool,"getQueue")).size();
        return queued > 0 && (int)Containers.call(pool,"getActiveCount") >= size;
    }

    @Override void reset(long now) {
        super.reset(now);
        workers = null;
        busy = false;
    }

    @Override void check(Object pool, long now, ServerEvents events) throws Exception {
        if (!full(pool) || size < 1 || size > 1000000) {
            if (busy) reset(now);
            return;
        }
        if (!busy) {
            busy = true;
            start = now;
        }
        if (reported || now-start < 5000) return;
        StackTraceElement[] common = majority(pool);
        if (samples.add(common)) {
            if (pool instanceof ScheduledThreadPoolExecutor) {
                BlockingQueue<Runnable> queue = ((ScheduledThreadPoolExecutor)pool).getQueue();
                // Iteration copies the delayed heap. Keep a lower bound for very large queues.
                if (queue.size() <= 4096) {
                    queued = 0;
                    for (Runnable task : queue)
                        if (((Delayed)task).getDelay(TimeUnit.NANOSECONDS) <= 0) queued++;
                    if (queued == 0) { reset(now); return; }
                }
            }
            reported = true;
            workers = null;
            events.send("pool_exhausted",common,now-start,
                j -> j.put("pool_size",size).put("queued_tasks",Math.min(Integer.MAX_VALUE,queued)));
        }
    }

    // Enumerate only on sustained saturation. Subsequent samples revisit the candidates.
    private StackTraceElement[] majority(Object pool) {
        Map<List<StackTraceElement>,Integer> counts = new HashMap<>();
        List<Thread> candidates = new ArrayList<>();
        Thread[] threads = workers;
        if (threads == null) {
            ThreadGroup group = Thread.currentThread().getThreadGroup();
            while (group.getParent()!=null) group = group.getParent();
            threads = new Thread[512];
            group.enumerate(threads);
        }
        StackTraceElement[] best = null;
        int max = 0;
        for (Thread t : threads) {
            if (t == null || candidates.size() >= 64) break;
            if (t instanceof ForkJoinWorkerThread) {
                if (((ForkJoinWorkerThread)t).getPool()!=pool) continue;
            } else if (pool instanceof ForkJoinPool) continue;
            StackTraceElement[] stack = t.getStackTrace();
            if (stack.length == 0 || !worker(pool,stack)) continue;
            candidates.add(t);
            List<StackTraceElement> key = Arrays.asList(stack).subList(0,Math.min(32,stack.length));
            int count = counts.merge(key,1,Integer::sum);
            if (count > max) { max = count; best = stack; }
        }
        workers = candidates.toArray(new Thread[0]);
        // A standard executor exposes no worker identities. Avoid guessing across pools.
        if (workers.length > size) {
            // Other executors share runWorker. Accept only one matching full cohort.
            best = null;
            for (Map.Entry<List<StackTraceElement>,Integer> entry : counts.entrySet()) {
                if (entry.getValue() != size) continue;
                if (best != null) return null;
                best = entry.getKey().toArray(new StackTraceElement[0]);
            }
            return best;
        }
        if (workers.length < Math.min(size,64)) return null;
        return best;
    }

    private boolean worker(Object pool, StackTraceElement[] stack) {
        if (pool instanceof ForkJoinPool) return true;
        boolean jetty = pool.getClass().getName().startsWith("org.eclipse.jetty.");
        for (StackTraceElement f : stack) {
            String name = f.getClassName();
            if (jetty && name.startsWith("org.eclipse.jetty.util.thread.QueuedThreadPool")
                && f.getMethodName().equals("runJob")) return true;
            if (!jetty && name.endsWith(".ThreadPoolExecutor")) {
                if ("getTask".equals(f.getMethodName())) return false;
                if ("runWorker".equals(f.getMethodName()))
                    return name.startsWith("java.") == (pool instanceof ThreadPoolExecutor);
            }
        }
        return false;
    }
}
