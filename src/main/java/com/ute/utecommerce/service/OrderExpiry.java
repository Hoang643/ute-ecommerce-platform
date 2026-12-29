package com.ute.utecommerce.service;

import com.ute.utecommerce.constant.StockReservationStatus;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderExpiry {
    private final EntityManager em;
    private final OrderService orders;

    @Scheduled(fixedDelay = 30_000, initialDelay = 60_000)
    public void releaseUnpaid() {
        var expired = em.createQuery("select distinct r.orderItem.shopOrder.order.id from StockReservation r"
                        + " where r.status = :held and r.expiresAt <= :now", Long.class)
                .setParameter("held", StockReservationStatus.HELD).setParameter("now", TokenService.now())
                .setMaxResults(100).getResultList();
        for (var id : expired) {
            try {
                orders.expire(id);
            } catch (RuntimeException ex) {
                LoggerFactory.getLogger(OrderExpiry.class).warn("Could not expire order {}", id, ex);
            }
        }
    }
}
