package pl.piomin.services.gateway.security;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Users and login protection of the gateway ({@code app.security.*}, set from .env by Docker
 * Compose). Passwords may be plain text (hashed with BCrypt at startup) or already encoded,
 * e.g. {@code {bcrypt}$2a$10$...}. The viewer account is optional: it is created only when both
 * its username and password are set.
 *
 * @param admin             full access (read and write)
 * @param viewer            read-only access (GET requests)
 * @param maxFailedAttempts failed logins allowed for one username before it is locked
 * @param lockDuration      how long a username stays locked after too many failures
 */
@ConfigurationProperties("app.security")
public record AppSecurityProperties(
        User admin,
        User viewer,
        @DefaultValue("5") int maxFailedAttempts,
        @DefaultValue("PT1M") Duration lockDuration) {

    public record User(String username, String password) {

        boolean isConfigured() {
            return username != null && !username.isBlank() && password != null && !password.isBlank();
        }
    }
}
