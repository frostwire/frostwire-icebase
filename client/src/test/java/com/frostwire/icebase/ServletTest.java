package com.frostwire.icebase;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ServletTest extends LiveServer {
    @Test void container() throws Exception {
        serve("server");
        options().server(true).stuckSeconds(1).excludePaths("/poll/*").install();
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(dir.resolve("tomcat").toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address","127.0.0.1");
        var context = tomcat.addContext("",dir.toString());
        var initializer = ServiceLoader.load(ServletContainerInitializer.class).stream()
            .filter(p -> p.type() == JakartaFilter.class).findFirst().orElseThrow().get();
        context.addServletContainerInitializer(initializer,Set.of());
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        Tomcat.addServlet(context,"work",new HttpServlet() {
            @Override protected void doGet(HttpServletRequest req,HttpServletResponse res) throws ServletException {
                Thread.currentThread().setName("PRIVATE_THREAD");
                if (req.getRequestURI().startsWith("/fail")) {
                    Exception cause = new IllegalArgumentException("PRIVATE_MESSAGE");
                    Icebase.report(cause);
                    throw new ServletException("PRIVATE_WRAPPER",cause);
                }
                entered.countDown();
                try { release.await(20,TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        context.addServletMappingDecoded("/*","work");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            tomcat.start();
            String base = "http://127.0.0.1:" + tomcat.getConnector().getLocalPort();
            assertEquals(500,get(base+"/fail"));
            Future<Integer> poll = pool.submit(() -> get(base+"/poll/PRIVATE_PATH"));
            Future<Integer> slow = pool.submit(() -> get(base+"/PRIVATE_PATH"));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            await(() -> reports().contains("stuck_request"));
            release.countDown();
            assertEquals(200,poll.get(5,TimeUnit.SECONDS));
            assertEquals(200,slow.get(5,TimeUnit.SECONDS));
            String data = reports();
            assertTrue(data.contains("doGet"),data);
            assertTrue(data.contains("IllegalArgumentException"),data);
            assertFalse(data.contains("PRIVATE"),data);
            assertFalse(data.contains("ServletException"),data);
            assertEquals("2",query("icebase","SELECT count(*) FROM reports"));
            for (String name : List.of("icebase","release-metrics"))
                assertFalse(Files.readString(dir.resolve(name+".sqlite3"), java.nio.charset.StandardCharsets.ISO_8859_1)
                    .contains("PRIVATE"));
        } finally {
            release.countDown();
            pool.shutdownNow();
            tomcat.stop();
            tomcat.destroy();
        }
    }

    private int get(String path) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)new URL(path+"?PRIVATE_QUERY").openConnection(Proxy.NO_PROXY);
        conn.setRequestProperty("X-Example","PRIVATE_HEADER");
        conn.setRequestProperty("Authorization","Basic "+Base64.getEncoder().encodeToString("PRIVATE_USER:".getBytes()));
        conn.setReadTimeout(15000);
        try { return conn.getResponseCode(); } finally { conn.disconnect(); }
    }

    @Test void exclusionsAndMotion() {
        Config config = new Config(options().server(true).excludePaths("/poll/*"));
        Requests requests = new Requests(config);
        List<String> reports = new ArrayList<>();
        ServerEvents events = new ServerEvents(new Wire(config),reports::add);
        for (String marker : List.of("async","accept","content","upgrade","path")) {
            new ServletCall(requests, () -> marker.equals("path") ? "/poll/items" : "/work",
                () -> marker.equals("upgrade") ? "websocket" : null,
                () -> marker.equals("accept") ? "text/event-stream" : null,
                () -> marker.equals("async"), () -> marker.equals("content") ? "text/event-stream" : null, () -> 200);
        }
        long now = Reporter.now()+40000;
        for (int i=0;i<4;i++) requests.sample(now+i*300,events);
        assertTrue(reports.isEmpty());
        StableStack samples = new StableStack();
        for (int i=0;i<8;i++) assertFalse(samples.add(new StackTraceElement[]{
            new StackTraceElement("demo.Work","run",null,i),new StackTraceElement("demo.Handler","get",null,10)}));
        int tracked = 0;
        for (int i=0;i<100000;i++) if (requests.begin(() -> false)!=null) tracked++;
        assertTrue(tracked > 8000 && tracked <= 8192);
    }

    @Test void javaxCost() throws Exception {
        serve("server");
        options().server(true).install();
        await(() -> query("release-metrics","SELECT count(*) FROM request_hours").equals("1"));
        var filter = new JavaxFilter();
        var req = mock(javax.servlet.http.HttpServletRequest.class);
        var res = mock(javax.servlet.http.HttpServletResponse.class);
        javax.servlet.FilterChain chain = (a,b) -> {};
        for (int pass=0; pass<5; pass++) {
            long start = System.nanoTime();
            for (int i=0;i<200000;i++) {
                filter.doFilter(req,res,chain);
                req.removeAttribute(ServletCall.KEY);
            }
            System.out.println("Filter ns/request "+(System.nanoTime()-start)/200000);
        }
        Config config = new Config(options().server(true));
        String heartbeat = new Wire(config).beat(0,0,Icebase.requests());
        assertTrue(new Transport(config).post(heartbeat,true));
        assertEquals("1000000",query("release-metrics","SELECT requests FROM request_hours"));
    }

    private static <T> T mock(Class<T> api) {
        Object[] attribute = new Object[1];
        return api.cast(java.lang.reflect.Proxy.newProxyInstance(api.getClassLoader(),new Class<?>[]{api},
            (proxy,method,args) -> switch(method.getName()) {
                case "getHeader" -> null;
                case "getAttribute" -> attribute[0];
                case "setAttribute" -> attribute[0] = args[1];
                case "removeAttribute" -> attribute[0] = null;
                case "isAsyncStarted" -> false;
                case "getStatus" -> 200;
                default -> throw new AssertionError(method);
            }));
    }
}
