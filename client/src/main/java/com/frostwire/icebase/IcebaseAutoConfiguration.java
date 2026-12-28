package com.frostwire.icebase;

import java.lang.reflect.Proxy;
import org.springframework.beans.factory.support.*;
import org.springframework.context.*;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;

/** Optional Spring entry point. Only Boot loads this class. */
public final class IcebaseAutoConfiguration implements ImportBeanDefinitionRegistrar, EnvironmentAware, ResourceLoaderAware {
    private boolean web;
    private Environment environment;

    /** Invoked by Spring. */
    public IcebaseAutoConfiguration() {}

    @Override public void setResourceLoader(org.springframework.core.io.ResourceLoader loader) {
        for (Class<?> type=loader.getClass(); type!=null; type=type.getSuperclass()) {
            String name = type.getName();
            if (name.endsWith("WebApplicationContext") || name.endsWith("WebServerApplicationContext")) web = true;
        }
    }

    @Override public void setEnvironment(Environment env) { environment = env; }

    @Override public void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        try {
            Icebase options = Icebase.configure();
            options.springName = environment.getProperty("spring.application.name");
            options.web = web;
            options.install();
            if (!Icebase.serverInstalled()) return;
        } catch (Throwable ignored) { return; }
        try {
            Class<?> api = load("org.springframework.web.context.ServletContextAware");
            for (java.lang.reflect.Method m : api.getMethods()) {
                if (!m.getName().equals("setServletContext") || m.getParameterCount()!=1) continue;
                String ns = m.getParameterTypes()[0].getName().startsWith("jakarta.") ? "Jakarta" : "Javax";
                String filter = "com.frostwire.icebase."+ns+"Filter";
                register(registry,"icebase",new RootBeanDefinition(load(filter)));
                register(registry,"icebaseCompletion",new RootBeanDefinition(load(filter+"$Completion")));
            }
        } catch (Throwable ignored) {}
        resolver(registry);
        try {
            load("org.springframework.web.reactive.DispatcherHandler");
            register(registry,"icebaseWebExceptionHandler",new RootBeanDefinition(FluxFilter.class));
        } catch (Throwable ignored) {}
        try { register(registry,"icebaseDiscovery",new RootBeanDefinition(Discovery.class)); }
        catch (Throwable ignored) {}
    }

    private static Class<?> load(String name) throws ClassNotFoundException {
        return Class.forName(name,false,IcebaseAutoConfiguration.class.getClassLoader());
    }

    private static void register(BeanDefinitionRegistry registry, String name, RootBeanDefinition bean) {
        if (!registry.containsBeanDefinition(name)) registry.registerBeanDefinition(name,bean);
    }

    // Observe first, leave the original failure for the framework's normal error handling.
    private static void resolver(BeanDefinitionRegistry registry) {
        try {
            Class<?> api = load("org.springframework.web.servlet.HandlerExceptionResolver");
            java.lang.reflect.Method attribute = api.getMethods()[0].getParameterTypes()[0]
                .getMethod("getAttribute",String.class);
            Object instance = Proxy.newProxyInstance(api.getClassLoader(),new Class<?>[]{api,Ordered.class},
                (proxy,m,args) -> {
                    switch (m.getName()) {
                        case "getOrder": return Ordered.HIGHEST_PRECEDENCE;
                        case "toString": return "Icebase observer";
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == args[0];
                        default:
                            if ("resolveException".equals(m.getName())) try {
                                Object call = attribute.invoke(args[0],ServletCall.KEY);
                                if (call instanceof ServletCall) ((ServletCall)call).remember((Throwable)args[3]);
                            } catch (Throwable ignored) {}
                            return null;
                    }
                });
            RootBeanDefinition bean = new RootBeanDefinition(instance.getClass());
            bean.setInstanceSupplier(() -> instance);
            register(registry,"icebase"+api.getSimpleName(),bean);
        } catch (Throwable ignored) {}
    }

    static final class Discovery implements ApplicationListener<ContextRefreshedEvent> {
        @Override public void onApplicationEvent(ContextRefreshedEvent event) {
            try {
                ApplicationContext context = event.getApplicationContext();
                try { Containers.discover(Containers.call(context,"getWebServer")); }
                catch (Throwable ignored) {}
                if (!(context instanceof ConfigurableApplicationContext)) return;
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory =
                    ((ConfigurableApplicationContext)context).getBeanFactory();
                // Inspect existing singletons only. Never initialize a lazy application bean.
                for (String name : factory.getSingletonNames()) Containers.discover(factory.getSingleton(name));
            } catch (Throwable ignored) {}
        }
    }
}
