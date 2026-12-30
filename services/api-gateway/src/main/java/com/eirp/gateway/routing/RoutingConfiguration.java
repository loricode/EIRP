package com.eirp.gateway.routing;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import com.eirp.gateway.limits.ClientLimits;
import com.eirp.gateway.routing.GatewayProperties.Breaker;
import com.eirp.gateway.routing.GatewayProperties.Destination;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.util.WebUtils;

@Configuration
class RoutingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RoutingConfiguration.class);

    private final GatewayProperties properties;
    private final Rejections rejections;

    RoutingConfiguration(GatewayProperties properties, Rejections rejections) {
        this.properties = properties;
        this.rejections = rejections;
    }

    @Bean
    CircuitBreakerRegistry circuitBreakers() {
        Breaker breaker = properties.breaker();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(breaker.window())
                .minimumNumberOfCalls(breaker.minimumCalls())
                .failureRateThreshold(breaker.failurePercentage())
                .slowCallRateThreshold(breaker.failurePercentage())
                .slowCallDurationThreshold(breaker.slowCall())
                .waitDurationInOpenState(breaker.openFor())
                .permittedNumberOfCallsInHalfOpenState(breaker.trialCalls())
                // Sin esto, el panel lo mostraría abierto hasta la siguiente petición.
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .build());
        properties.destinations().keySet().forEach(name -> registry.circuitBreaker(name).getEventPublisher()
                .onStateTransition(event -> log.warn("Circuit breaker of {}: {}", name, event.getStateTransition())));
        return registry;
    }

    @Bean
    BulkheadRegistry concurrentCalls() {
        BulkheadRegistry registry = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(properties.maxConcurrentCalls())
                .maxWaitDuration(Duration.ZERO)
                .build());
        properties.destinations().keySet().forEach(registry::bulkhead);
        return registry;
    }

    @Bean
    MeterBinder circuitBreakerMetrics(CircuitBreakerRegistry breakers) {
        return TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers);
    }

    @Bean
    MeterBinder concurrentCallMetrics(BulkheadRegistry calls) {
        return TaggedBulkheadMetrics.ofBulkheadRegistry(calls);
    }

    /** De lo más barato a lo más caro. Lo que se rechaza antes no cuenta como fallo del servicio. */
    @Bean
    RouterFunction<ServerResponse> routes(
            CircuitBreakerRegistry breakers, BulkheadRegistry calls, ClientLimits limits) {
        RouterFunctions.Builder all = RouterFunctions.route();
        for (Map.Entry<String, Destination> entry : properties.destinations().entrySet()) {
            String name = entry.getKey();
            Destination destination = entry.getValue();
            CircuitBreaker breaker = breakers.circuitBreaker(name);
            RequestPredicate paths = destination.paths().stream()
                    .map(RequestPredicates::path)
                    .reduce(RequestPredicate::or)
                    .orElseThrow(() -> new IllegalArgumentException("No paths for " + name));
            all.add(route(name)
                    .route(paths, http())
                    .before(rejections::identify)
                    .before(uri(destination.url()))
                    .filter(limitPerClient(name, limits))
                    .filter(completeBody(name))
                    .filter(new DestinationProtection(
                            name, breaker, calls.bulkhead(name), properties.breaker().openFor(), rejections))
                    .build());
        }
        return all.build();
    }

    private HandlerFilterFunction<ServerResponse, ServerResponse> limitPerClient(String name, ClientLimits limits) {
        return (request, next) -> {
            Jwt token = ((JwtAuthenticationToken) request.principal().orElseThrow()).getToken();
            Optional<Duration> wait = limits.tryRequest(token.getSubject(), token.getClaimAsString("azp"));
            return wait.isEmpty()
                    ? next.handle(request)
                    : rejections.reject(request, name, Rejection.RATE_LIMITED, wait.get());
        };
    }

    private HandlerFilterFunction<ServerResponse, ServerResponse> completeBody(String name) {
        return (request, next) -> {
            IncomingRequest incoming = WebUtils.getNativeRequest(request.servletRequest(), IncomingRequest.class);
            try {
                incoming.readBody(properties.maxBodySize().toBytes(), properties.uploadTimeout());
            } catch (IncomingRequest.BodyTooLargeException e) {
                return rejections.reject(request, name, Rejection.BODY_TOO_LARGE, null);
            } catch (IOException e) {
                return rejections.reject(request, name, Rejection.SLOW_UPLOAD, null);
            }
            return next.handle(request);
        };
    }
}
