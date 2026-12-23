package pl.piomin.services.gateway.security;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/** Writes security errors as RFC 9457 problems, like the business services do. */
final class ProblemResponses {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ProblemResponses() {
    }

    static Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String detail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", status.getReasonPhrase());
        body.put("status", status.value());
        body.put("detail", detail);
        return json(exchange, status, MediaType.APPLICATION_PROBLEM_JSON, body);
    }

    static Mono<Void> json(ServerWebExchange exchange, HttpStatus status, MediaType type, Object body) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted())
            return Mono.empty();
        response.setStatusCode(status);
        response.getHeaders().setContentType(type);
        byte[] bytes = MAPPER.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }
}
