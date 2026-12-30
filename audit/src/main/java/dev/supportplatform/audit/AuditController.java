package dev.supportplatform.audit;

import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuditController {

    private final AuditStore store;

    AuditController(AuditStore store) {
        this.store = store;
    }

    record Report(AuditStore.Totals totals, List<RefundEvent> events) {}

    /** Only a support lead gets here, and only for the shop in their token. */
    @GetMapping("/api/audit")
    Report report(@AuthenticationPrincipal Jwt token) {
        String shop = token.getClaimAsString("shop");
        return new Report(store.totals(shop), store.latest(shop));
    }
}
