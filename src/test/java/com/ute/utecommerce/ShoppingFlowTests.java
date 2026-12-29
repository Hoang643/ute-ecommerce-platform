package com.ute.utecommerce;

import com.ute.utecommerce.constant.*;
import com.ute.utecommerce.entity.*;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ShoppingFlowTests {
    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired ObjectMapper json;
    private User buyer;
    private User seller;
    private User stranger;
    private Product product;
    private ProductVariant variant;

    @BeforeEach
    void setUp() {
        buyer = account("buyer");
        seller = account("seller");
        stranger = account("stranger");
        Shop shop = new Shop();
        shop.setOwner(seller);
        shop.setName("Audio");
        shop.setSlug("audio-flow");
        shop.setStatus(ShopStatus.ACTIVE);
        em.persist(shop);
        Category category = new Category();
        category.setName("Audio");
        category.setSlug("audio-flow");
        em.persist(category);
        product = new Product();
        product.setShop(shop);
        product.setCategory(category);
        product.setName("Tai nghe");
        product.setSlug("tai-nghe-flow");
        product.setStatus(ProductStatus.ACTIVE);
        product.setApprovalStatus(ApprovalStatus.APPROVED);
        em.persist(product);
        variant = new ProductVariant();
        variant.setProduct(product);
        variant.setSku("FLOW-1");
        variant.setPrice(new BigDecimal("100000"));
        variant.setStockQuantity(5);
        em.persist(variant);
        ShippingProvider provider = new ShippingProvider();
        provider.setCode("GHN");
        provider.setName("GHN");
        em.persist(provider);
        em.flush();
    }

    private User account(String name) {
        User user = new User();
        user.setEmail(name + "-flow@example.test");
        user.setFullName(name);
        user.setPasswordHash("unused");
        em.persist(user);
        return user;
    }

    private RequestPostProcessor as(User user, String role) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(user.getId(), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private ResultActions call(MockHttpServletRequestBuilder request, User user, String role, String body) throws Exception {
        if (body != null) request.contentType("application/json").content(body);
        return mvc.perform(request.with(as(user, role)));
    }

    private String order(String requestId, String method, int quantity) {
        return """
                {"requestId":"%s","receiverName":"An","receiverPhone":"0901234567","province":"HCM",
                 "ward":"A","addressDetail":"1 B","paymentMethod":"%s","delivery":"standard",
                 "expectedTotal":%d,"items":[{"variantId":%d,"quantity":%d}]}
                """.formatted(requestId, method, 100000 * quantity + 30000, variant.getId(), quantity);
    }

    private long place(String requestId, String method, int quantity) throws Exception {
        var response = call(post("/api/customer/orders"), buyer, "CUSTOMER", order(requestId, method, quantity))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("id").asLong();
    }

    private Long parcel(long orderId) {
        return em.createQuery("select s.id from ShopOrder s where s.order.id = :id", Long.class)
                .setParameter("id", orderId).getSingleResult();
    }

    private ResultActions advance(Long parcel, String body) throws Exception {
        return call(put("/api/seller/orders/" + parcel + "/status"), seller, "SELLER", body);
    }

    private void assertStock(int stock, int reserved) {
        em.flush();
        em.refresh(variant);
        assertEquals(stock, variant.getStockQuantity());
        assertEquals(reserved, variant.getReservedQuantity());
    }

    @Test
    void codOrderIsIdempotentDeliveredPaidAndReviewed() throws Exception {
        long id = place("aaaaaaaaaaaaaaaa", "COD", 2);
        assertEquals(id, place("aaaaaaaaaaaaaaaa", "COD", 2));
        assertStock(5, 2);
        Long parcel = parcel(id);
        advance(parcel, "{\"status\":\"SHIPPING\"}").andExpect(status().isConflict());
        advance(parcel, "{\"status\":\"CONFIRMED\"}").andExpect(status().isNoContent());
        advance(parcel, "{\"status\":\"PROCESSING\"}").andExpect(status().isNoContent());
        advance(parcel, "{\"status\":\"SHIPPING\",\"carrier\":\"GHN\",\"trackingNumber\":\"T1\"}")
                .andExpect(status().isNoContent());
        assertStock(3, 0);
        call(post("/api/customer/orders/" + id + "/cancel"), buyer, "CUSTOMER", null).andExpect(status().isConflict());
        advance(parcel, "{\"status\":\"DELIVERED\"}").andExpect(status().isNoContent());
        call(get("/api/customer/orders/" + id), buyer, "CUSTOMER", null)
                .andExpect(jsonPath("$.paymentStatus").value("PAID"))
                .andExpect(jsonPath("$.shops[0].trackingNumber").value("T1"));
        Long item = em.createQuery("select i.id from OrderItem i where i.shopOrder.id = :id", Long.class)
                .setParameter("id", parcel).getSingleResult();
        String review = "{\"rating\":5,\"comment\":\"Tot\"}";
        call(post("/api/customer/order-items/" + item + "/review"), stranger, "CUSTOMER", review)
                .andExpect(status().isNotFound());
        call(post("/api/customer/order-items/" + item + "/review"), buyer, "CUSTOMER", review)
                .andExpect(status().isCreated());
        call(post("/api/customer/order-items/" + item + "/review"), buyer, "CUSTOMER", review)
                .andExpect(status().isConflict());
        mvc.perform(get("/api/catalog/products/" + product.getId() + "/reviews"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void cancelReleasesStockAndOverbuyingIsRejected() throws Exception {
        call(post("/api/customer/orders"), buyer, "CUSTOMER", order("bbbbbbbbbbbbbbbb", "COD", 6))
                .andExpect(status().isConflict());
        long id = place("cccccccccccccccc", "COD", 5);
        call(post("/api/customer/orders/" + id + "/cancel"), stranger, "CUSTOMER", null).andExpect(status().isNotFound());
        call(post("/api/customer/orders/" + id + "/cancel"), buyer, "CUSTOMER", null).andExpect(status().isNoContent());
        assertStock(5, 0);
    }

    @Test
    void transferMustBeConfirmedBeforeTheSellerActs() throws Exception {
        long id = place("dddddddddddddddd", "QR", 1);
        call(get("/api/customer/orders/" + id + "/payment"), buyer, "CUSTOMER", null)
                .andExpect(jsonPath("$.qrUrl").isNotEmpty()).andExpect(jsonPath("$.amount").value(130000));
        Long parcel = parcel(id);
        advance(parcel, "{\"status\":\"CONFIRMED\"}").andExpect(status().isConflict());
        String reference = "{\"reference\":\"FT123\"}";
        call(post("/api/admin/payments/" + id + "/confirm"), seller, "SELLER", reference)
                .andExpect(status().isForbidden());
        call(post("/api/admin/payments/" + id + "/confirm"), stranger, "ADMIN", reference)
                .andExpect(status().isNoContent());
        call(post("/api/admin/payments/" + id + "/confirm"), stranger, "ADMIN", reference)
                .andExpect(status().isConflict());
        advance(parcel, "{\"status\":\"CONFIRMED\"}").andExpect(status().isNoContent());
    }

    @Test
    void cartAndChatBelongToTheirOwners() throws Exception {
        call(put("/api/customer/cart"), buyer, "CUSTOMER",
                "{\"items\":[{\"variantId\":" + variant.getId() + ",\"quantity\":2}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].quantity").value(2));
        call(get("/api/customer/cart"), stranger, "CUSTOMER", null).andExpect(jsonPath("$").isEmpty());
        var response = call(post("/api/chat"), buyer, "CUSTOMER", "{\"productId\":" + product.getId() + "}")
                .andExpect(status().isOk()).andReturn().getResponse();
        long chat = json.readTree(response.getContentAsByteArray()).get("id").asLong();
        call(post("/api/chat/" + chat + "/messages"), buyer, "CUSTOMER", "{\"content\":\"Con hang khong?\"}")
                .andExpect(status().isOk());
        call(get("/api/chat/" + chat + "/messages"), seller, "SELLER", null)
                .andExpect(jsonPath("$[0].content").value("Con hang khong?"));
        call(get("/api/chat/" + chat + "/messages"), stranger, "CUSTOMER", null).andExpect(status().isNotFound());
    }
}
