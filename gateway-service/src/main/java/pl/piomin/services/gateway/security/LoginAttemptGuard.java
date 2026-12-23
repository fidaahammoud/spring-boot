package pl.piomin.services.gateway.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

import reactor.core.publisher.Mono;

/**
 * Slows down password guessing: after {@code maxFailedAttempts} failed logins for a username,
 * every login for it (even with the right password) is refused until {@code lockDuration} has
 * passed. Counts are kept in memory, per gateway instance.
 */
public class LoginAttemptGuard implements ReactiveAuthenticationManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(LoginAttemptGuard.class);

    private final ReactiveAuthenticationManager delegate;
    private final int maxFailedAttempts;
    private final Duration lockDuration;
    private final Clock clock;
    private final ConcurrentHashMap<String, Attempts> attempts = new ConcurrentHashMap<>();

    private record Attempts(int failures, Instant lockedUntil) {
    }

    public LoginAttemptGuard(ReactiveAuthenticationManager delegate, int maxFailedAttempts, Duration lockDuration, Clock clock) {
        this.delegate = delegate;
        this.maxFailedAttempts = maxFailedAttempts;
        this.lockDuration = lockDuration;
        this.clock = clock;
    }

    @Override
    public Mono<Authentication> authenticate(Authentication authentication) {
        String username = key(authentication.getName());
        Attempts current = attempts.get(username);
        Instant now = clock.instant();
        if (current != null && current.lockedUntil() != null && now.isBefore(current.lockedUntil())) {
            long seconds = Math.max(1, Duration.between(now, current.lockedUntil()).toSeconds());
            return Mono.error(new LockedException("Too many failed logins: try again in " + seconds + " s"));
        }
        return delegate.authenticate(authentication)
                .doOnNext(ok -> attempts.remove(username))
                .doOnError(AuthenticationException.class, e -> recordFailure(username));
    }

    private void recordFailure(String username) {
        Attempts updated = attempts.compute(username, (name, previous) -> {
            int failures = (previous == null || previous.lockedUntil() != null ? 0 : previous.failures()) + 1;
            Instant lockedUntil = failures >= maxFailedAttempts ? clock.instant().plus(lockDuration) : null;
            return new Attempts(failures, lockedUntil);
        });
        if (updated.lockedUntil() != null)
            LOGGER.warn("Login locked for user '{}' until {} after {} failed attempts", username, updated.lockedUntil(), maxFailedAttempts);
    }

    private static String key(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }
}
