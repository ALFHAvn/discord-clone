package com.alfha.discord_clone.chat;

import com.alfha.discord_clone.message.CreateMessageRequest;
import com.alfha.discord_clone.message.MessageRepository;
import com.alfha.discord_clone.message.MessageService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.SimpleMessageConverter;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RealTimeChatTests {

    @LocalServerPort
    private int port;

    @Autowired
    private SimpleBrokerMessageHandler broker;
    @Autowired
    private JwtDecoder jwtDecoder;
    @Autowired
    private MessageService messageService;
    @Autowired
    private MessageRepository messageRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final List<StompSession> sessions = new ArrayList<>();
    private WebSocketStompClient client;
    private String ownerToken;
    private String memberToken;
    private long memberId;
    private long serverId;
    private long channelId;
    private String messagesPath;
    private String topic;

    @DynamicPropertySource
    static void configureJwtSecret(DynamicPropertyRegistry registry) {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        String secret = Base64.getEncoder().encodeToString(key);
        registry.add("discord.auth.jwt-secret", () -> secret);
    }

    @BeforeEach
    void setUp() throws Exception {
        client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new SimpleMessageConverter());
        ownerToken = registerAndLogin();
        memberToken = registerAndLogin();
        memberId = Long.parseLong(jwtDecoder.decode(memberToken).getSubject());
        var server = request("POST", "/api/servers", ownerToken, "{\"name\":\"Realtime Test\"}");
        assertThat(server.statusCode()).isEqualTo(201);
        serverId = id(server.body());
        assertThat(request("POST", "/api/servers/" + serverId + "/members", ownerToken,
                "{\"userId\":" + memberId + "}").statusCode()).isEqualTo(201);
        var channel = request("POST", "/api/servers/" + serverId + "/channels", ownerToken,
                "{\"name\":\"general\",\"type\":\"TEXT\"}");
        assertThat(channel.statusCode()).isEqualTo(201);
        channelId = id(channel.body());
        messagesPath = "/api/servers/" + serverId + "/channels/" + channelId + "/messages";
        topic = "/topic" + messagesPath.substring(4);
    }

    @AfterEach
    void disconnectClients() {
        for (StompSession session : sessions) {
            if (session.isConnected()) {
                session.disconnect();
            }
        }
        client.stop();
        SecurityContextHolder.clearContext();
    }

    @Test
    void deliversCommittedMessagesToTwoClientsAndRecoversHistoryAfterReconnect() throws Exception {
        StompSession owner = connect(ownerToken, new SocketEvents());
        StompSession member = connect(memberToken, new SocketEvents());
        BlockingQueue<String> ownerMessages = subscribe(owner);
        BlockingQueue<String> memberMessages = subscribe(member);
        awaitSubscriptions(2);

        StompHeaders send = new StompHeaders();
        send.setDestination("/app" + messagesPath.substring(4));
        send.setContentType(MediaType.APPLICATION_JSON);
        member.send(send, "{\"content\":\"Hello over STOMP\",\"authorId\":999999}".getBytes(StandardCharsets.UTF_8));
        String firstDelivery = ownerMessages.poll(10, TimeUnit.SECONDS);
        assertThat(firstDelivery).isNotNull();
        assertThat(memberMessages.poll(10, TimeUnit.SECONDS)).isEqualTo(firstDelivery);
        assertThat(((Number) JsonPath.read(firstDelivery, "$.authorId")).longValue()).isEqualTo(memberId);
        long messageId = id(firstDelivery);
        assertThat(messageRepository.existsById(messageId)).isTrue();

        member.disconnect();
        StompSession reconnected = connect(memberToken, new SocketEvents());
        BlockingQueue<String> reconnectedMessages = subscribe(reconnected);
        awaitSubscriptions(2);
        var history = request("GET", messagesPath, memberToken, null);
        assertThat(history.statusCode()).isEqualTo(200);
        assertThat(((Number) JsonPath.read(history.body(), "$.messages[0].id")).longValue())
                .isEqualTo(messageId);

        var restMessage = request("POST", messagesPath, ownerToken, "{\"content\":\"Hello over REST\"}");
        assertThat(restMessage.statusCode()).isEqualTo(201);
        String restDelivery = reconnectedMessages.poll(10, TimeUnit.SECONDS);
        assertThat(restDelivery).isNotNull();
        assertThat(id(restDelivery)).isEqualTo(id(restMessage.body()));
    }

    @Test
    void rejectsUnauthorizedSubscriptionsAndStopsDeliveryAfterMembershipRemoval() throws Exception {
        String outsiderToken = registerAndLogin();
        SocketEvents outsiderEvents = new SocketEvents();
        StompSession outsider = connect(outsiderToken, outsiderEvents);
        outsider.subscribe(topic, new TextFrames(new LinkedBlockingQueue<>()));
        assertThat(outsiderEvents.errors.poll(10, TimeUnit.SECONDS)).isNotNull();

        StompSession member = connect(memberToken, new SocketEvents());
        BlockingQueue<String> memberMessages = subscribe(member);
        awaitSubscriptions(1);
        assertThat(request("DELETE", "/api/servers/" + serverId + "/members/" + memberId,
                ownerToken, null).statusCode()).isEqualTo(204);
        var response = request("POST", messagesPath, ownerToken, "{\"content\":\"Members only\"}");
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(memberMessages.poll(500, TimeUnit.MILLISECONDS)).isNull();

        SocketEvents removedEvents = new SocketEvents();
        StompSession removed = connect(memberToken, removedEvents);
        StompHeaders send = new StompHeaders();
        send.setDestination("/app" + messagesPath.substring(4));
        send.setContentType(MediaType.APPLICATION_JSON);
        removed.send(send, "{\"content\":\"Forbidden\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(removedEvents.errors.poll(10, TimeUnit.SECONDS)).isNotNull();
        var history = request("GET", messagesPath, ownerToken, null);
        assertThat((List<?>) JsonPath.read(history.body(), "$.messages")).hasSize(1);
        assertThat((String) JsonPath.read(history.body(), "$.messages[0].content")).isEqualTo("Members only");
    }

    @Test
    void neverBroadcastsARolledBackMessage() throws Exception {
        StompSession owner = connect(ownerToken, new SocketEvents());
        BlockingQueue<String> messages = subscribe(owner);
        awaitSubscriptions(1);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new JwtAuthenticationToken(jwtDecoder.decode(ownerToken)));
        SecurityContextHolder.setContext(context);
        transactionTemplate.executeWithoutResult(status -> {
            messageService.createMessage(serverId, channelId, new CreateMessageRequest("Rolled back"));
            status.setRollbackOnly();
        });
        SecurityContextHolder.clearContext();
        assertThat(messages.poll(500, TimeUnit.MILLISECONDS)).isNull();
        assertThat((List<?>) JsonPath.read(request("GET", messagesPath, ownerToken, null).body(), "$.messages"))
                .isEmpty();
    }

    @Test
    void rejectsAnInvalidConnectToken() {
        assertThatThrownBy(() -> connect("invalid-token", new SocketEvents())).isInstanceOf(Exception.class);
    }

    private StompSession connect(String token, SocketEvents events) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        StompSession session = client.connectAsync("ws://127.0.0.1:" + port + "/ws",
                new WebSocketHttpHeaders(), headers, events).get(10, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<String> subscribe(StompSession session) {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        session.subscribe(topic, new TextFrames(queue));
        return queue;
    }

    private void awaitSubscriptions(int expected) throws InterruptedException {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setDestination(topic);
        var message = MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (broker.getSubscriptionRegistry().findSubscriptions(message).size() != expected) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Subscriptions did not become ready");
            }
            Thread.sleep(20);
        }
    }

    private String registerAndLogin() throws Exception {
        String name = "socket-" + UUID.randomUUID();
        String email = name + "@example.test";
        var registration = request("POST", "/api/auth/register", null,
                "{\"username\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"dummy-password\"}");
        assertThat(registration.statusCode()).isEqualTo(201);
        var login = request("POST", "/api/auth/login", null,
                "{\"email\":\"" + email + "\",\"password\":\"dummy-password\"}");
        assertThat(login.statusCode()).isEqualTo(200);
        return JsonPath.read(login.body(), "$.accessToken");
    }

    private HttpResponse<String> request(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return httpClient.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private long id(String json) {
        return ((Number) JsonPath.read(json, "$.id")).longValue();
    }

    private record TextFrames(BlockingQueue<String> messages) implements StompFrameHandler {
        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            messages.add(new String((byte[]) payload, StandardCharsets.UTF_8));
        }
    }

    private static class SocketEvents extends StompSessionHandlerAdapter {
        final BlockingQueue<String> errors = new LinkedBlockingQueue<>();

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errors.add(new String((byte[]) payload, StandardCharsets.UTF_8));
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            errors.add(exception.getClass().getSimpleName());
        }
    }
}
