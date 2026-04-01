package no.skatt.mva.infrastructure;

import lombok.RequiredArgsConstructor;
import no.skatt.mva.domain.port.TokenStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Redis-backed implementation of {@link TokenStore}.
 * Stores OAuth tokens (ID-porten, Altinn) and PKCE login state.
 *
 * Uses Spring Data Redis's {@link StringRedisTemplate}.
 * Configure the Redis connection in application.yml:
 * <pre>
 * spring:
 *   redis:
 *     host: localhost
 *     port: 6379
 *     password: CHANGE_ME
 * </pre>
 *
 * For single-node development without Redis, replace this bean with an
 * in-memory implementation — see {@link TokenStore} for an example.
 */
@Component
@RequiredArgsConstructor
public class RedisTokenStore implements TokenStore {

    private final StringRedisTemplate redis;

    @Override
    public void store(String key, String value, Duration ttl) {
        redis.opsForValue().set(key, value, ttl);
    }

    @Override
    public Optional<String> get(String key) {
        return Optional.ofNullable(redis.opsForValue().get(key));
    }

    @Override
    public void delete(String key) {
        redis.delete(key);
    }

    @Override
    public boolean exists(String key) {
        Boolean has = redis.hasKey(key);
        return Boolean.TRUE.equals(has);
    }
}
