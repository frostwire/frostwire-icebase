package com.frostwire.icebase;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.server.WebExceptionHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

@EnableAutoConfiguration
public class BootSmoke {
    public static void main(String[] args) throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(BootSmoke.class)) {
            Object filter = context.getBean("icebase");
            if (!args[0].equals(filter.getClass().getSimpleName())) throw new AssertionError(filter);
            Object mvc = context.getBean("icebaseHandlerExceptionResolver");
            RuntimeException original = new RuntimeException("PRIVATE");
            for (java.lang.reflect.Method m : HandlerExceptionResolver.class.getMethods())
                if (m.getName().equals("resolveException") && m.invoke(mvc,null,null,null,original)!=null)
                    throw new AssertionError();
            WebExceptionHandler flux = context.getBean("icebaseWebExceptionHandler",WebExceptionHandler.class);
            try {
                flux.handle(null,original).block();
                throw new AssertionError();
            } catch (RuntimeException failure) {
                if (failure != original) throw failure;
            }
        } finally { Icebase.stop(); }
    }
}
