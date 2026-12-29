package com.ute.utecommerce.service;

import com.ute.utecommerce.constant.PaymentStatus;
import com.ute.utecommerce.constant.ShopOrderStatus;
import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.entity.*;
import com.ute.utecommerce.repository.*;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import static org.springframework.http.HttpStatus.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PaymentService {
    static final int QR_MINUTES = 15;
    private final EntityManager em;
    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final ShopOrderRepository shopOrders;
    private final Notifier notifier;
    private final String bankId;
    private final String accountNumber;
    private final String accountName;

    public PaymentService(EntityManager em, OrderRepository orders, PaymentRepository payments,
                          ShopOrderRepository shopOrders, Notifier notifier,
                          @Value("${payment.qr.bank-id:}") String bankId,
                          @Value("${payment.qr.account-number:}") String accountNumber,
                          @Value("${payment.qr.account-name:}") String accountName) {
        this.em = em;
        this.orders = orders;
        this.payments = payments;
        this.shopOrders = shopOrders;
        this.notifier = notifier;
        this.bankId = bankId.strip();
        this.accountNumber = accountNumber.strip();
        this.accountName = accountName.strip();
    }

    public void requireQrConfigured() {
        if (bankId.isEmpty() || accountNumber.isEmpty()) {
            throw new ResponseStatusException(CONFLICT, "Cửa hàng chưa cấu hình tài khoản nhận chuyển khoản.");
        }
    }

    public void open(Order order) {
        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setTransactionCode(order.getOrderCode() + "P");
        payment.setMethod(order.getPaymentMethod());
        payment.setAmount(order.getTotalAmount());
        payments.save(payment);
        if (order.getPaymentMethod().equals("QR")) {
            PaymentSession session = new PaymentSession();
            session.setPayment(payment);
            session.setSessionCode(order.getOrderCode() + "Q");
            session.setCheckoutUrl(qrUrl(order));
            session.setExpiresAt(TokenService.now().plusMinutes(QR_MINUTES));
            em.persist(session);
        }
    }

    public void close(Long orderId) {
        for (var p : payments.findByOrder_IdAndStatus(orderId, PaymentStatus.PENDING)) {
            p.setStatus(PaymentStatus.CANCELLED);
            sessions(p.getId()).forEach(s -> s.setStatus("CANCELLED"));
        }
    }

    // COD counts as paid once every parcel that was not cancelled has been delivered.
    public void collectOnDelivery(Order order, List<ShopOrder> parts) {
        if (!order.getPaymentMethod().equals("COD") || !order.getPaymentStatus().equals("PENDING")) return;
        var live = parts.stream().filter(s -> s.getStatus() != ShopOrderStatus.CANCELLED).toList();
        if (live.isEmpty()) {
            order.setPaymentStatus("CANCELLED");
            close(order.getId());
            return;
        }
        if (live.stream().anyMatch(s -> s.getStatus() != ShopOrderStatus.DELIVERED
                && s.getStatus() != ShopOrderStatus.COMPLETED)) return;
        BigDecimal collected = live.stream().map(ShopOrder::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        order.setPaymentStatus("PAID");
        for (var p : payments.findByOrder_IdAndStatus(order.getId(), PaymentStatus.PENDING)) {
            p.setAmount(collected);
            p.setStatus(PaymentStatus.SUCCESS);
            p.setPaidAt(TokenService.now());
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public PaymentView view(Long actor, Long orderId) {
        Order order = orders.findByIdAndUser_Id(orderId, actor).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        boolean due = order.getPaymentMethod().equals("QR") && order.getPaymentStatus().equals("PENDING");
        var session = due ? session(orderId) : null;
        long left = session == null ? 0 : Duration.between(TokenService.now(), session.getExpiresAt()).toSeconds();
        // report() pushes the deadline far past the payment window, which marks the order as reported.
        boolean reported = left > QR_MINUTES * 60;
        return new PaymentView(orderId, order.getOrderCode(), order.getPaymentMethod(), order.getPaymentStatus(),
                order.getTotalAmount(), due ? qrUrl(order) : null, due ? bankId : null, due ? accountNumber : null,
                due ? accountName : null, due ? order.getOrderCode() : null, Math.max(0, left), reported);
    }

    // The customer says the money was sent: stop the 15-minute clock while an administrator checks.
    public void report(Long actor, Long orderId) {
        Order order = orders.lockById(orderId).filter(o -> o.getUser().getId().equals(actor))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        var session = session(orderId);
        if (!order.getPaymentStatus().equals("PENDING") || session == null
                || session.getExpiresAt().isBefore(TokenService.now())) {
            throw new ResponseStatusException(CONFLICT, "Đơn đã hết hạn hoặc không còn chờ thanh toán.");
        }
        session.setExpiresAt(TokenService.now().plusDays(2));
        hold(orderId, 1);
    }

    private PaymentSession session(Long orderId) {
        return payments.findByOrder_IdOrderByCreatedAtDescIdDesc(orderId).stream()
                .flatMap(p -> sessions(p.getId()).stream()).findFirst().orElse(null);
    }

    private void hold(Long orderId, int days) {
        em.createQuery("select r from StockReservation r where r.orderItem.shopOrder.order.id = :id",
                StockReservation.class).setParameter("id", orderId).getResultList()
                .forEach(r -> r.setExpiresAt(TokenService.now().plusDays(days)));
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<PendingPayment> pending() {
        return em.createQuery("select o.id, o.orderCode,"
                + " o.totalAmount, o.createdAt from Order o where o.paymentMethod = 'QR'"
                + " and o.paymentStatus = 'PENDING' order by o.createdAt", PendingPayment.class)
                .setMaxResults(100).getResultList();
    }

    // The administrator checks the bank statement, then records the bank's reference, which must be unused.
    public void confirm(Long orderId, String reference) {
        Order order = orders.lockById(orderId).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (!order.getPaymentMethod().equals("QR") || !order.getPaymentStatus().equals("PENDING")) {
            throw new ResponseStatusException(CONFLICT, "Đơn không chờ xác nhận chuyển khoản.");
        }
        String ref = reference.strip();
        if (payments.findByProviderAndProviderTransactionId("BANK", ref).isPresent()) {
            throw new ResponseStatusException(CONFLICT, "Mã giao dịch ngân hàng này đã được dùng.");
        }
        var pending = payments.findByOrder_IdAndStatus(orderId, PaymentStatus.PENDING);
        if (pending.isEmpty()) throw new ResponseStatusException(CONFLICT, "Không có giao dịch chờ.");
        Payment payment = pending.getFirst();
        payment.setProvider("BANK");
        payment.setProviderTransactionId(ref);
        payment.setStatus(PaymentStatus.SUCCESS);
        payment.setPaidAt(TokenService.now());
        sessions(payment.getId()).forEach(s -> s.setStatus("SUCCESS"));
        order.setPaymentStatus("PAID");
        // Paid orders must no longer expire.
        hold(orderId, 365);
        notifier.notify(order.getUser().getId(), "PAYMENT", "Đã nhận thanh toán",
                "Đơn " + order.getOrderCode() + " đã được xác nhận.", "/account/orders/" + orderId);
        for (var part : shopOrders.findByOrder_IdOrderByIdAsc(orderId)) {
            notifier.notify(part.getShop().getOwner().getId(), "PAYMENT", "Đơn đã thanh toán " + part.getShopOrderCode(),
                    "Bạn có thể xác nhận đơn.", "/seller/orders");
        }
    }

    private List<PaymentSession> sessions(Long paymentId) {
        return em.createQuery("select s from PaymentSession s where s.payment.id = :id", PaymentSession.class)
                .setParameter("id", paymentId).getResultList();
    }

    private String qrUrl(Order order) {
        return UriComponentsBuilder.fromUriString("https://img.vietqr.io")
                .pathSegment("image", bankId + "-" + accountNumber + "-compact2.png")
                .queryParam("amount", "{amount}").queryParam("addInfo", "{info}").queryParam("accountName", "{name}")
                .encode().buildAndExpand(order.getTotalAmount().setScale(0, RoundingMode.UP).toPlainString(),
                        order.getOrderCode(), accountName).toUriString();
    }
}
