package com.alfha.discord_clone.auth;

import com.alfha.discord_clone.message.MessageNotFoundException;
import com.alfha.discord_clone.message.MessageRepository;
import com.alfha.discord_clone.server.ServerMemberRepository;
import com.alfha.discord_clone.server.ServerNotFoundException;
import com.alfha.discord_clone.server.ServerRepository;
import com.alfha.discord_clone.server.ServerRole;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component("accessRules")
public class AccessRules {

    private final ServerRepository serverRepository;
    private final ServerMemberRepository memberRepository;
    private final MessageRepository messageRepository;

    public AccessRules(ServerRepository serverRepository, ServerMemberRepository memberRepository,
                       MessageRepository messageRepository) {
        this.serverRepository = serverRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
    }

    public static Long currentUserId() {
        return Long.valueOf(SecurityContextHolder.getContext().getAuthentication().getName());
    }

    public boolean isSelf(Long userId) {
        return currentUserId().equals(userId);
    }

    public boolean isOwner(Long serverId) {
        return serverRepository.findById(serverId)
                .orElseThrow(() -> new ServerNotFoundException(serverId))
                .getOwner().getId().equals(currentUserId());
    }

    public boolean isMember(Long serverId) {
        if (!serverRepository.existsById(serverId)) {
            throw new ServerNotFoundException(serverId);
        }
        return memberRepository.existsByServerIdAndUserId(serverId, currentUserId());
    }

    public boolean canModerate(Long serverId) {
        return isOwner(serverId)
                || memberRepository.existsByServerIdAndUserIdAndRole(serverId, currentUserId(), ServerRole.MODERATOR);
    }

    public boolean isMessageAuthor(Long serverId, Long channelId, Long messageId) {
        if (!isMember(serverId)) {
            return false;
        }
        return messageRepository.findByIdAndChannelIdAndChannelServerId(messageId, channelId, serverId)
                .orElseThrow(() -> new MessageNotFoundException(channelId, messageId))
                .getAuthor().getId().equals(currentUserId());
    }
}
