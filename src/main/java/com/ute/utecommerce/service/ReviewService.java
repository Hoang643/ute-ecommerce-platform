package com.ute.utecommerce.service;

import com.ute.utecommerce.constant.ShopOrderStatus;
import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.entity.*;
import com.ute.utecommerce.repository.ReviewRepository;
import com.ute.utecommerce.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReviewService {
    private final EntityManager em;
    private final ReviewRepository reviews;
    private final UserRepository users;
    private final SellerAccess sellers;
    private final Notifier notifier;

    @Transactional
    public void create(Long actor, Long orderItemId, ReviewInput input) {
        // The user lock serializes double submissions from the same account.
        User user = users.findLockedById(actor).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        OrderItem item = em.find(OrderItem.class, orderItemId);
        if (item == null || !item.getShopOrder().getOrder().getUser().getId().equals(actor)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        var status = item.getShopOrder().getStatus();
        if (status != ShopOrderStatus.DELIVERED && status != ShopOrderStatus.COMPLETED) {
            throw new ResponseStatusException(CONFLICT, "Chỉ đánh giá được sản phẩm đã giao.");
        }
        if (reviews.existsByOrderItem_Id(orderItemId)) {
            throw new ResponseStatusException(CONFLICT, "Bạn đã đánh giá sản phẩm này.");
        }
        Review review = new Review();
        review.setOrderItem(item);
        review.setUser(user);
        review.setRating(input.rating());
        review.setComment(input.comment() == null || input.comment().isBlank() ? null : input.comment().strip());
        reviews.save(review);
        notifier.notify(item.getShopOrder().getShop().getOwner().getId(), "REVIEW", "Đánh giá mới",
                item.getProductName() + ": " + input.rating() + " sao", "/seller/orders");
    }

    public ProductReviews product(Long productId, int page) {
        var rows = reviews.findByOrderItem_Variant_Product_IdAndStatus(productId, "VISIBLE", newest(page));
        Object[] totals = em.createQuery("select coalesce(avg(r.rating), 0.0), count(r) from Review r"
                        + " where r.orderItem.variant.product.id = :id and r.status = 'VISIBLE'", Object[].class)
                .setParameter("id", productId).getSingleResult();
        return new ProductReviews(((Number) totals[0]).doubleValue(), ((Number) totals[1]).longValue(),
                rows.stream().map(r -> view(r, true)).toList(), page, rows.hasNext());
    }

    public Results<ReviewView> shop(Long actor, int page) {
        var rows = reviews.findByOrderItem_ShopOrder_Shop_Id(sellers.requireShop(actor).getId(), newest(page));
        return new Results<>(rows.stream().map(r -> view(r, false)).toList(), page, rows.hasNext());
    }

    @Transactional
    public void reply(Long actor, Long id, String reply) {
        Long shopId = sellers.requireShop(actor).getId();
        Review review = reviews.findById(id)
                .filter(r -> r.getOrderItem().getShopOrder().getShop().getId().equals(shopId))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        review.setSellerReply(reply.strip());
        review.setRepliedAt(TokenService.now());
        notifier.notify(review.getUser().getId(), "REVIEW", "Cửa hàng đã phản hồi đánh giá",
                review.getOrderItem().getProductName(),
                "/account/orders/" + review.getOrderItem().getShopOrder().getOrder().getId());
    }

    @Transactional
    public void visibility(Long id, String status) {
        reviews.findById(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND)).setStatus(status);
    }

    private static PageRequest newest(int page) {
        return PageRequest.of(page, 10, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    private ReviewView view(Review r, boolean masked) {
        String name = r.getUser().getFullName().strip();
        if (masked) name = name.substring(0, name.offsetByCodePoints(0, 1)) + "***";
        return new ReviewView(r.getId(), name, r.getOrderItem().getProductName(), r.getOrderItem().getVariantName(),
                r.getRating(), r.getComment(), r.getSellerReply(), r.getCreatedAt());
    }
}
