# Discord Clone Backend development plan

Build a Discord-like backend one feature at a time. Use each phase to practice skills that can be demonstrated in a backend internship interview, from tracing a REST request through Spring and PostgreSQL to testing, packaging, and deploying the application.

## Current checkpoint

- [x] Phase 0 skeleton is in place with a Maven wrapper, PostgreSQL configuration, and `GET /health`.
- [x] The User slice has `POST /api/users`, `GET /api/users`, and `GET /api/users/{id}`. The repository filename is correct, and the main and test sources compiled with Java 25 and Spring Boot 4.1.1.
- [x] Read the PostgreSQL password from `DISCORD_DB_PASSWORD` and document local setup in [README.md](README.md).
- [x] Verify the User endpoints and the `users` row against temporary local PostgreSQL 17.5. The Spring context test passed, and HTTP smoke checks covered health, create, get by ID, list, and password omission.
- [ ] Rotate the previously committed database password if it is still in use. The smoke check used a disposable database, so the existing local role password was left alone.

Use Java 25, Spring Boot 4.1.1, and PostgreSQL 17 for the current setup. The local database is `discord_clone` and the development role is `discord_user`. The Maven commands below use Windows PowerShell.

## Phase 1 — Core REST API

### 1. Finish the User slice

- [x] Establish a baseline against PostgreSQL. Check `/health`, create a dummy user, fetch it by ID, confirm it appears in the list, and check the row in `users`. Confirm that responses omit the password. Verified with PowerShell HTTP requests and `psql`. The [README](README.md#check-the-user-api) has the equivalent Postman steps.
- [x] Validate the request with `@Valid`, `@NotBlank`, and `@Email`. MVC tests confirm invalid requests return `400` before calling the service. A live check against temporary PostgreSQL confirmed that an invalid request saves no row and a valid request saves one.
- [x] Return `201 Created` with a `Location` header pointing to the new user. Map a missing user to `404` and duplicate usernames or emails to `409` through `@RestControllerAdvice`. A live PostgreSQL check confirmed that two concurrent requests with the same username and email create one row and return `201` and `409`.
- [x] Add profile update and deletion. Live PostgreSQL checks verified that updates preserve the password, duplicate updates leave the profile intact, and concurrent deletion requests return `204` and `404`.

User deletion returns `409` while the user owns a server or has authored messages. Successful deletion removes ordinary memberships in the same transaction.

**Done when** the User endpoints work against PostgreSQL, the success and error cases have been checked, and no response contains account credentials. Use disposable data for local checks.

Suggested first commit message `Read the database password from the environment`.

### 2. Add the Server and ServerMember slice

- [x] Model a server with a name and an owner. Store memberships in `server_members` with a unique constraint on the server-user pair.
- [x] Add `POST /api/servers` and `GET /api/servers/{id}`. Live PostgreSQL checks verified the owner membership, invalid and missing IDs, and rollback of server creation when the membership insert failed.
- [x] Apply the user deletion policy for server owners and ordinary memberships. Live checks confirmed that owners get `409` and that deleting an ordinary member removes their membership.
- [x] Add server list, rename, and delete endpoints. Live PostgreSQL checks verified listing in ID order, rename validation, and deletion of only the target server and its memberships. Concurrent server and ordinary-member deletions both succeeded.
- [x] Add, list, look up, and remove members under `/api/servers/{serverId}/members`. Live PostgreSQL checks confirmed unknown IDs return `404`, concurrent additions create one membership, and removing a member leaves the account and other memberships intact. Duplicate additions and owner removal return `409`.

Server deletion removes memberships in the same transaction. If the server still has channels, deletion returns `409` and keeps the server and its memberships intact.

**Done when** a server has a valid owner and exactly one membership for that owner, and the API handles invalid IDs and duplicate memberships predictably.

### 3. Add the Channel slice

- [x] Model a channel with a server, name, and type. PostgreSQL stores `TEXT` as the type name.
- [x] Add channel create, read, list, rename, and delete endpoints scoped to a server. Live PostgreSQL checks verified that lookups, renames, and deletions under a different server return `404`.
- [x] Apply the server deletion policy for servers that still have channels. Live checks verified that a blocked deletion preserves the server and its memberships and that concurrent channel creation and server deletion leave a consistent result.

**Done when** channels persist under the intended server and invalid parent or channel IDs return `404`.

### 4. Add the Message slice

- [x] Store messages with a channel, author, content, and server-generated timestamp. Validate content and require an existing author and channel.
- [x] Add message create, read, list, edit, and delete endpoints scoped to a channel within a server. Live PostgreSQL checks verified ID-ordered cursor pagination, rejected mismatched IDs, and retrieved the edited history after an application restart.
- [x] Return `409` when deleting an author or channel with messages. Live checks confirmed that blocked deletion preserves the history and that deletion succeeds after the messages are removed.

**Done when** a message survives a restart and can be retrieved in order from its channel. Check invalid content and mismatched channel/message IDs.

## Phase 2 — Authentication and access control

- [x] Add `org.springframework.security:spring-security-crypto` and hash new account passwords with BCrypt in the existing user creation flow. Live PostgreSQL checks verified that two accounts with the same password get different hashes, both hashes accept the correct password and reject an incorrect one, and API responses omit credentials.
- [x] Start authentication testing with a fresh development database. Existing data is disposable. Use the [separate database setup in the README](README.md#use-a-fresh-database-for-authentication-testing).
- [x] Add registration and login with Spring Security and JWT. Registration reuses BCrypt user creation, and login issues a 15-minute bearer token. Tests against fresh PostgreSQL verified registration, valid login, and `401` for invalid credentials, missing or invalid tokens, expired tokens, and tokens for deleted accounts.
- [x] Derive server ownership and message authorship from the authenticated account. Limit profile access to that account, list only joined servers, require membership for channel and message access, and reserve server and channel management for the owner. Members may leave, and message authors may edit or delete their messages while still members. Member responses expose IDs and usernames.
- [x] Verify access rules with two accounts. Tests against fresh PostgreSQL confirmed `403` for forbidden profile access, owner operations, message edits, and requests after leaving the server. All 35 tests passed at Phase 2 completion.

**Done when** stored account passwords are hashes and protected operations enforce the caller's permissions. Complete this phase before exposing the API publicly.

## Phase 3 — Real-time chat

- [x] Add STOMP over `/ws` using the existing JWT and message service. Messages created through STOMP or REST broadcast to the channel after commit. A rollback test confirmed that an unsaved message never broadcasts.
- [x] Check membership and channel scope on send and subscribe, and recheck membership and token validity on delivery. Real WebSocket clients verified two-client delivery, history after reconnecting, rejected unauthorized connections and requests, and stopped delivery after membership removal. All 39 tests passed at Phase 3 completion.

The initial broker runs in one application process. Live delivery is best effort, and clients recover missed messages from PostgreSQL through REST history. See the [STOMP connection instructions](README.md#real-time-chat-with-stomp).

**Done when** channel members receive persisted messages and unauthorized clients cannot send or subscribe.

## Phase 4 — Automated tests

- [x] Keep focused JUnit and Mockito service tests alongside controller validation and response tests. Added coverage for duplicate database errors and deletion guards that preserve server owners, message authors, and their memberships. All six UserService tests passed.
- [x] Run authentication, access-control, real WebSocket, and persistence integration tests against PostgreSQL Testcontainers. Each integration test class gets a fresh database and generated JWT configuration. Database tests verify message relationships, microsecond timestamps, username and email uniqueness, membership uniqueness, and channel foreign keys. All 48 tests passed with local database and JWT environment variables unset.

**Done when** `.\mvnw.cmd test` verifies the main API and authorization behavior with documented prerequisites.

## Phase 5 — Docker and database setup

- [x] Add a Java 25 Dockerfile and Compose setup for the app and PostgreSQL 17. Document startup, shutdown, and local environment variables. A container smoke check verified the non-root runtime, registration, login, server/channel/message creation, and message persistence after both containers were recreated.
- [x] Replace `ddl-auto=update` with Flyway V1 and Hibernate schema validation. All 50 tests passed, including fresh migration and explicit baselining of an existing Hibernate schema. Docker checks verified fresh startup and upgrading the previous app's disposable database while preserving its message history, followed by startup with baselining disabled. The README documents the one-time baseline step.

**Done when** a fresh checkout can start the app and database with Docker Compose and complete the documented smoke check.

## Phase 6 — CI/CD and portfolio handoff

- [x] Add GitHub Actions to run Java 25 tests and packaging, save test reports, and build the Docker image. The first [GitHub Actions run](https://github.com/ALFHAvn/discord-clone/actions/runs/48496384198) passed every step. The README documents the architecture, local setup, API examples, test commands, and a two-account demo flow.
- [ ] If deployment is useful, choose a host, configure its secrets and PostgreSQL, and verify the deployed API with dummy accounts.

**Done when** GitHub Actions runs the build and tests and a reviewer can reproduce the documented demo.

## Phase 7 — Stretch work

- [x] Add server moderator roles as the stretch feature. Owners assign `MEMBER` or `MODERATOR` to other members. Moderators manage channels and delete messages, while owners manage the server, memberships, and roles. All 51 tests passed, including migration of existing memberships, blocked self-promotion, owner protection, server-scoped permissions, and demotion with the same JWT. The [GitHub Actions run](https://github.com/ALFHAvn/discord-clone/actions/runs/48573607160) also passed tests, packaging, and Docker image build.

## How to work through the plan

1. Pick the first unfinished item in the current phase. Keep each change small enough to review as one commit. Ask before adding dependencies or making a large refactor.
2. Trace the request through the controller, service, repository, and database. Use a DTO for input or output wherever the API needs a shape of its own.
3. Compile with `.\mvnw.cmd compile` and run the relevant tests. For API changes, verify one success and the error cases affected by the change. If PostgreSQL is unavailable, record which checks remain pending.
4. Update this file after each verified slice. Explain what changed and why, note any unverified behavior, and suggest a commit message. Check an item off only once its verification is complete.
