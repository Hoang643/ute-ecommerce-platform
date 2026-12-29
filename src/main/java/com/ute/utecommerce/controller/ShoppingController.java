package com.ute.utecommerce.controller;

import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.service.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/customer")
public class ShoppingController {
    private final CartService carts;
    private final OrderService orders;
    private final PaymentService payments;
    private final ReviewService reviews;

    @GetMapping("/cart")
    List<CartRow> cart(@AuthenticationPrincipal Long actor) {
        return carts.view(actor);
    }

    @PutMapping("/cart")
    List<CartRow> save(@AuthenticationPrincipal Long actor, @Valid @RequestBody CartInput input) {
        return carts.replace(actor, input);
    }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    Placed place(@AuthenticationPrincipal Long actor, @Valid @RequestBody OrderInput input) {
        return orders.place(actor, input);
    }

    @PostMapping("/orders/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal Long actor, @PathVariable Long id) {
        orders.cancel(actor, id);
    }

    @PostMapping("/shop-orders/{id}/received")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void received(@AuthenticationPrincipal Long actor, @PathVariable Long id) {
        orders.received(actor, id);
    }

    @GetMapping("/orders/{id}/payment")
    PaymentView payment(@AuthenticationPrincipal Long actor, @PathVariable Long id) {
        return payments.view(actor, id);
    }

    @PostMapping("/orders/{id}/payment/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void report(@AuthenticationPrincipal Long actor, @PathVariable Long id) {
        payments.report(actor, id);
    }

    @PostMapping("/order-items/{id}/review")
    @ResponseStatus(HttpStatus.CREATED)
    void review(@AuthenticationPrincipal Long actor, @PathVariable Long id, @Valid @RequestBody ReviewInput input) {
        reviews.create(actor, id, input);
    }
}
