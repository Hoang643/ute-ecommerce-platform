package com.ute.utecommerce.service;

import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.entity.*;
import com.ute.utecommerce.repository.*;
import jakarta.persistence.EntityManager;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ChatService {
    private final EntityManager em;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;
    private final MessageRepository messages;
    private final UserRepository users;
    private final Notifier notifier;

    @Transactional
    public ChatThread start(Long actor, Long productId) {
        User customer = users.findLockedById(actor).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        Product product = em.find(Product.class, productId);
        if (product == null || product.getDeletedAt() != null) throw new ResponseStatusException(NOT_FOUND);
        Shop shop = product.getShop();
        if (shop.getOwner().getId().equals(actor)) {
            throw new ResponseStatusException(CONFLICT, "Đây là cửa hàng của bạn.");
        }
        Conversation conversation = conversations.findByShop_IdAndCustomer_Id(shop.getId(), actor).orElseGet(() -> {
            Conversation created = new Conversation();
            created.setShop(shop);
            created.setCustomer(customer);
            conversations.save(created);
            join(created, customer);
            join(created, shop.getOwner());
            return created;
        });
        return thread(conversation, actor);
    }

    public List<ChatThread> threads(Long actor) {
        return em.createQuery("select c from ConversationMember m join m.conversation c where m.user.id = :actor"
                        + " order by c.updatedAt desc, c.id desc", Conversation.class)
                .setParameter("actor", actor).setMaxResults(100).getResultList().stream()
                .map(c -> thread(c, actor)).toList();
    }

    // Returns the newest 50 messages in reading order.
    public List<ChatLine> messages(Long actor, Long id) {
        requireMember(id, actor);
        return messages.findByConversationIdOrderByCreatedAtDescIdDesc(id, PageRequest.of(0, 50)).stream()
                .map(m -> new ChatLine(m.getId(), id, m.getSender().getFullName(), m.getSender().getId().equals(actor),
                        m.getContent(), m.getCreatedAt()))
                .toList().reversed();
    }

    @Transactional
    public ChatLine send(Long actor, Long id, String content) {
        ConversationMember membership = requireMember(id, actor);
        Conversation conversation = membership.getConversation();
        User sender = membership.getUser();
        Message message = new Message();
        message.setSenderMembership(membership);
        message.setConversation(conversation);
        message.setSender(sender);
        message.setContent(content.strip());
        messages.saveAndFlush(message);
        conversation.setUpdatedAt(TokenService.now());
        for (var other : members.findByConversation_Id(id)) {
            Long recipient = other.getUser().getId();
            notifier.push(recipient, "message", new ChatLine(message.getId(), id, sender.getFullName(),
                    recipient.equals(actor), message.getContent(), message.getCreatedAt()));
        }
        return new ChatLine(message.getId(), id, sender.getFullName(), true, message.getContent(),
                message.getCreatedAt());
    }

    private ConversationMember requireMember(Long conversationId, Long actor) {
        ConversationMember member = em.find(ConversationMember.class, new ConversationMemberId(conversationId, actor));
        if (member == null) throw new ResponseStatusException(NOT_FOUND);
        return member;
    }

    private void join(Conversation conversation, User user) {
        ConversationMember member = new ConversationMember();
        member.setConversation(conversation);
        member.setUser(user);
        em.persist(member);
    }

    private static ChatThread thread(Conversation c, Long actor) {
        boolean customer = c.getCustomer().getId().equals(actor);
        return new ChatThread(c.getId(), customer ? c.getShop().getName() : c.getCustomer().getFullName(), c.getUpdatedAt());
    }
}
