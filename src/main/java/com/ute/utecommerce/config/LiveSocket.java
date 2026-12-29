package com.ute.utecommerce.config;

import com.ute.utecommerce.service.Notifier.Push;
import com.ute.utecommerce.service.TokenService;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

/**
 * Server-to-browser push at /ws. The first client frame is the access token, so it never appears in a URL.
 * Same-origin is enforced by Spring's default. Sending messages goes through the REST API.
 * Sessions are held in memory, which assumes a single application instance.
 */
@Component
@RequiredArgsConstructor
public class LiveSocket extends TextWebSocketHandler {
    private record Client(Long userId, String token, WebSocketSession session) {}

    private final TokenService tokens;
    private final ObjectMapper json;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        if (clients.containsKey(session.getId())) return;
        var auth = tokens.authenticate(message.getPayload());
        if (auth == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        clients.put(session.getId(), new Client((Long) auth.getPrincipal(), message.getPayload(),
                new ConcurrentWebSocketSessionDecorator(session, 5000, 65536)));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    @Async
    @TransactionalEventListener
    public void push(Push push) {
        for (var client : clients.values()) {
            if (!client.userId().equals(push.userId())) continue;
            try {
                if (tokens.authenticate(client.token()) == null) { // Logged out, locked or expired.
                    client.session().close(CloseStatus.POLICY_VIOLATION);
                } else {
                    client.session().sendMessage(new TextMessage(
                            json.writeValueAsString(Map.of("type", push.type(), "data", push.data()))));
                }
            } catch (IOException | RuntimeException ex) {
                clients.remove(client.session().getId());
            }
        }
    }
}
