package dev.supportplatform.orders;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shows the signed-in customer their own orders on the web page. */
@RestController
class OrderController {

    private final OrderStore orders;
    private final Clock clock;

    OrderController(OrderStore orders, Clock clock) {
        this.orders = orders;
        this.clock = clock;
    }

    @GetMapping("/api/orders")
    List<OrderTools.OrderView> own(@AuthenticationPrincipal Jwt token) {
        Caller caller = Caller.of(token);
        LocalDate today = LocalDate.now(clock);
        return orders.of(caller.shop(), caller.name()).stream()
                .map(order -> OrderTools.view(order, today)).toList();
    }
}
