package com.ute.utecommerce.controller;

import com.ute.utecommerce.dto.Shopping.*;
import com.ute.utecommerce.service.ChatService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/chat")
public class ChatController {
    private final ChatService chat;

    @GetMapping
    List<ChatThread> threads(@AuthenticationPrincipal Long actor) {
        return chat.threads(actor);
    }

    @PostMapping
    ChatThread start(@AuthenticationPrincipal Long actor, @Valid @RequestBody ChatStart input) {
        return chat.start(actor, input.productId());
    }

    @GetMapping("/{id}/messages")
    List<ChatLine> messages(@AuthenticationPrincipal Long actor, @PathVariable Long id) {
        return chat.messages(actor, id);
    }

    @PostMapping("/{id}/messages")
    ChatLine send(@AuthenticationPrincipal Long actor, @PathVariable Long id, @Valid @RequestBody MessageInput input) {
        return chat.send(actor, id, input.content());
    }
}
