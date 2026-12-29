package com.ute.utecommerce.controller;

import com.ute.utecommerce.constant.ShopOrderStatus;
import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.service.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Seller and administrator operations; the /api/seller and /api/admin prefixes are guarded by ApiSecurity. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class FulfillmentController {
    private final OrderService orders;
    private final PaymentService payments;
    private final ReviewService reviews;

    @GetMapping("/seller/orders")
    Results<SellerOrder> list(@AuthenticationPrincipal Long actor, @RequestParam(required=false) ShopOrderStatus status,
                              @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int page) {
        return orders.sellerOrders(actor, status, page);
    }

    @GetMapping("/seller/carriers")
    List<Carrier> carriers() {
        return orders.carriers();
    }

    @PutMapping("/seller/orders/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void advance(@AuthenticationPrincipal Long actor, @PathVariable Long id, @Valid @RequestBody Advance input) {
        orders.advance(actor, id, input);
    }

    @PostMapping("/seller/orders/{id}/tracking")
    @ResponseStatus(HttpStatus.CREATED)
    void track(@AuthenticationPrincipal Long actor, @PathVariable Long id, @Valid @RequestBody TrackingInput input) {
        orders.track(actor, id, input);
    }

    @GetMapping("/seller/reviews")
    Results<ReviewView> reviews(@AuthenticationPrincipal Long actor,
                                @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int page) {
        return reviews.shop(actor, page);
    }

    @PutMapping("/seller/reviews/{id}/reply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reply(@AuthenticationPrincipal Long actor, @PathVariable Long id, @Valid @RequestBody Reply input) {
        reviews.reply(actor, id, input.reply());
    }

    @GetMapping("/admin/payments")
    List<PendingPayment> pending() {
        return payments.pending();
    }

    @PostMapping("/admin/payments/{orderId}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@PathVariable Long orderId, @Valid @RequestBody Confirmation input) {
        payments.confirm(orderId, input.reference());
    }

    @PutMapping("/admin/reviews/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void visibility(@PathVariable Long id, @Valid @RequestBody Visibility input) {
        reviews.visibility(id, input.status());
    }

    @GetMapping("/catalog/products/{id}/reviews")
    ProductReviews product(@PathVariable Long id, @RequestParam(defaultValue="0") @Min(0) @Max(1000000) int page) {
        return reviews.product(id, page);
    }
}
