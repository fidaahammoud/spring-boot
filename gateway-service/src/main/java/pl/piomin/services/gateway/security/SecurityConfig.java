package pl.piomin.services.gateway.security;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.userdetails.MapReactiveUserDetailsService;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authentication.ServerAuthenticationFailureHandler;
import org.springframework.security.web.server.authentication.ServerAuthenticationSuccessHandler;
import org.springframework.security.web.server.authentication.logout.DelegatingServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.SecurityContextServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.WebSessionServerLogoutHandler;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.csrf.CookieServerCsrfTokenRepository;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.csrf.CsrfWebFilter;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher.MatchResult;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebSession;

import reactor.core.publisher.Mono;

/**
 * Authentication and authorization at the single entry point (docs/security.md).
 * <ul>
 *   <li><b>Web console</b>: {@code POST /auth/login} (form fields username, password) creates a
 *       server-side session; the browser keeps only the {@code SESSION} cookie (HttpOnly,
 *       SameSite=Strict). Write requests need the CSRF token: cookie {@code XSRF-TOKEN} echoed in
 *       the {@code X-XSRF-TOKEN} header (Angular does it automatically).</li>
 *   <li><b>API clients</b> (curl, scripts): HTTP Basic on every request, stateless. No CSRF
 *       check then: browsers never send Basic credentials by themselves here (no
 *       {@code WWW-Authenticate} challenge is ever sent), and a cross-site page cannot add an
 *       {@code Authorization} header without CORS, which is not enabled.</li>
 *   <li><b>Roles</b>: ADMIN may do everything; VIEWER may only read (GET).</li>
 *   <li>Errors are RFC 9457 problems: 401 (not logged in / bad credentials / locked),
 *       403 (role or CSRF).</li>
 * </ul>
 * Credentials never reach the business services: the gateway removes {@code Cookie} and
 * {@code Authorization} from forwarded requests (default-filters in application.yml).
 */
