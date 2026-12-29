package com.ute.utecommerce.service;

import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.entity.*;
import com.ute.utecommerce.repository.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CartService {
    private final CartRepository carts;
    private final CartItemRepository items;
    private final ProductVariantRepository variants;
    private final ProductImageRepository images;
    private final UserRepository users;

    public List<CartRow> view(Long actor) {
        return carts.findByUser_Id(actor)
                .map(c -> items.findByCart_IdOrderByIdAsc(c.getId()).stream().map(this::row).toList())
                .orElse(List.of());
    }

    // Stock and price are checked when the order is placed; the cart only remembers choices.
    @Transactional
    public List<CartRow> replace(Long actor, CartInput input) {
        var user = users.findLockedById(actor).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        Cart cart = carts.findByUser_Id(actor).orElseGet(() -> {
            Cart created = new Cart();
            created.setUser(user);
            return carts.save(created);
        });
        Map<Long, Integer> wanted = new LinkedHashMap<>();
        for (var line : input.items()) wanted.put(line.variantId(), line.quantity());
        for (var existing : items.findByCart_IdOrderByIdAsc(cart.getId())) {
            Integer quantity = wanted.remove(existing.getVariant().getId());
            if (quantity == null) items.delete(existing);
            else existing.setQuantity(quantity);
        }
        wanted.forEach((variantId, quantity) -> variants.findById(variantId).ifPresent(variant -> {
            CartItem item = new CartItem();
            item.setCart(cart);
            item.setVariant(variant);
            item.setQuantity(quantity);
            items.save(item);
        }));
        items.flush();
        return view(actor);
    }

    private CartRow row(CartItem item) {
        var variant = item.getVariant();
        var product = variant.getProduct();
        String image = variant.getImageUrl() != null ? variant.getImageUrl()
                : images.findByProduct_IdInOrderByIsPrimaryDescSortOrderAscIdAsc(List.of(product.getId()))
                        .stream().findFirst().map(ProductImage::getImageUrl).orElse(null);
        return new CartRow(product.getId(), variant.getId(), item.getQuantity(), product.getName(),
                variant.getPrice(), image, product.getShop().getName(), product.getShop().getId());
    }
}
