package com.ute.utecommerce.service;

import com.ute.utecommerce.constant.*;
import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.entity.*;
import com.ute.utecommerce.repository.*;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static java.util.stream.Collectors.joining;
import static org.springframework.http.HttpStatus.*;

/**
 * Every change to an existing order locks its row first, so payment confirmation, cancellation,
 * expiry and seller updates cannot interleave.
 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class OrderService {
    private static final BigDecimal STANDARD_FEE = new BigDecimal("30000");
    private static final BigDecimal EXPRESS_FEE = new BigDecimal("45000");

    private final EntityManager em;
    private final UserRepository users;
    private final OrderRepository orders;
    private final ShopOrderRepository shopOrders;
    private final ProductVariantRepository variants;
    private final ProductImageRepository images;
    private final CatalogSearchRepository catalog;
    private final TaxonomyService taxonomy;
    private final SellerAccess sellers;
    private final PaymentService payments;
    private final Notifier notifier;

    public Placed place(Long actor, OrderInput input) {
        User user = users.findLockedById(actor).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        String code = code(actor, input.requestId());
        var repeated = orders.findByOrderCode(code);
        if (repeated.isPresent()) return placed(repeated.get()); // A retried request returns the same order.
        if (input.paymentMethod().equals("QR")) payments.requireQrConfigured();

        // Lock variants in id order to avoid deadlocks between concurrent checkouts.
        var wanted = new TreeMap<Long, Integer>();
        for (var line : input.items()) wanted.merge(line.variantId(), line.quantity(), Integer::sum);
        var categories = taxonomy.activeCategoryIds(null);
        var byShop = new LinkedHashMap<Long, List<ProductVariant>>();
        BigDecimal subtotal = BigDecimal.ZERO;
        for (var entry : wanted.entrySet()) {
            ProductVariant v = variants.lockById(entry.getKey()).orElseThrow(() -> conflict("Sản phẩm không còn bán."));
            Product p = v.getProduct();
            if (!v.getStatus().equals("ACTIVE") || categories.isEmpty()
                    || catalog.visibleVariantCount(p.getId(), categories) == 0) {
                throw conflict(p.getName() + " không còn bán.");
            }
            if (v.getStockQuantity() - v.getReservedQuantity() < entry.getValue()) {
                throw conflict(p.getName() + " không đủ hàng.");
            }
            byShop.computeIfAbsent(p.getShop().getId(), key -> new ArrayList<>()).add(v);
            subtotal = subtotal.add(v.getPrice().multiply(BigDecimal.valueOf(entry.getValue())));
        }
        BigDecimal fee = input.delivery().equals("express") ? EXPRESS_FEE : STANDARD_FEE;
        BigDecimal shipping = fee.multiply(BigDecimal.valueOf(byShop.size())); // One parcel per shop.
        BigDecimal total = subtotal.add(shipping);
        if (total.compareTo(input.expectedTotal()) != 0) {
            throw conflict("Giá hoặc phí vận chuyển đã thay đổi. Vui lòng kiểm tra lại giỏ hàng.");
        }

        Order order = new Order();
        order.setOrderCode(code);
        order.setUser(user);
        order.setReceiverName(input.receiverName().strip());
        order.setReceiverPhone(input.receiverPhone());
        order.setProvince(input.province().strip());
        order.setDistrict(blankToNull(input.district()));
        order.setWard(input.ward().strip());
        order.setAddressDetail(input.addressDetail().strip());
        order.setSubtotal(subtotal);
        order.setShippingFee(shipping);
        order.setTotalAmount(total);
        order.setPaymentMethod(input.paymentMethod());
        orders.save(order);

        // Unpaid transfers release their stock after a day. COD reservations last until the seller acts.
        LocalDateTime expires = input.paymentMethod().equals("QR")
                ? TokenService.now().plusMinutes(PaymentService.QR_MINUTES) : TokenService.now().plusDays(365);
        int parcel = 0;
        for (var group : byShop.values()) {
            Shop shop = group.getFirst().getProduct().getShop();
            BigDecimal goods = group.stream().map(v -> v.getPrice().multiply(BigDecimal.valueOf(wanted.get(v.getId()))))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            ShopOrder part = new ShopOrder();
            part.setShopOrderCode(code + "S" + (++parcel));
            part.setOrder(order);
            part.setShop(shop);
            part.setSubtotal(goods);
            part.setShippingFee(fee);
            part.setTotalAmount(goods.add(fee));
            part.setSellerRevenue(goods);
            part.setNote(blankToNull(input.note()));
            shopOrders.save(part);
            for (var v : group) {
                int quantity = wanted.get(v.getId());
                OrderItem item = new OrderItem();
                item.setShopOrder(part);
                item.setVariant(v);
                item.setProductName(v.getProduct().getName());
                item.setVariantName(v.getName());
                item.setSku(v.getSku());
                item.setImageUrl(v.getImageUrl() != null ? v.getImageUrl()
                        : images.findByProduct_IdInOrderByIsPrimaryDescSortOrderAscIdAsc(List.of(v.getProduct().getId()))
                                .stream().findFirst().map(ProductImage::getImageUrl).orElse(null));
                item.setUnitPrice(v.getPrice());
                item.setQuantity(quantity);
                item.setTotalPrice(v.getPrice().multiply(BigDecimal.valueOf(quantity)));
                em.persist(item);
                StockReservation hold = new StockReservation();
                hold.setOrderItem(item);
                hold.setQuantity(quantity);
                hold.setExpiresAt(expires);
                em.persist(hold);
                v.setReservedQuantity(v.getReservedQuantity() + quantity);
            }
            history(part, actor, null, ShopOrderStatus.PENDING, "Khách đặt hàng");
            notifier.notify(shop.getOwner().getId(), "ORDER", "Đơn hàng mới " + part.getShopOrderCode(),
                    "Bạn có đơn hàng mới cần xử lý.", "/seller/orders");
        }
        payments.open(order);
        em.createQuery("delete from CartItem i where i.cart.id in (select c.id from Cart c where c.user.id = :actor)"
                + " and i.variant.id in :variants").setParameter("actor", actor)
                .setParameter("variants", wanted.keySet()).executeUpdate();
        boolean transfer = input.paymentMethod().equals("QR");
        notifier.notify(actor, "ORDER", transfer ? "Đơn chờ thanh toán" : "Đặt hàng thành công",
                "Đơn " + code + (transfer ? " cần chuyển khoản trong 15 phút." : " đã được ghi nhận."),
                "/account/orders/" + order.getId());
        return placed(order);
    }

    public void cancel(Long actor, Long orderId) {
        Order order = orders.lockById(orderId).filter(o -> o.getUser().getId().equals(actor))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (order.getPaymentStatus().equals("PAID")) {
            throw conflict("Đơn đã thanh toán. Vui lòng liên hệ hỗ trợ để hủy và hoàn tiền.");
        }
        var parts = shopOrders.findByOrder_IdOrderByIdAsc(orderId);
        if (parts.stream().anyMatch(s -> s.getStatus() != ShopOrderStatus.PENDING
                && s.getStatus() != ShopOrderStatus.CANCELLED)) {
            throw conflict("Cửa hàng đã xử lý đơn nên không thể hủy.");
        }
        cancelAll(order, parts, actor, "Khách hủy đơn", StockReservationStatus.RELEASED);
    }

    public void expire(Long orderId) {
        Order order = orders.lockById(orderId).orElse(null);
        if (order == null || !order.getPaymentMethod().equals("QR") || !order.getPaymentStatus().equals("PENDING")) return;
        cancelAll(order, shopOrders.findByOrder_IdOrderByIdAsc(orderId), null, "Quá hạn thanh toán",
                StockReservationStatus.EXPIRED);
        notifier.notify(order.getUser().getId(), "ORDER", "Đơn hàng đã hủy",
                "Đơn " + order.getOrderCode() + " quá hạn thanh toán.", "/account/orders/" + orderId);
    }

    public void received(Long actor, Long shopOrderId) {
        Order order = lockOrderOf(shopOrderId);
        if (!order.getUser().getId().equals(actor)) throw new ResponseStatusException(NOT_FOUND);
        ShopOrder part = shopOrders.findById(shopOrderId).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (part.getStatus() != ShopOrderStatus.DELIVERED) throw conflict("Đơn chưa được giao.");
        move(part, actor, ShopOrderStatus.COMPLETED, "Khách xác nhận đã nhận hàng");
        notifier.notify(part.getShop().getOwner().getId(), "ORDER", "Đơn hoàn thành " + part.getShopOrderCode(),
                "Khách đã nhận hàng.", "/seller/orders");
    }

    public void advance(Long actor, Long shopOrderId, Advance input) {
        Shop shop = sellers.requireShop(actor);
        Order order = lockOrderOf(shopOrderId);
        ShopOrder part = owned(shop, shopOrderId);
        ShopOrderStatus from = part.getStatus(), to = input.status();
        boolean next = switch (to) {
            case CONFIRMED -> from == ShopOrderStatus.PENDING;
            case PROCESSING -> from == ShopOrderStatus.CONFIRMED;
            case SHIPPING -> from == ShopOrderStatus.PROCESSING;
            case DELIVERED -> from == ShopOrderStatus.SHIPPING;
            case CANCELLED -> from == ShopOrderStatus.PENDING || from == ShopOrderStatus.CONFIRMED
                    || from == ShopOrderStatus.PROCESSING;
            default -> false;
        };
        if (!next) throw conflict("Không thể chuyển từ " + from + " sang " + to + ".");
        boolean transfer = order.getPaymentMethod().equals("QR");
        if (transfer && to == ShopOrderStatus.CANCELLED) {
            throw conflict("Đơn chuyển khoản không thể hủy từ cửa hàng. Vui lòng liên hệ quản trị viên.");
        }
        if (transfer && !order.getPaymentStatus().equals("PAID")) throw conflict("Đơn đang chờ thanh toán.");
        String note = blankToNull(input.note());
        if (to == ShopOrderStatus.SHIPPING) {
            ship(part, input);
            settle(part, actor, StockReservationStatus.CONSUMED);
        }
        if (to == ShopOrderStatus.CANCELLED) settle(part, actor, StockReservationStatus.RELEASED);
        if (to == ShopOrderStatus.DELIVERED) {
            Shipment shipment = shipment(shopOrderId);
            if (shipment != null) {
                shipment.setStatus("DELIVERED");
                shipment.setDeliveredAt(TokenService.now());
            }
        }
        move(part, actor, to, note);
        payments.collectOnDelivery(order, shopOrders.findByOrder_IdOrderByIdAsc(order.getId()));
        notifier.notify(order.getUser().getId(), "ORDER", "Cập nhật đơn " + part.getShopOrderCode(),
                "Trạng thái mới: " + label(to), "/account/orders/" + order.getId());
    }

    public void track(Long actor, Long shopOrderId, TrackingInput input) {
        Shop shop = sellers.requireShop(actor);
        Order order = lockOrderOf(shopOrderId);
        ShopOrder part = owned(shop, shopOrderId);
        Shipment shipment = shipment(shopOrderId);
        if (shipment == null || part.getStatus() != ShopOrderStatus.SHIPPING) throw conflict("Đơn không ở trạng thái đang giao.");
        ShipmentTracking event = new ShipmentTracking();
        event.setShipment(shipment);
        event.setStatus(shipment.getStatus());
        event.setLocation(blankToNull(input.location()));
        event.setDescription(input.description().strip());
        event.setEventAt(LocalDateTime.now()); // Same clock as the history timestamps.
        em.persist(event);
        notifier.notify(order.getUser().getId(), "SHIPPING", "Vận chuyển " + part.getShopOrderCode(),
                event.getDescription(), "/account/orders/" + order.getId());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<Carrier> carriers() {
        return em.createQuery("select p.code, p.name"
                + " from ShippingProvider p where p.status = 'ACTIVE' order by p.name", Carrier.class).getResultList();
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Results<SellerOrder> sellerOrders(Long actor, ShopOrderStatus status, int page) {
        Shop shop = sellers.requireShop(actor);
        var request = org.springframework.data.domain.PageRequest.of(page, 10);
        var rows = status == null ? shopOrders.findByShop_IdOrderByCreatedAtDescIdDesc(shop.getId(), request)
                : shopOrders.findByShop_IdAndStatus(shop.getId(), status,
                        request.withSort(org.springframework.data.domain.Sort.Direction.DESC, "createdAt", "id"));
        var result = rows.stream().map(s -> {
            Order o = s.getOrder();
            Shipment shipment = shipment(s.getId());
            var lines = em.createQuery("select i from OrderItem i where i.shopOrder.id = :id order by i.id", OrderItem.class)
                    .setParameter("id", s.getId()).getResultList().stream()
                    .map(i -> new SellerItem(i.getProductName(), i.getVariantName(), i.getSku(), i.getQuantity(),
                            i.getTotalPrice())).toList();
            String address = Stream.of(o.getAddressDetail(), o.getWard(), o.getDistrict(), o.getProvince())
                    .filter(Objects::nonNull).collect(joining(", "));
            return new SellerOrder(s.getId(), s.getShopOrderCode(), s.getStatus(), o.getPaymentMethod(),
                    o.getPaymentStatus(), s.getTotalAmount(), s.getCreatedAt(), o.getReceiverName(),
                    o.getReceiverPhone(), address, s.getNote(),
                    shipment == null ? null : shipment.getProvider().getName(),
                    shipment == null ? null : shipment.getTrackingNumber(), lines);
        }).toList();
        return new Results<>(result, page, rows.hasNext());
    }

    private Order lockOrderOf(Long shopOrderId) {
        Long orderId = em.createQuery("select s.order.id from ShopOrder s where s.id = :id", Long.class)
                .setParameter("id", shopOrderId).getResultStream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        return orders.lockById(orderId).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private ShopOrder owned(Shop shop, Long shopOrderId) {
        return shopOrders.findById(shopOrderId).filter(s -> s.getShop().getId().equals(shop.getId()))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private Shipment shipment(Long shopOrderId) {
        return em.createQuery("select s from Shipment s where s.shopOrder.id = :id", Shipment.class)
                .setParameter("id", shopOrderId).getResultStream().findFirst().orElse(null);
    }

    private void ship(ShopOrder part, Advance input) {
        String carrier = blankToNull(input.carrier()), number = blankToNull(input.trackingNumber());
        if (carrier == null || number == null) {
            throw new ResponseStatusException(BAD_REQUEST, "Cần chọn đơn vị vận chuyển và nhập mã vận đơn.");
        }
        ShippingProvider provider = em.createQuery(
                        "select p from ShippingProvider p where p.code = :code and p.status = 'ACTIVE'", ShippingProvider.class)
                .setParameter("code", carrier).getResultStream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(BAD_REQUEST, "Đơn vị vận chuyển không hợp lệ."));
        Shipment shipment = new Shipment();
        shipment.setShopOrder(part);
        shipment.setProvider(provider);
        shipment.setTrackingNumber(number);
        shipment.setStatus("SHIPPING");
        shipment.setShippingFee(part.getShippingFee());
        shipment.setShippedAt(TokenService.now());
        em.persist(shipment);
    }

    private void cancelAll(Order order, List<ShopOrder> parts, Long actor, String note, StockReservationStatus release) {
        for (var part : parts) {
            if (part.getStatus() == ShopOrderStatus.CANCELLED) continue;
            settle(part, actor, release);
            move(part, actor, ShopOrderStatus.CANCELLED, note);
            notifier.notify(part.getShop().getOwner().getId(), "ORDER", "Đơn đã hủy " + part.getShopOrderCode(),
                    note, "/seller/orders");
        }
        order.setPaymentStatus("CANCELLED");
        payments.close(order.getId());
    }

    // Consuming removes goods from the warehouse; releasing or expiring only frees the hold.
    private void settle(ShopOrder part, Long actor, StockReservationStatus result) {
        var holds = em.createQuery("select r from StockReservation r where r.orderItem.shopOrder.id = :id"
                        + " and r.status = :held order by r.orderItem.variant.id", StockReservation.class)
                .setParameter("id", part.getId()).setParameter("held", StockReservationStatus.HELD).getResultList();
        for (var hold : holds) {
            ProductVariant v = variants.lockById(hold.getOrderItem().getVariant().getId()).orElseThrow();
            int quantity = hold.getQuantity();
            v.setReservedQuantity(v.getReservedQuantity() - quantity);
            if (result == StockReservationStatus.CONSUMED) {
                InventoryTransaction entry = new InventoryTransaction();
                entry.setVariant(v);
                entry.setOrderItem(hold.getOrderItem());
                entry.setCreatedBy(users.getReferenceById(actor));
                entry.setTransactionType("SALE");
                entry.setStockBefore(v.getStockQuantity());
                entry.setQuantityDelta(-quantity);
                entry.setStockAfter(v.getStockQuantity() - quantity);
                v.setStockQuantity(v.getStockQuantity() - quantity);
                em.persist(entry);
            }
            hold.setStatus(result);
        }
    }

    private void move(ShopOrder part, Long actor, ShopOrderStatus to, String note) {
        ShopOrderStatus from = part.getStatus();
        part.setStatus(to);
        history(part, actor, from, to, note);
    }

    private void history(ShopOrder part, Long actor, ShopOrderStatus from, ShopOrderStatus to, String note) {
        OrderStatusHistory row = new OrderStatusHistory();
        row.setShopOrder(part);
        row.setChangedBy(actor == null ? null : users.getReferenceById(actor));
        row.setOldStatus(from == null ? null : from.name());
        row.setNewStatus(to.name());
        row.setNote(note);
        em.persist(row);
    }

    private static String label(ShopOrderStatus status) {
        return switch (status) {
            case PENDING -> "Chờ xác nhận";
            case CONFIRMED -> "Đã xác nhận";
            case PROCESSING -> "Đang chuẩn bị";
            case SHIPPING -> "Đang giao";
            case DELIVERED -> "Đã giao";
            case COMPLETED -> "Hoàn thành";
            case CANCELLED -> "Đã hủy";
            case RETURNED -> "Đã trả hàng";
        };
    }

    // Short and alphanumeric so it survives as bank transfer content.
    private static String code(Long actor, String requestId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((actor + ":" + requestId).getBytes(StandardCharsets.UTF_8));
            return "UTE" + HexFormat.of().withUpperCase().formatHex(hash, 0, 8);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Placed placed(Order o) {
        return new Placed(o.getId(), o.getOrderCode(), o.getTotalAmount(), o.getPaymentMethod());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(CONFLICT, message);
    }
}
