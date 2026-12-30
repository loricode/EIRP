package com.eirp.operations.adapter.processor;

import com.eirp.operations.adapter.ServiceIdentity;
import com.eirp.operations.application.EventOutcomes;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Pregunta al procesador con las credenciales del propio servicio, no con las del operador. */
@Component
class HttpEventOutcomes implements EventOutcomes {

    private static final Set<String> FINAL_STATUSES = Set.of("PROCESSED", "REJECTED");

    private final RestClient processor;

    HttpEventOutcomes(
            RestClient.Builder builder,
            ServiceIdentity identity,
            @Value("${eirp.event-processor.url}") String url) {
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        http.setReadTimeout(Duration.ofSeconds(5));
        this.processor = builder.baseUrl(url).requestFactory(http).requestInterceptor(identity.tokens()).build();
    }

    @Override
    public Optional<String> find(UUID eventId) {
        try {
            EventStatus event = processor.get()
                    .uri("/api/v1/events/{id}", eventId)
                    .retrieve()
                    .body(EventStatus.class);
            return Optional.ofNullable(event).map(EventStatus::status).filter(FINAL_STATUSES::contains);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw new UnavailableException(e);
        } catch (RestClientException | OAuth2AuthorizationException e) {
            throw new UnavailableException(e);
        }
    }

    private record EventStatus(String status) {}
}
