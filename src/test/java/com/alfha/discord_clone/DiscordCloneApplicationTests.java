package com.alfha.discord_clone;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DiscordCloneApplicationTests extends PostgresIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JwtDecoder jwtDecoder;

    @Test
    void requiresAValidTokenForProtectedRequests() throws Exception {
        mockMvc.perform(get("/health")).andExpect(status().isOk());
        mockMvc.perform(get("/api/users").accept(MediaType.TEXT_HTML))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, "Bearer invalid-token"))
                .andExpect(status().isUnauthorized());

        String email = registerUser();
        String token = login(email);
        String userId = jwtDecoder.decode(token).getSubject();
        mockMvc.perform(get("/api/users/{id}", userId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));

        mockMvc.perform(delete("/api/users/{id}", userId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returnsTheSameErrorForWrongPasswordsAndUnknownAccounts() throws Exception {
        String email = registerUser();
        for (String candidate : new String[]{email, "unknown-" + email}) {
            mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(loginBody(candidate, "wrong-password")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value("Invalid email or password."));
        }
    }

    @Test
    void rejectsAnExpiredTokenEvenWhenItsSignatureIsValid() throws Exception {
        String token = login(registerUser());
        var active = jwtDecoder.decode(token);
        Instant expiredAt = Instant.now().minusSeconds(5);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .claims(values -> values.putAll(active.getClaims()))
                .issuedAt(expiredAt.minusSeconds(900))
                .expiresAt(expiredAt)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String expired = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();

        mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void enforcesOwnershipMembershipAndProfilePrivacyBetweenTwoAccounts() throws Exception {
        String ownerToken = login(registerUser());
        String memberToken = login(registerUser());
        long ownerId = Long.parseLong(jwtDecoder.decode(ownerToken).getSubject());
        long memberId = Long.parseLong(jwtDecoder.decode(memberToken).getSubject());
        String ownerHeader = "Bearer " + ownerToken;
        String memberHeader = "Bearer " + memberToken;

        mockMvc.perform(get("/api/users/{id}", ownerId).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/users/{id}", ownerId).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"stolen\",\"email\":\"stolen@example.test\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/users/{id}", ownerId).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(memberId));

        String serverBody = mockMvc.perform(post("/api/servers").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Private Group\",\"ownerId\":%d}".formatted(memberId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ownerId").value(ownerId))
                .andReturn().getResponse().getContentAsString();
        long serverId = ((Number) JsonPath.read(serverBody, "$.id")).longValue();
        String serverPath = "/api/servers/" + serverId;
        mockMvc.perform(get("/api/servers").header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(content().json("[]"));
        for (String path : new String[]{serverPath, serverPath + "/members", serverPath + "/channels"}) {
            mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, memberHeader))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(post(serverPath + "/members").header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(memberId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(serverPath + "/members").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(memberId)))
                .andExpect(status().isCreated());

        String channelBody = mockMvc.perform(post(serverPath + "/channels").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"general\",\"type\":\"TEXT\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long channelId = ((Number) JsonPath.read(channelBody, "$.id")).longValue();
        String channelPath = serverPath + "/channels/" + channelId;
        String messagesPath = channelPath + "/messages";

        mockMvc.perform(put(serverPath).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"changed\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(serverPath).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(serverPath + "/channels").header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"extra\",\"type\":\"TEXT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(channelPath).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"changed\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(channelPath).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());

        String messageBody = mockMvc.perform(post(messagesPath).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"Hello\",\"authorId\":%d}".formatted(ownerId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authorId").value(memberId))
                .andReturn().getResponse().getContentAsString();
        long messageId = ((Number) JsonPath.read(messageBody, "$.id")).longValue();
        String messagePath = messagesPath + "/" + messageId;
        mockMvc.perform(get(messagePath).header(HttpHeaders.AUTHORIZATION, ownerHeader)).andExpect(status().isOk());
        mockMvc.perform(put(messagePath).header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"stolen\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(messagePath).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"Edited\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(delete(serverPath + "/members/" + memberId).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(messagesPath).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(messagesPath).header(HttpHeaders.AUTHORIZATION, memberHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"After leaving\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(messagePath).header(HttpHeaders.AUTHORIZATION, memberHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(serverPath + "/members/" + ownerId).header(HttpHeaders.AUTHORIZATION, ownerHeader))
                .andExpect(status().isOk());
    }

    @Test
    void grantsScopedModeratorPermissionsAndRevokesThemWithoutANewToken() throws Exception {
        String ownerToken = login(registerUser());
        String moderatorToken = login(registerUser());
        String authorToken = login(registerUser());
        String ownerHeader = "Bearer " + ownerToken;
        String moderatorHeader = "Bearer " + moderatorToken;
        String authorHeader = "Bearer " + authorToken;
        long ownerId = Long.parseLong(jwtDecoder.decode(ownerToken).getSubject());
        long moderatorId = Long.parseLong(jwtDecoder.decode(moderatorToken).getSubject());
        long authorId = Long.parseLong(jwtDecoder.decode(authorToken).getSubject());
        String serverBody = mockMvc.perform(post("/api/servers").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Moderated Group\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long serverId = ((Number) JsonPath.read(serverBody, "$.id")).longValue();
        String serverPath = "/api/servers/" + serverId;
        for (long userId : new long[]{moderatorId, authorId}) {
            mockMvc.perform(post(serverPath + "/members").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(userId)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.role").value("MEMBER"));
        }
        String rolePath = serverPath + "/members/" + moderatorId + "/role";
        mockMvc.perform(post(serverPath + "/channels").header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"general\",\"type\":\"TEXT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(rolePath).header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MODERATOR\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(rolePath).header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MODERATOR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MODERATOR"));
        String channelBody = mockMvc.perform(post(serverPath + "/channels").header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"general\",\"type\":\"TEXT\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long channelId = ((Number) JsonPath.read(channelBody, "$.id")).longValue();
        String channelPath = serverPath + "/channels/" + channelId;
        mockMvc.perform(put(channelPath).header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"moderated\"}"))
                .andExpect(status().isOk());
        String messageBody = mockMvc.perform(post(channelPath + "/messages").header(HttpHeaders.AUTHORIZATION, authorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"Moderate this message\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String messagePath = channelPath + "/messages/" + ((Number) JsonPath.read(messageBody, "$.id")).longValue();
        mockMvc.perform(put(messagePath).header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"Changed by moderator\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(messagePath).header(HttpHeaders.AUTHORIZATION, moderatorHeader))
                .andExpect(status().isNoContent());
        mockMvc.perform(put(serverPath).header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Changed\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(serverPath).header(HttpHeaders.AUTHORIZATION, moderatorHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(serverPath + "/members/" + authorId).header(HttpHeaders.AUTHORIZATION, moderatorHeader))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(rolePath).header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(channelPath).header(HttpHeaders.AUTHORIZATION, moderatorHeader))
                .andExpect(status().isNoContent());

        String otherServerBody = mockMvc.perform(post("/api/servers").header(HttpHeaders.AUTHORIZATION, authorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Other Group\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long otherServerId = ((Number) JsonPath.read(otherServerBody, "$.id")).longValue();
        String otherServerPath = "/api/servers/" + otherServerId;
        mockMvc.perform(post(otherServerPath + "/members").header(HttpHeaders.AUTHORIZATION, authorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(moderatorId)))
                .andExpect(status().isCreated());
        mockMvc.perform(post(otherServerPath + "/channels").header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"wrong-server\",\"type\":\"TEXT\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put(rolePath).header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MEMBER\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(serverPath + "/channels").header(HttpHeaders.AUTHORIZATION, moderatorHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"after-demotion\",\"type\":\"TEXT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(serverPath + "/members/" + ownerId + "/role").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MODERATOR\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(put(rolePath).header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put(serverPath + "/members/" + Long.MAX_VALUE + "/role").header(HttpHeaders.AUTHORIZATION, ownerHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"MODERATOR\"}"))
                .andExpect(status().isNotFound());
    }

    private String registerUser() throws Exception {
        String username = "auth-test-" + UUID.randomUUID();
        String email = username + "@example.test";
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","email":"%s","password":"dummy-password"}
                                """.formatted(username, email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        return email;
    }

    private String login(String email) throws Exception {
        String response = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "dummy-password")))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.accessToken");
    }

    private String loginBody(String email, String password) {
        return """
                {"email":"%s","password":"%s"}
                """.formatted(email, password);
    }

}
