package com.alfha.discord_clone.message;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class MessageBroadcastListener {

    private final SimpMessagingTemplate messagingTemplate;

    public MessageBroadcastListener(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void broadcast(MessageCreated event) {
        String destination = "/topic/servers/" + event.serverId()
                + "/channels/" + event.message().channelId() + "/messages";
        messagingTemplate.convertAndSend(destination, event.message());
    }
}
