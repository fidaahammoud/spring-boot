package pl.piomin.services.gateway.security;

import java.util.List;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The current user. Login and logout are handled by Spring Security filters
 * ({@code POST /auth/login}, {@code POST /auth/logout}, see {@link SecurityConfig}).
 */
@RestController
public class AuthController {

    public record CurrentUser(String username, List<String> roles) {

        static CurrentUser of(Authentication authentication) {
            List<String> roles = authentication.getAuthorities().stream()
                    .map(a -> a.getAuthority().replaceFirst("^ROLE_", ""))
                    .sorted()
                    .toList();
            return new CurrentUser(authentication.getName(), roles);
        }
    }

    /** 200 with the user when logged in; 401 otherwise (it also issues the XSRF-TOKEN cookie). */
    @GetMapping("/auth/me")
    public CurrentUser me(Authentication authentication) {
        return CurrentUser.of(authentication);
    }
}
