package com.frostwire.icebase;

import org.springframework.core.Ordered;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

// Spring changed the return descriptor of getStatusCode in 6.0.
final class FluxFilter implements WebFilter, WebExceptionHandler, Ordered {
    @Override public int getOrder() { return HIGHEST_PRECEDENCE; }

    private static int status(ServerWebExchange exchange) {
        try {
            Object code = org.springframework.http.server.reactive.ServerHttpResponse.class
                .getMethod("getStatusCode").invoke(exchange.getResponse());
            return code == null ? 200 : (int)Containers.call(code,"value");
        } catch (Throwable ignored) { return 200; }
    }

    @Override public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {
        if (exchange != null) {
            Object call = exchange.getAttribute(ServletCall.KEY);
            if (call instanceof ServletCall) ((ServletCall)call).remember(failure);
        }
        return Mono.error(failure);
    }

    @Override public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        Requests active = Icebase.requests();
        if (active == null) return chain.filter(exchange);
        return Mono.defer(() -> {
            org.springframework.http.HttpHeaders headers = exchange.getRequest().getHeaders();
            ServletCall call = new ServletCall(active, () -> exchange.getRequest().getURI().getRawPath(),
                () -> headers.getFirst("Upgrade"), () -> headers.getFirst("Accept"), () -> false,
                () -> exchange.getResponse().getHeaders().getFirst("Content-Type"), () -> status(exchange));
            exchange.getAttributes().put(ServletCall.KEY,call);
            exchange.getResponse().beforeCommit(() -> {
                call.finish(null);
                return Mono.empty();
            });
            // A pooled thread belongs to the request only during synchronous execution.
            Mono<Void> result = Mono.defer(() -> chain.filter(exchange)).doOnError(call::remember)
                .doOnCancel(() -> call.finish(null));
            return new Mono<Void>() {
                @Override public void subscribe(reactor.core.CoreSubscriber<? super Void> subscriber) {
                    try { result.subscribe(subscriber); }
                    finally { call.detach(); }
                }
            };
        });
    }
}
