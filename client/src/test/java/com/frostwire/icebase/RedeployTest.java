package com.frostwire.icebase;

import java.lang.ref.WeakReference;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.apache.catalina.*;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RedeployTest extends LiveServer {
    private final HttpClient client = HttpClient.newHttpClient();

    @Test void twoApplications() throws Exception {
        serve("server");
        System.setProperty("icebase.url",url);
        System.setProperty("icebase.test","true");
        System.setProperty("icebase.app","app");
        System.setProperty("icebase.spool",dir.toString());
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Tomcat server = new Tomcat();
        server.setBaseDir(dir.resolve("tomcat").toString());
        server.setPort(0);
        server.setAddDefaultWebXmlToWebapp(false);
        server.getConnector().setProperty("address","127.0.0.1");
        try {
            deploy(server,"a");
            deploy(server,"b");
            server.start();
            visit(server,"a");
            visit(server,"b");
            assertEquals(1,workers());
            await(() -> reports().contains("IcebaseTestCrash"));
            for (int i = 0; i < 5; i++) {
                var old = undeploy(server,"a");
                deploy(server,"a");
                visit(server,"a");
                visit(server,"b");
                assertEquals(1,workers());
                await(() -> { System.gc(); return old.get()==null; });
            }
            var a = undeploy(server,"a");
            var b = undeploy(server,"b");
            await(() -> { System.gc(); return a.get()==null && b.get()==null; });
        } finally {
            server.stop();
            server.destroy();
            System.clearProperty("icebase.url");
            System.clearProperty("icebase.test");
            System.clearProperty("com.frostwire.icebase.testState");
            System.clearProperty("icebase.app");
            System.clearProperty("icebase.spool");
        }
        assertSame(previous,Thread.getDefaultUncaughtExceptionHandler());
        assertEquals(0,workers());
        assertEquals(1,reports().lines().filter(line -> line.contains("IcebaseTestCrash")).count());
    }

    private static long workers() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("Icebase")).count();
    }

    private void deploy(Tomcat server,String name) throws Exception {
        Path app = dir.resolve(name);
        Path lib = Files.createDirectories(app.resolve("WEB-INF/lib"));
        if (!Files.exists(lib.resolve("client.jar")))
            Files.createLink(lib.resolve("client.jar"),Path.of(System.getProperty("client.jar")));
        Files.writeString(app.resolve("ok.txt"),"ok");
        Files.writeString(app.resolve("WEB-INF/web.xml"),"""
            <web-app xmlns="https://jakarta.ee/xml/ns/jakartaee" version="6.0">
              <servlet><servlet-name>files</servlet-name><servlet-class>org.apache.catalina.servlets.DefaultServlet</servlet-class></servlet>
              <servlet-mapping><servlet-name>files</servlet-name><url-pattern>/</url-pattern></servlet-mapping>
            </web-app>""");
        Context context = server.addWebapp("/"+name,app.toString());
        context.setContainerSciFilter(".*");
        ((org.apache.tomcat.util.scan.StandardJarScanner)context.getJarScanner()).setScanClassPath(false);
    }

    private static WeakReference<ClassLoader> undeploy(Tomcat server,String name) {
        Context old = (Context)server.getHost().findChild("/"+name);
        var ref = new WeakReference<ClassLoader>(old.getLoader().getClassLoader());
        server.getHost().removeChild(old);
        return ref;
    }

    private void visit(Tomcat server,String name) throws Exception {
        var ctx = (Context)server.getHost().findChild("/"+name);
        ClassLoader loader = ctx.getLoader().getClassLoader();
        assertSame(loader,loader.loadClass(Icebase.class.getName()).getClassLoader());
        assertFalse(ctx.getServletContext().getFilterRegistrations().isEmpty());
        URI url = URI.create("http://127.0.0.1:"+server.getConnector().getLocalPort()+"/"+name+"/ok.txt");
        var response = client.send(HttpRequest.newBuilder(url).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals("ok",response.body());
    }
}
