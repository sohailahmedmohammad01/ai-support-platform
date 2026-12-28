package dev.supportplatform.orders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Customers who asked for a person. The assistant adds them, and the shop's support lead sees them. */
@RestController
class HandoverController {

    private final ShopDb db;
    private final Clock clock;

    HandoverController(ShopDb db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    record Request(@NotBlank @Size(max = 1000) String message) {}

    record Handover(long id, LocalDateTime at, String customer, String message) {}

    @PostMapping("/api/handovers")
    void add(@Valid @RequestBody Request request, @AuthenticationPrincipal Jwt token) {
        Caller caller = Caller.of(token);
        db.in(caller.shop(), sql -> sql.sql(
                "INSERT INTO handovers (shop, at, customer, message) VALUES (?, ?, ?, ?)")
                .params(caller.shop(), LocalDateTime.now(clock), caller.name(), request.message()).update());
    }

    @GetMapping("/api/handovers")
    List<Handover> latest(@AuthenticationPrincipal Jwt token) {
        String shop = Caller.of(token).shop();
        return db.in(shop, sql -> sql.sql(
                "SELECT id, at, customer, message FROM handovers WHERE shop = ? ORDER BY id DESC LIMIT 50")
                .param(shop).query(Handover.class).list());
    }
}
