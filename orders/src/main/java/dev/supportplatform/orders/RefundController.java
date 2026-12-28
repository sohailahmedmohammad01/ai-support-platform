package dev.supportplatform.orders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class RefundController {

    private final RefundService refunds;
    private final ActivityLog log;

    RefundController(RefundService refunds, ActivityLog log) {
        this.refunds = refunds;
        this.log = log;
    }

    record Choice(@NotNull Boolean approve) {}

    /** A customer sees their own refunds. A support lead sees all of their shop's. */
    @GetMapping("/api/refunds")
    List<RefundService.Refund> list(@AuthenticationPrincipal Jwt token) {
        Caller caller = Caller.of(token);
        return caller.role().equals("lead") ? refunds.all(caller.shop()) : refunds.of(caller.shop(), caller.name());
    }

    /** Only a support lead gets here. See SecurityConfig. */
    @PostMapping("/api/refunds/{id}/decision")
    RefundService.Refund decide(
            @PathVariable long id, @Valid @RequestBody Choice choice, @AuthenticationPrincipal Jwt token) {
        Caller caller = Caller.of(token);
        return refunds.decide(caller.shop(), id, choice.approve(), caller.name())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT));
    }

    @GetMapping("/api/activity")
    List<ActivityLog.Entry> activity(@AuthenticationPrincipal Jwt token) {
        return log.latest(Caller.of(token).shop());
    }
}
