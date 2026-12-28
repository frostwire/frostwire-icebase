package demo;

import com.frostwire.icebase.JakartaFilter;
import jakarta.servlet.ServletContainerInitializer;
import java.util.Set;
import org.apache.catalina.startup.Tomcat;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;

public class War extends SpringBootServletInitializer {
    @Override protected SpringApplicationBuilder configure(SpringApplicationBuilder app) {
        return app.sources(Site.class,ServletStream.class);
    }

    public static int start(boolean first) throws Exception {
        Tomcat server = new Tomcat();
        server.setBaseDir(System.getProperty("java.io.tmpdir"));
        server.setPort(0);
        server.getConnector().setProperty("address","127.0.0.1");
        var context = server.addContext("",System.getProperty("java.io.tmpdir"));
        var container = new JakartaFilter();
        ServletContainerInitializer boot = (types,ctx) -> new War().onStartup(ctx);
        context.addServletContainerInitializer(first ? container : boot,Set.of());
        context.addServletContainerInitializer(first ? boot : container,Set.of());
        server.start();
        if (!context.getState().isAvailable()) throw new AssertionError(context.getState());
        var names = context.getServletContext().getFilterRegistrations().keySet();
        if (!names.containsAll(Set.of("icebase","icebaseContainer"))) throw new AssertionError(names);
        return server.getConnector().getLocalPort();
    }
}
