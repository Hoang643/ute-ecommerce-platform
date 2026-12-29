package com.ute.utecommerce.dto;

import com.ute.utecommerce.constant.ShopOrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class Shopping {
    private Shopping() {}

    public record CartLine(@NotNull Long variantId, @Min(1) @Max(100000) int quantity) {}
    public record CartInput(@NotNull @Size(max=100) List<@NotNull @Valid CartLine> items) {}
    public record CartRow(Long id, Long variantId, int quantity, String name, BigDecimal price,
                          String imageUrl, String shopName, Long shopId) {}

    public record OrderInput(@NotNull @Pattern(regexp="[A-Za-z0-9-]{16,64}") String requestId,
                             @NotBlank @Size(max=255) String receiverName,
                             @NotBlank @Pattern(regexp="[+]?[0-9]{8,19}") String receiverPhone,
                             @NotBlank @Size(max=100) String province, @Size(max=100) String district,
                             @NotBlank @Size(max=100) String ward,
                             @NotBlank @Size(max=500) String addressDetail,
                             @Size(max=500) String note,
                             @NotNull @Pattern(regexp="COD|QR") String paymentMethod,
                             @NotNull @Pattern(regexp="standard|express") String delivery,
                             @NotNull BigDecimal expectedTotal,
                             @NotEmpty @Size(max=100) List<@NotNull @Valid CartLine> items) {}
    public record Placed(Long id, String orderCode, BigDecimal total, String paymentMethod) {}

    public record PaymentView(Long orderId, String orderCode, String method, String status, BigDecimal amount,
                              String qrUrl, String bankId, String accountNumber, String accountName,
                              String content, long secondsLeft, boolean reported) {}
    public record Confirmation(@NotBlank @Size(max=200) String reference) {}
    public record PendingPayment(Long orderId, String orderCode, BigDecimal amount, LocalDateTime createdAt) {}

    public record Advance(@NotNull ShopOrderStatus status, @Size(max=50) String carrier,
                          @Size(max=100) String trackingNumber, @Size(max=500) String note) {}
    public record TrackingInput(@Size(max=255) String location, @NotBlank @Size(max=500) String description) {}
    public record Carrier(String code, String name) {}
    public record SellerItem(String name, String variant, String sku, int quantity, BigDecimal total) {}
    public record SellerOrder(Long id, String code, ShopOrderStatus status, String paymentMethod,
                              String paymentStatus, BigDecimal total, LocalDateTime createdAt, String receiverName,
                              String receiverPhone, String address, String note, String carrier,
                              String trackingNumber, List<SellerItem> items) {}
    public record Results<T>(List<T> items, int page, boolean hasNext) {}

    public record ReviewInput(@Min(1) @Max(5) byte rating, @Size(max=2000) String comment) {}
    public record Reply(@NotBlank @Size(max=2000) String reply) {}
    public record Visibility(@NotNull @Pattern(regexp="VISIBLE|HIDDEN") String status) {}
    public record ReviewView(Long id, String customer, String product, String variant, byte rating,
                             String comment, String reply, LocalDateTime createdAt) {}
    public record ProductReviews(double average, long total, List<ReviewView> items, int page, boolean hasNext) {}

    public record ChatStart(@NotNull Long productId) {}
    public record MessageInput(@NotBlank @Size(max=2000) String content) {}
    public record ChatThread(Long id, String title, LocalDateTime updatedAt) {}
    public record ChatLine(Long id, Long conversationId, String sender, boolean mine, String content,
                           LocalDateTime createdAt) {}
}