@Configuration
@EnableWebFluxSecurity
@EnableConfigurationProperties(AppSecurityProperties.class)
public class SecurityConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityConfig.class);
    private static final String[] API_PATHS = {"/account/**", "/customer/**", "/product/**", "/order/**"};

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    MapReactiveUserDetailsService userDetailsService(AppSecurityProperties properties, PasswordEncoder encoder) {
        if (properties.admin() == null || !properties.admin().isConfigured())
            throw new IllegalStateException("app.security.admin.username and app.security.admin.password must be set "
                    + "(APP_ADMIN_USERNAME / APP_ADMIN_PASSWORD in .env)");
        List<UserDetails> users = new ArrayList<>();
        users.add(user(properties.admin(), encoder, "ADMIN"));
        if (properties.viewer() != null && properties.viewer().isConfigured())
            users.add(user(properties.viewer(), encoder, "VIEWER"));
        LOGGER.info("Gateway users: {}", users.stream().map(u -> u.getUsername() + " " + u.getAuthorities()).toList());
        return new MapReactiveUserDetailsService(users);
    }

    private static UserDetails user(AppSecurityProperties.User user, PasswordEncoder encoder, String role) {
        String password = user.password().startsWith("{") ? user.password() : encoder.encode(user.password());
        return User.withUsername(user.username()).password(password).roles(role).build();
    }

    @Bean
    ReactiveAuthenticationManager authenticationManager(MapReactiveUserDetailsService users, PasswordEncoder encoder,
                                                        AppSecurityProperties properties) {
        UserDetailsRepositoryReactiveAuthenticationManager manager = new UserDetailsRepositoryReactiveAuthenticationManager(users);
        manager.setPasswordEncoder(encoder);
        return new LoginAttemptGuard(manager, properties.maxFailedAttempts(), properties.lockDuration(), Clock.systemUTC());
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ReactiveAuthenticationManager authenticationManager,
                                                  @Value("${server.reactive.session.cookie.secure:false}") boolean secureCookies) {
        CookieServerCsrfTokenRepository csrfRepository = CookieServerCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepository.setCookieCustomizer(cookie -> cookie.sameSite("Strict").secure(secureCookies));

        ServerAuthenticationEntryPoint notLoggedIn = (exchange, e) ->
                ProblemResponses.write(exchange, HttpStatus.UNAUTHORIZED, "Authentication required: log in first");

        return http
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .pathMatchers(HttpMethod.GET, API_PATHS).hasAnyRole("ADMIN", "VIEWER")
                        .pathMatchers(API_PATHS).hasRole("ADMIN")
                        .anyExchange().authenticated())
                .formLogin(form -> form
                        .requiresAuthenticationMatcher(ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST, "/auth/login"))
                        .authenticationManager(authenticationManager)
                        .authenticationEntryPoint(notLoggedIn)
                        .authenticationSuccessHandler(loginSucceeded())
                        .authenticationFailureHandler(loginFailed()))
                .httpBasic(basic -> basic
                        .authenticationManager(authenticationManager)
                        .authenticationEntryPoint(notLoggedIn))
                .logout(logout -> logout
                        .logoutUrl("/auth/logout")
                        .logoutHandler(new DelegatingServerLogoutHandler(
                                new SecurityContextServerLogoutHandler(), new WebSessionServerLogoutHandler()))
                        .logoutSuccessHandler((exchange, authentication) -> {
                            exchange.getExchange().getResponse().setStatusCode(HttpStatus.NO_CONTENT);
                            return exchange.getExchange().getResponse().setComplete();
                        }))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(csrfRequiredUnlessBasic())
                        .accessDeniedHandler((exchange, e) -> ProblemResponses.write(exchange, HttpStatus.FORBIDDEN,
                                "Missing or invalid CSRF token: reload the page and try again")))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(notLoggedIn)
                        .accessDeniedHandler(forbidden()))
                .addFilterAfter(csrfCookieWriter(), SecurityWebFiltersOrder.CSRF)
                .build();
    }

    /** Login OK: new session id (no session fixation), then the user as JSON. */
    private static ServerAuthenticationSuccessHandler loginSucceeded() {
        return (webFilterExchange, authentication) -> {
            var exchange = webFilterExchange.getExchange();
            LOGGER.info("Login succeeded for user '{}'", authentication.getName());
            return exchange.getSession()
                    .flatMap(WebSession::changeSessionId)
                    .then(ProblemResponses.json(exchange, HttpStatus.OK, MediaType.APPLICATION_JSON,
                            AuthController.CurrentUser.of(authentication)));
        };
    }

    private static ServerAuthenticationFailureHandler loginFailed() {
        return (webFilterExchange, exception) -> {
            String detail = exception instanceof LockedException
                    ? exception.getMessage()
                    : "Invalid username or password";
            LOGGER.warn("Login failed: {}", exception.getMessage());
            return ProblemResponses.write(webFilterExchange.getExchange(), HttpStatus.UNAUTHORIZED, detail);
        };
    }

    private static ServerAccessDeniedHandler forbidden() {
        return (exchange, e) -> ProblemResponses.write(exchange, HttpStatus.FORBIDDEN,
                "Your account is read-only: this action needs the ADMIN role");
    }

    /** Default CSRF rule (every non-GET/HEAD/OPTIONS/TRACE request) except HTTP Basic API calls. */
    private static ServerWebExchangeMatcher csrfRequiredUnlessBasic() {
        return exchange -> {
            String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6))
                return MatchResult.notMatch();
            return CsrfWebFilter.DEFAULT_CSRF_MATCHER.matches(exchange);
        };
    }

    /** The XSRF-TOKEN cookie is written only when the token is read: read it on every request. */
    private static WebFilter csrfCookieWriter() {
        return (exchange, chain) -> {
            Mono<CsrfToken> token = exchange.getAttribute(CsrfToken.class.getName());
            return (token != null ? token.then() : Mono.<Void>empty()).then(chain.filter(exchange));
        };
    }
}
