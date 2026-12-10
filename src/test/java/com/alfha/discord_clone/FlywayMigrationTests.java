package com.alfha.discord_clone;

import com.alfha.discord_clone.channel.Channel;
import com.alfha.discord_clone.channel.ChannelType;
import com.alfha.discord_clone.message.Message;
import com.alfha.discord_clone.server.Server;
import com.alfha.discord_clone.server.ServerMember;
import com.alfha.discord_clone.server.ServerRole;
import com.alfha.discord_clone.user.User;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class FlywayMigrationTests {

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void migratesAFreshSchemaOnceAndPassesHibernateValidation() {
        Flyway flyway = configureFlyway("fresh_schema", false);

        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("2");
        try (SessionFactory ignored = configureHibernate("fresh_schema", "validate")) {
            assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        }
    }

    @Test
    void baselinesAnExistingHibernateSchemaAndPreservesItsData() throws Exception {
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA existing_schema");
        }
        Long messageId;
        try (SessionFactory factory = configureHibernate("existing_schema", "create");
             var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            User user = new User("existing-user", "existing@example.test", "dummy-hash");
            session.persist(user);
            Server server = new Server("Existing Group", user);
            session.persist(server);
            session.persist(new ServerMember(server, user));
            Channel channel = new Channel(server, "general", ChannelType.TEXT);
            session.persist(channel);
            Message message = new Message(channel, user, "Existing history", Instant.parse("2026-01-01T12:00:00Z"));
            session.persist(message);
            transaction.commit();
            messageId = message.getId();
        }

        // Reproduce the schema used before roles were introduced.
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE existing_schema.server_members DROP COLUMN role");
        }

        Flyway defaultFlyway = configureFlyway("existing_schema", false);
        assertThatThrownBy(defaultFlyway::migrate)
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("non-empty schema");

        Flyway baseline = configureFlyway("existing_schema", true);
        assertThat(baseline.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(baseline.info().current().getVersion().getVersion()).isEqualTo("2");
        assertThat(defaultFlyway.migrate().migrationsExecuted).isZero();

        try (SessionFactory factory = configureHibernate("existing_schema", "validate");
             var session = factory.openSession()) {
            Message message = session.find(Message.class, messageId);
            assertThat(message.getContent()).isEqualTo("Existing history");
            assertThat(message.getAuthor().getUsername()).isEqualTo("existing-user");
            assertThat(message.getChannel().getServer().getName()).isEqualTo("Existing Group");
            assertThat(session.createSelectionQuery("from ServerMember", ServerMember.class).getSingleResult().getRole())
                    .isEqualTo(ServerRole.MEMBER);
        }
    }

    private Flyway configureFlyway(String schema, boolean baselineOnMigrate) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema)
                .defaultSchema(schema)
                .baselineVersion("1")
                .baselineOnMigrate(baselineOnMigrate)
                .load();
    }

    private SessionFactory configureHibernate(String schema, String ddlMode) {
        return new Configuration()
                .addAnnotatedClass(User.class)
                .addAnnotatedClass(Server.class)
                .addAnnotatedClass(ServerMember.class)
                .addAnnotatedClass(Channel.class)
                .addAnnotatedClass(Message.class)
                .setProperty("jakarta.persistence.jdbc.url", POSTGRES.getJdbcUrl())
                .setProperty("jakarta.persistence.jdbc.user", POSTGRES.getUsername())
                .setProperty("jakarta.persistence.jdbc.password", POSTGRES.getPassword())
                .setProperty("hibernate.default_schema", schema)
                .setProperty("hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl")
                .setProperty("hibernate.hbm2ddl.auto", ddlMode)
                .buildSessionFactory();
    }
}
