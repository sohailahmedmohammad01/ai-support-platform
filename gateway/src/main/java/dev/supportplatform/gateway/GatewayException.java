package dev.supportplatform.gateway;

import org.springframework.http.HttpStatusCode;

/** An error for the caller, in the same shape as OpenAI's. */
class GatewayException extends RuntimeException {

    final HttpStatusCode status;
    final String code;
    final long retryAfterSeconds;

    GatewayException(HttpStatusCode status, String code, String message) {
        this(status, code, message, 0);
    }

    GatewayException(HttpStatusCode status, String code, String message, long retryAfterSeconds) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
