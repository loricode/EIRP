package com.eirp.processing;

import com.eirp.processing.domain.RetryPolicy;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class EventProcessorApplication {

    public static void main(String[] args) {
        SpringApplication.run(EventProcessorApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Un reintento por cada cola de espera configurada. */
    @Bean
    RetryPolicy retryPolicy(@Value("${eirp.retry.delays}") Duration[] delays) {
        return new RetryPolicy(delays.length);
    }
}
