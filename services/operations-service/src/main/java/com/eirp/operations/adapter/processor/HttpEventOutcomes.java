package com.eirp.operations.adapter.processor;

import com.eirp.operations.application.EventOutcomes;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Pregunta al procesador con las credenciales del propio servicio, no con las del operador. */
@Component
class HttpEventOutcomes implements EventOutcomes {

    private static final String REGISTRATION = "event-processor";
    private static final Set<String> FINAL_STATUSES = Set.of("PROCESSED", "REJECTED");

    private final RestClient processor;

    HttpEventOutcomes(
            RestClient.Builder builder,
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            @Value("${eirp.event-processor.url}") String url) {
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        http.setReadTimeout(Duration.ofSeconds(5));
        var tokens = new OAuth2ClientHttpRequestInterceptor(tokenManager(registrations, authorizedClients, http));
        tokens.setClientRegistrationIdResolver(request -> REGISTRATION);
        // Si el procesador rechaza el token, se descarta y la siguiente consulta pide otro.
        tokens.setAuthorizationFailureHandler(
                OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(authorizedClients));
        this.processor = builder.baseUrl(url).requestFactory(http).requestInterceptor(tokens).build();
    }

    /** El cliente que usa Spring por defecto para pedir el token no tiene plazo. */
    private static OAuth2AuthorizedClientManager tokenManager(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            ClientHttpRequestFactory http) {
        var tokenEndpoint = new RestClientClientCredentialsTokenResponseClient();
        tokenEndpoint.setRestClient(RestClient.builder()
                .requestFactory(http)
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) ->
                        new OAuth2ErrorResponseErrorHandler().handleError(
                                request.getURI(), request.getMethod(), response))
                .build());
        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(credentials -> credentials.accessTokenResponseClient(tokenEndpoint))
                .build());
        return manager;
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
