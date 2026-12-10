package com.alfha.discord_clone.message;

import jakarta.validation.Valid;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;

import java.security.Principal;

@Controller
public class MessageSocketController {

    private final MessageService messageService;

    public MessageSocketController(MessageService messageService) {
        this.messageService = messageService;
    }

    @MessageMapping("/servers/{serverId}/channels/{channelId}/messages")
    public void sendMessage(@DestinationVariable Long serverId, @DestinationVariable Long channelId,
                            @Valid CreateMessageRequest request, Principal principal) {
        // STOMP handlers run on messaging threads, so provide the authenticated user to the service.
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication((Authentication) principal);
        SecurityContextHolder.setContext(context);
        try {
            messageService.createMessage(serverId, channelId, request);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
