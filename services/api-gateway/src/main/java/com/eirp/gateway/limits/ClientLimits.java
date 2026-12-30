package com.eirp.gateway.limits;

import com.eirp.gateway.limits.Limits.Rate;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Cuenta en memoria las peticiones de cada cliente. Con varias instancias, cada una contaría por su lado. */
@Component
public class ClientLimits {

    private static final int MAX_CLIENTS = 10_000;

    private final Cache<Key, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(MAX_CLIENTS)
            .expireAfterAccess(Duration.ofMinutes(10))
            .build();
    private volatile Limits limits;

    ClientLimits(LimitsSource source) {
        this.limits = source.atStartup();
    }

    /**
     * @param subject identidad del token: distingue a los usuarios que comparten un mismo cliente
     * @return vacío si la petición cabe en su límite; si no, cuánto debe esperar
     */
    public Optional<Duration> tryRequest(String subject, String client) {
        Bucket bucket = buckets.get(new Key(subject, limits.of(client)), key -> newBucket(key.rate()));
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        return probe.isConsumed() ? Optional.empty() : Optional.of(Duration.ofNanos(probe.getNanosToWaitForRefill()));
    }

    void replace(Limits newLimits) {
        limits = newLimits;
    }

    private static Bucket newBucket(Rate rate) {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(rate.burst()).refillGreedy(rate.perSecond(), Duration.ofSeconds(1)))
                .build();
    }

    /** Incluye el límite: al cambiarlo empieza un contador nuevo, solo para los clientes afectados. */
    private record Key(String subject, Rate rate) {}
}
