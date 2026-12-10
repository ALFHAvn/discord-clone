package com.alfha.discord_clone.server;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ServerRepository extends JpaRepository<Server, Long> {
    boolean existsByOwnerId(Long ownerId);

    @Query("select member.server from ServerMember member where member.user.id = :userId order by member.server.id")
    List<Server> findJoinedServers(@Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Server> findForUpdateById(Long id);
}
