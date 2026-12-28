package dev.supportplatform.orders;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/** Who is signed in, and at which shop. Always from the signed token, never from the request or the AI. */
record Caller(String shop, String name, String role) {

    static Caller of(Jwt token) {
        return new Caller(token.getClaimAsString("shop"), token.getSubject(), token.getClaimAsString("role"));
    }

    static Caller current() {
        return of((Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal());
    }
}
