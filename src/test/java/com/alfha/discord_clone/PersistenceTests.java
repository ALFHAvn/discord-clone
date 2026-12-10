package com.alfha.discord_clone;

import com.alfha.discord_clone.channel.Channel;
import com.alfha.discord_clone.channel.ChannelType;
import com.alfha.discord_clone.message.Message;
import com.alfha.discord_clone.server.Server;
import com.alfha.discord_clone.server.ServerMember;
import com.alfha.discord_clone.user.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class PersistenceTests extends PostgresIntegrationTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void reloadsMessageRelationshipsAndTimestampFromPostgres() {
        User author = persistUser();
        Server server = new Server("Study Group", author);
        entityManager.persist(server);
        entityManager.persist(new ServerMember(server, author));
        Channel channel = new Channel(server, "general", ChannelType.TEXT);
        entityManager.persist(channel);
        Instant createdAt = Instant.parse("2026-01-01T12:00:00.123456Z");
        Message message = new Message(channel, author, "Persistent message", createdAt);
        entityManager.persist(message);
        entityManager.flush();
        entityManager.clear();

        Message saved = entityManager.find(Message.class, message.getId());
        assertThat(saved.getContent()).isEqualTo("Persistent message");
        assertThat(saved.getCreatedAt()).isEqualTo(createdAt);
        assertThat(saved.getAuthor().getId()).isEqualTo(author.getId());
        assertThat(saved.getChannel().getType()).isEqualTo(ChannelType.TEXT);
        assertThat(saved.getChannel().getServer().getOwner().getId()).isEqualTo(author.getId());
    }

    @Test
    void rejectsDuplicateUsernamesInTheDatabase() {
        persistUser();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into users (username, email, password) values (?, ?, ?)",
                "test-user", "different@example.test", "dummy-hash"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().satisfies(cause -> assertThat(((SQLException) cause).getSQLState()).isEqualTo("23505"));
    }

    @Test
    void rejectsDuplicateEmailsInTheDatabase() {
        persistUser();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into users (username, email, password) values (?, ?, ?)",
                "different-user", "test-user@example.test", "dummy-hash"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().satisfies(cause -> assertThat(((SQLException) cause).getSQLState()).isEqualTo("23505"));
    }

    @Test
    void rejectsDuplicateServerMembershipsInTheDatabase() {
        User user = persistUser();
        Server server = new Server("Study Group", user);
        entityManager.persist(server);
        entityManager.persist(new ServerMember(server, user));
        entityManager.flush();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into server_members (server_id, user_id) values (?, ?)", server.getId(), user.getId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().satisfies(cause -> assertThat(((SQLException) cause).getSQLState()).isEqualTo("23505"));
    }

    @Test
    void rejectsMessagesThatReferenceAMissingChannel() {
        User author = persistUser();

        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into messages (channel_id, author_id, content, created_at) values (?, ?, ?, current_timestamp)",
                Long.MAX_VALUE, author.getId(), "Missing channel"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().satisfies(cause -> assertThat(((SQLException) cause).getSQLState()).isEqualTo("23503"));
    }

    private User persistUser() {
        User user = new User("test-user", "test-user@example.test", "dummy-hash");
        entityManager.persist(user);
        entityManager.flush();
        return user;
    }
}
