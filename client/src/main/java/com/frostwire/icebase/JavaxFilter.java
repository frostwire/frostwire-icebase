package com.frostwire.icebase;

import java.io.IOException;
import java.util.EnumSet;
import java.util.Set;
import javax.servlet.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/** Servlet filter and optional container initializer for javax.servlet. */
public final class JavaxFilter implements Filter, ServletContainerInitializer {
    private boolean attached;

    /** Creates a filter for manual registration or container discovery. */
    public JavaxFilter() {}

    @Override public void onStartup(Set<Class<?>> types, ServletContext context) {
        try {
            FilterRegistration.Dynamic filter = context.addFilter("icebaseContainer", this);
            if (filter == null) return;
            filter.setAsyncSupported(true);
            filter.addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST,DispatcherType.ERROR,
                DispatcherType.ASYNC), false, "/*");
            context.addListener(new Completion());
        } catch (Throwable ignored) {}
    }

    @Override public void init(FilterConfig config) {
        try {
            Icebase options = Icebase.configure();
            options.web = true;
            Icebase.attach(options);
            attached = true;
        } catch (Throwable ignored) {}
    }

    @Override public void destroy() {
        if (attached) Icebase.detach();
        attached = false;
    }

    /** Wait for container error pages before deciding whether a failure escaped. */
    public static final class Completion implements ServletRequestListener {
        /** Creates the request listener for manual or automatic registration. */
        public Completion() {}


        @Override public void requestInitialized(ServletRequestEvent event) {
            try {
                ServletRequest request = event.getServletRequest();
                if (Icebase.requests()!=null && request.getAttribute(ServletCall.KEY)==null)
                    request.setAttribute(ServletCall.KEY,Boolean.TRUE);
            } catch (Throwable ignored) {}
        }

        @Override public void requestDestroyed(ServletRequestEvent event) {
            try {
                Object value = event.getServletRequest().getAttribute(ServletCall.KEY);
                if (value instanceof ServletCall && !event.getServletRequest().isAsyncStarted())
                    ((ServletCall)value).destroyed();
            } catch (Throwable ignored) {}
        }
    }

    private static final class Async implements AsyncListener {
        private final ServletCall call;
        Async(ServletCall call) { this.call = call; }
        @Override public void onError(AsyncEvent event) { call.remember(event.getThrowable()); }
        @Override public void onComplete(AsyncEvent event) { call.finish(null); }
        @Override public void onTimeout(AsyncEvent event) {}
        @Override public void onStartAsync(AsyncEvent event) { event.getAsyncContext().addListener(this); }
    }

    @Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        ServletCall call = null;
        boolean listener = false;
        try {
            Requests active = Icebase.requests();
            if (active != null && request instanceof HttpServletRequest && response instanceof HttpServletResponse) {
                Object prior = request.getAttribute(ServletCall.KEY);
                if (prior == null || prior == Boolean.TRUE) {
                    listener = prior != null;
                    HttpServletRequest req = (HttpServletRequest)request;
                    HttpServletResponse res = (HttpServletResponse)response;
                    call = new ServletCall(active, req::getRequestURI, () -> req.getHeader("Upgrade"),
                        () -> req.getHeader("Accept"), req::isAsyncStarted, res::getContentType, res::getStatus);
                    request.setAttribute(ServletCall.KEY,call);
                }
            }
        } catch (Throwable ignored) {}
        Throwable escaped = null;
        try {
            chain.doFilter(request,response);
        } catch (Throwable failure) {
            escaped = failure;
            throw failure;
        } finally {
            if (call != null) complete(request,call,listener,escaped);
        }
    }

    private static void complete(ServletRequest request, ServletCall call, boolean listener, Throwable escaped) {
        try {
            call.remember(escaped);
            if (request.isAsyncStarted()) {
                call.detach();
                request.getAsyncContext().addListener(new Async(call));
                call.async = true;
                return;
            }
            if (listener) {
                call.escaped = escaped != null;
                call.detach();
                return;
            }
        } catch (Throwable ignored) {}
        call.finish(escaped);
    }
}
