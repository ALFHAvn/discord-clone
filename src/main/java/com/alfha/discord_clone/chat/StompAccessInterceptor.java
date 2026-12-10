package com.alfha.discord_clone.chat;

import com.alfha.discord_clone.channel.ChannelRepository;
import com.alfha.discord_clone.server.ServerMemberRepository;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class StompAccessInterceptor implements ChannelInterceptor {

    private static final Pattern MESSAGE_DESTINATION = Pattern.compile(
            "/(app|topic)/servers/([1-9][0-9]*)/channels/([1-9][0-9]*)/messages");

    private final JwtDecoder jwtDecoder;
    private final ServerMemberRepository memberRepository;
    private final ChannelRepository channelRepository;
    private final Map<String, String> sessionTokens = new ConcurrentHashMap<>();

    public StompAccessInterceptor(JwtDecoder jwtDecoder, ServerMemberRepository memberRepository,
                                  ChannelRepository channelRepository) {
        this.jwtDecoder = jwtDecoder;
        this.memberRepository = memberRepository;
        this.channelRepository = channelRepository;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (headers == null || headers.getCommand() == null) {
            return message;
        }
        StompCommand command = headers.getCommand();
        if (command == StompCommand.CONNECT) {
            String authorization = headers.getFirstNativeHeader("Authorization");
            if (authorization == null || !authorization.startsWith("Bearer ")) {
                throw new AccessDeniedException("A bearer token is required.");
            }
            String token = authorization.substring(7);
            Jwt jwt = jwtDecoder.decode(token);
            headers.setUser(new JwtAuthenticationToken(jwt));
            sessionTokens.put(headers.getSessionId(), token);
            return message;
        }
        if (command == StompCommand.SEND || command == StompCommand.SUBSCRIBE) {
            String prefix = command == StompCommand.SEND ? "app" : "topic";
            if (!canAccess(headers.getSessionId(), headers.getDestination(), prefix)) {
                throw new AccessDeniedException("Channel access denied.");
            }
        } else if (command != StompCommand.DISCONNECT && command != StompCommand.UNSUBSCRIBE) {
            throw new AccessDeniedException("Unsupported STOMP command.");
        }
        return message;
    }

    public Message<?> authorizeDelivery(Message<?> message) {
        StompHeaderAccessor headers = StompHeaderAccessor.wrap(message);
        if (headers.getMessageType() == SimpMessageType.MESSAGE
                && !canAccess(headers.getSessionId(), headers.getDestination(), "topic")) {
            return null;
        }
        return message;
    }

    private boolean canAccess(String sessionId, String destination, String prefix) {
        String token = sessionTokens.get(sessionId);
        if (token == null || destination == null) {
            return false;
        }
        Matcher path = MESSAGE_DESTINATION.matcher(destination);
        if (!path.matches() || !prefix.equals(path.group(1))) {
            return false;
        }
        try {
            Jwt jwt = jwtDecoder.decode(token);
            long serverId = Long.parseLong(path.group(2));
            long channelId = Long.parseLong(path.group(3));
            long userId = Long.parseLong(jwt.getSubject());
            return memberRepository.existsByServerIdAndUserId(serverId, userId)
                    && channelRepository.existsByIdAndServerId(channelId, serverId);
        } catch (JwtException | NumberFormatException exception) {
            return false;
        }
    }

    @EventListener
    public void removeSession(SessionDisconnectEvent event) {
        sessionTokens.remove(event.getSessionId());
    }
}
