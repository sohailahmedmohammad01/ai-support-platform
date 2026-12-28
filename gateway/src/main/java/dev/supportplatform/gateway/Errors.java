package dev.supportplatform.gateway;

import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/** Errors in the same shape as OpenAI's, so its libraries can read them. */
@RestControllerAdvice
class Errors {

    static Map<String, Object> body(String code, String message) {
        return Map.of("error", Map.of("message", message, "type", "gateway_error", "code", code));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> gateway(GatewayException e) {
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(e.status);
        if (e.retryAfterSeconds > 0) answer.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds));
        return answer.body(body(e.code, e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<Map<String, Object>> request(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(body("invalid_request_error", "The request couldn't be read."));
    }
}
