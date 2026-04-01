package no.skatt.mva.domain.port;

import java.time.Duration;
import java.util.Optional;

/**
 * Port for caching short-lived OAuth tokens from ID-porten and Altinn.
 *
 * The default implementation uses Redis (see infrastructure layer).
 * You can swap in an in-memory implementation for testing or single-node
 * deployments:
 *
 * <pre>{@code
 * @Component
 * @ConditionalOnMissingBean(TokenStore.class)
 * public class InMemoryTokenStore implements TokenStore {
 *     private final Map<String, String> cache = new ConcurrentHashMap<>();
 *
 *     public void store(String key, String value, Duration ttl) {
 *         cache.put(key, value);
 *         // TTL not enforced in memory — fine for tests / single-node dev
 *     }
 *
 *     public Optional<String> get(String key) {
 *         return Optional.ofNullable(cache.get(key));
 *     }
 *
 *     public void delete(String key) { cache.remove(key); }
 *
 *     public boolean exists(String key) { return cache.containsKey(key); }
 * }
 * }</pre>
 */
public interface TokenStore {

    /**
     * Store a value with an expiry.
     *
     * @param key   cache key (namespaced by the calling service)
     * @param value serialised token or payload
     * @param ttl   time-to-live; implementations should honour this
     */
    void store(String key, String value, Duration ttl);

    /**
     * Retrieve a stored value.
     *
     * @param key cache key
     * @return value if present and not expired, empty otherwise
     */
    Optional<String> get(String key);

    /**
     * Delete a stored value (e.g. on logout or after token exchange).
     *
     * @param key cache key
     */
    void delete(String key);

    /**
     * Check whether a key exists (without reading the value).
     *
     * @param key cache key
     * @return true if the key exists and has not expired
     */
    boolean exists(String key);

    // --- Convenience key builders ---

    static String idPortenTokenKey(String userId) {
        return "mva:idporten:token:" + userId;
    }

    static String altinnTokenKey(String userId) {
        return "mva:altinn:token:" + userId;
    }

    static String loginStateKey(String state) {
        return "mva:login:state:" + state;
    }
}
