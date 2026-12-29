package com.eirp.processing.adapter.status;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;

@Configuration
@EnableConfigurationProperties(DynamoConfiguration.DynamoProperties.class)
class DynamoConfiguration {

    /**
     * @param endpoint solo para DynamoDB Local; vacío usa AWS y sus credenciales habituales
     * @param createTable solo para desarrollo; en AWS la tabla se crea con infraestructura como código
     */
    @ConfigurationProperties("eirp.dynamodb")
    record DynamoProperties(URI endpoint, String region, String table, boolean createTable) {

        boolean local() {
            return endpoint != null && !endpoint.toString().isBlank();
        }
    }

    @Bean
    DynamoDbClient dynamoDbClient(DynamoProperties properties) {
        DynamoDbClientBuilder builder = DynamoDbClient.builder()
                .region(Region.of(properties.region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(1))
                        .socketTimeout(Duration.ofSeconds(2)))
                .overrideConfiguration(config -> config.apiCallTimeout(Duration.ofSeconds(4)));
        if (properties.local()) {
            // DynamoDB Local no valida las credenciales, pero el SDK exige alguna.
            builder.endpointOverride(properties.endpoint())
                    .credentialsProvider(
                            StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")));
        }
        return builder.build();
    }
}
