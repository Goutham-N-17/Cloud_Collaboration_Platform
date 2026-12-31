package com.collab.call;

import com.collab.common.ApiException;
import com.collab.common.CollabProperties;
import com.collab.notification.RealtimeHub;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The WebSocket at /ws. The server sends NOTIFICATION, CALL_INCOMING, CALL_STATE and forwarded
 * signals; clients send PING, CONNECTION_STATE, SDP_OFFER, SDP_ANSWER and ICE_CANDIDATE.
 */
@Configuration
@EnableWebSocket
public class SignalingSocket implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(SignalingSocket.class);
    private static final int MAX_MESSAGE = 64 * 1024;

    private final SignalingTickets tickets;
    private final RealtimeHub realtime;
    private final CallService calls;
    private final ObjectMapper json;
    private final String origin;

    public SignalingSocket(SignalingTickets tickets, RealtimeHub realtime, CallService calls, ObjectMapper json, CollabProperties properties) {
        this.tickets = tickets;
        this.realtime = realtime;
        this.calls = calls;
        this.json = json;
        this.origin = properties.publicUrl().toString();
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new Handler(), "/ws").addInterceptors(new TicketCheck()).setAllowedOrigins(origin);
    }

    private class TicketCheck implements HandshakeInterceptor {
        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) {
            String ticket = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
            Optional<UUID> user = ticket == null ? Optional.empty() : tickets.redeem(ticket);
            user.ifPresentOrElse(id -> attributes.put("user", id), () -> response.setStatusCode(HttpStatus.UNAUTHORIZED));
            return user.isPresent();
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) { }
    }

    private class Handler extends TextWebSocketHandler {
        @Override
        public void afterConnectionEstablished(WebSocketSession raw) {
            raw.setTextMessageSizeLimit(MAX_MESSAGE);
            // Several threads may send at once; a tab that reads too slowly is disconnected.
            WebSocketSession session = new ConcurrentWebSocketSessionDecorator(raw, 5000, 512 * 1024);
            raw.getAttributes().put("session", session);
            raw.getAttributes().put("opened", System.currentTimeMillis());
            realtime.connected(user(raw), session);
        }

        @Override
        public void afterConnectionClosed(WebSocketSession raw, CloseStatus status) {
            if (raw.getAttributes().get("session") instanceof WebSocketSession session) {
                realtime.disconnected(user(raw), session);
            }
        }

        @Override
        protected void handleTextMessage(WebSocketSession raw, TextMessage text) throws IOException {
            // Reconnecting needs a new ticket and therefore a valid login; an old socket cannot outlive it for long.
            if (System.currentTimeMillis() - (long) raw.getAttributes().get("opened") > 3_600_000) {
                raw.close(CloseStatus.SERVICE_RESTARTED);
                return;
            }
            UUID user = user(raw);
            WebSocketSession session = (WebSocketSession) raw.getAttributes().get("session");
            String eventId = "";
            try {
                JsonNode m = json.readTree(text.getPayload());
                eventId = m.path("eventId").asText("");
                String type = m.path("type").asText();
                if (type.equals("PING")) {
                    realtime.alive(user, raw.getId());
                    session.sendMessage(new TextMessage("{\"v\":1,\"type\":\"PONG\"}"));
                    return;
                }
                if (m.path("v").asInt() != 1 || eventId.isBlank() || eventId.length() > 64) {
                    throw ApiException.badRequest("INVALID_MESSAGE", "The message is not valid");
                }
                UUID call = UUID.fromString(m.path("callId").asText());
                switch (type) {
                    case "CONNECTION_STATE" -> calls.connectionChanged(user, call, m.path("payload").path("connected").asBoolean());
                    case "SDP_OFFER", "SDP_ANSWER", "ICE_CANDIDATE" -> calls.relay(user, call, type,
                            Map.of("callId", call, "eventId", eventId, "negotiation", m.path("negotiation").asInt(), "data", m.path("payload")));
                    default -> throw ApiException.badRequest("INVALID_MESSAGE", "Unknown message type");
                }
            } catch (ApiException e) {
                error(session, eventId, e.code());
            } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e) {
                error(session, eventId, "INVALID_MESSAGE");
            } catch (RuntimeException e) {
                log.error("Signal could not be handled", e);
                error(session, eventId, "INTERNAL_ERROR");
            }
        }

        private void error(WebSocketSession session, String eventId, String code) throws IOException {
            session.sendMessage(new TextMessage(json.writeValueAsString(Map.of("v", 1, "type", "ERROR", "payload", Map.of("eventId", eventId, "code", code)))));
        }

        private static UUID user(WebSocketSession session) {
            return (UUID) session.getAttributes().get("user");
        }
    }
}
