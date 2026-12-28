package com.frostwire.icebase;

import java.lang.reflect.Array;
import java.util.concurrent.*;

// Only public API calls. A different container version simply skips discovery.
final class Containers {
    static Object call(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static void connectors(Object service) throws Exception {
        Object connectors = call(service,"findConnectors");
        for (int i=0;i<Math.min(16,Array.getLength(connectors));i++)
            discover(call(call(Array.get(connectors,i),"getProtocolHandler"),"getExecutor"));
    }

    static void discover(Object value) {
        if (value == null) return;
        try {
            String type = value.getClass().getName();
            if (value instanceof ThreadPoolExecutor || value instanceof ForkJoinPool
                || type.startsWith("org.eclipse.jetty.") && type.endsWith("ThreadPool")
                || type.equals("org.apache.tomcat.util.threads.ThreadPoolExecutor")) {
                Icebase.watchPool(value);
            } else if (type.startsWith("io.netty.") && value instanceof Iterable
                && Class.forName("io.netty.channel.EventLoopGroup",false,value.getClass().getClassLoader()).isInstance(value)) {
                int n = 0;
                for (Object loop : (Iterable<?>)value) {
                    if (++n > 64) break;
                    if (loop instanceof Executor) Icebase.watchEventLoop((Executor)loop);
                }
            } else if (type.equals("org.apache.catalina.startup.Tomcat")) {
                connectors(call(value,"getService"));
            } else if (type.equals("org.eclipse.jetty.server.Server")) {
                discover(call(value,"getThreadPool"));
            } else if (type.contains("TomcatWebServer")) {
                connectors(call(call(value,"getTomcat"),"getService"));
            } else if (type.contains("JettyWebServer")) {
                discover(call(call(value,"getServer"),"getThreadPool"));
            } else if (type.endsWith("ThreadPoolTaskExecutor")) {
                discover(call(value,"getThreadPoolExecutor"));
            }
        } catch (Throwable ignored) {}
    }
}
