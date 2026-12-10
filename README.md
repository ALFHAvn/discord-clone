# Discord Clone Backend

A Java and Spring Boot backend for a Discord-like app. The current API provides a health check and endpoints to manage users, servers, text channels, and messages. See [the development plan](DEVELOPMENT_PLAN.md) for the roadmap.

## Architecture

The project uses Java 25, Spring Boot 4.1.1, PostgreSQL 17, and Maven. Code is grouped by feature under `com.alfha.discord_clone`. Each REST request passes through a controller for HTTP handling, a service for business rules, and a Spring Data JPA repository for database access. Controllers return DTOs that define the API response fields.

Users own servers and join them through `server_members`. Servers contain text channels, and channels contain messages linked to their authors. PostgreSQL enforces unique usernames, emails, and memberships, as well as the foreign keys between these records. Flyway manages schema changes.

Spring Security validates JWTs and enforces account ownership and server membership. STOMP clients use the same message service as REST clients. After the database transaction commits, an application event broadcasts the saved message to authorized subscribers.

## Continuous integration

The [Build and test workflow](https://github.com/ALFHAvn/discord-clone/actions/workflows/ci.yml) runs on pushes to `main` and `codex/**` branches, and on pull requests to `main`. It installs Java 25, runs `./mvnw verify` with PostgreSQL Testcontainers, saves test reports for seven days, and builds the Docker image after the tests pass.

The runner creates the test databases and JWT configuration automatically. After a run, open its `test-reports` artifact to inspect the test results. The image is built on the runner. Deployment is an optional later step in the development plan.

## Demo flow

Start the app using the Docker Compose instructions below, then use Postman for the following sequence.

1. Check `GET /health` and register two dummy accounts through `POST /api/auth/register`.
2. Log in to each account through `POST /api/auth/login` and keep a separate bearer token for each.
3. With the first account, create a server and a text channel. Add the second account using the server membership endpoint.
4. With the second account, post a message and fetch the channel history. Try renaming the server to check that the API returns `403`.
5. Connect two STOMP clients, subscribe to the channel topic, and send a message. Both clients should receive it, and the message should appear in REST history after reconnecting.

The sections below provide the request bodies, endpoint paths, and STOMP destinations for these steps.

## Run tests

Install JDK 25 and start Docker Desktop with Linux containers enabled. From the repository root, run the full suite.

```powershell
.\mvnw.cmd test
```

The integration tests start PostgreSQL 17 containers automatically, configure database connections and a random JWT signing key, and stop the containers after each integration test class. Each class starts with a fresh database. Docker must be available for the integration tests to run. The first run needs network access to download Maven dependencies and Docker images.

The suite checks REST authentication and access rules, real WebSocket clients, JPA relationships, uniqueness and foreign key constraints, and focused controller and service behavior. To run only the controller and Mockito service tests, use the command below.

```powershell
.\mvnw.cmd '-Dtest=*ControllerTest,UserServiceTest' test
```

## Run with Docker Compose

Start Docker Desktop with Linux containers enabled. Copy the example configuration and fill in a local database password and JWT signing key.

```powershell
Copy-Item .env.example .env
```

Set `DISCORD_DB_PASSWORD` in `.env` to a password for this Docker database. Generate `DISCORD_JWT_SECRET` with the command below and put the result in `.env`.

```powershell
$jwtKey = [byte[]]::new(32)
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $random.GetBytes($jwtKey) } finally { $random.Dispose() }
[Convert]::ToBase64String($jwtKey)
Remove-Variable jwtKey,random
```

Run the app and PostgreSQL from the repository root.

```powershell
docker compose up --build -d
docker compose logs -f app
```

The first build downloads Java 25 and Maven dependencies. The Dockerfile packages the app, and the full test suite runs separately with `.\mvnw.cmd test`. Compose waits for PostgreSQL's health check before starting the app. Once the app reports that it has started, check it with the command below. Press Ctrl+C to leave the log viewer.

```powershell
Invoke-RestMethod http://localhost:8080/health
```

The response should be `Backend is alive!`. Continue with the registration and login steps below, then create a server, channel, and message. Set `DISCORD_HTTP_PORT` in `.env` if port 8080 is already used, and use that port in the API URLs.

Stop the containers with `docker compose down`. The named PostgreSQL volume keeps the data for the next startup. Keep the database password consistent with the value used when that volume was created. Shell environment variables override values in `.env`.

## Database migrations

Flyway applies versioned SQL files from `src/main/resources/db/migration` at startup. `V1__create_core_schema.sql` creates the core tables, constraints, and indexes on a fresh database. Hibernate then validates the entity mappings against those tables. Add future schema changes in new migration files such as `V2__add_message_field.sql`, preserving migrations that have already run.

An existing database created by the previous version of this project already has the `users`, `servers`, `server_members`, `channels`, and `messages` tables. To keep that database, enable the one-time baseline setting when first starting the Flyway version. A baseline records the existing schema as version 1, so later migrations start at version 2. Use this setting with a database whose schema matches the previous version of this project.

For Docker Compose, run the following commands, wait for the app to start successfully, and check `/health`.

```powershell
$env:SPRING_FLYWAY_BASELINE_ON_MIGRATE = 'true'
docker compose up --build -d
docker compose logs -f app
```

After startup succeeds, leave the log viewer with Ctrl+C and recreate the app with the normal setting.

```powershell
Remove-Item Env:SPRING_FLYWAY_BASELINE_ON_MIGRATE
docker compose up -d
```

For a local Maven run, set the same environment variable before `.\mvnw.cmd spring-boot:run`. After successful startup, stop the app, remove the variable, and start it again. A fresh database runs V1 automatically. An existing non-empty database without Flyway history requires the explicit baseline setting.

## Run locally on Windows

Install JDK 25 and PostgreSQL 17, then start PostgreSQL. The app connects to `localhost:5432` using the `discord_clone` database and the `discord_user` role. If you already have that database and role, skip the creation commands below.

Connect as a PostgreSQL administrator using SQL Shell (psql) or PowerShell with `psql` on your `PATH`.

```powershell
psql -h localhost -U postgres -d postgres
```

At the `psql` prompt, create the development role and database. The `\password` command prompts for the new password without putting it in the SQL command history.

```sql
CREATE ROLE discord_user LOGIN;
\password discord_user
CREATE DATABASE discord_clone OWNER discord_user;
\q
```

If the role still uses a password previously committed to Git, run `\password discord_user` as a PostgreSQL administrator and choose a new password.

From the repository root, set `DISCORD_DB_PASSWORD` and `DISCORD_JWT_SECRET` in the PowerShell session you use to run Maven. Enter the password for `discord_user` when prompted. The command below generates a local JWT signing key. Generating a new key invalidates tokens signed with the previous key.

```powershell
$password = Read-Host 'PostgreSQL password for discord_user' -AsSecureString
$credential = [System.Management.Automation.PSCredential]::new('discord_user', $password)
$env:DISCORD_DB_PASSWORD = $credential.GetNetworkCredential().Password
Remove-Variable password,credential
$jwtKey = [byte[]]::new(32)
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $random.GetBytes($jwtKey) } finally { $random.Dispose() }
$env:DISCORD_JWT_SECRET = [Convert]::ToBase64String($jwtKey)
Remove-Variable jwtKey,random
.\mvnw.cmd spring-boot:run
```

In IntelliJ IDEA, set `DISCORD_DB_PASSWORD` and `DISCORD_JWT_SECRET` under **Environment variables** in the application run configuration. The JWT secret must be a Base64-encoded key of at least 32 random bytes. Keep the configuration local to your machine.

### Use a fresh database for authentication testing

In `psql`, connect as the PostgreSQL administrator. After creating the `discord_user` role as shown above, create a separate database once.

```sql
CREATE DATABASE discord_clone_auth OWNER discord_user;
```

In the PowerShell session where you start the app, set this variable alongside `DISCORD_DB_PASSWORD`. In IntelliJ, add the same variable to the application run configuration.

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://localhost:5432/discord_clone_auth'
```

Start the app and create new dummy accounts. For the `psql` checks below, connect to `discord_clone_auth` when using this setup.

## Register and log in

Use `http://localhost:8080` as the base URL in Postman. `GET /health` should return `Backend is alive!`.

Send `POST /api/auth/register` with a JSON body. Use a new username and email for each run and a dummy password for testing. New accounts store a BCrypt hash. Passwords must fit within 72 UTF-8 bytes. Some characters take more than one byte.

```json
{
  "username": "demo-user",
  "email": "demo-user@example.test",
  "password": "dummy-password"
}
```

Successful registration returns `201 Created` with a `Location` header pointing to the new user's profile. The response omits the password and its hash.

Send `POST /api/auth/login` with the same `email` and `password`. The response includes an `accessToken`, `tokenType` of `Bearer`, and `expiresIn` in seconds. The token expires after 15 minutes. In Postman, use **Authorization → Bearer Token** and paste `accessToken` to make protected requests. Invalid credentials and missing or invalid tokens return `401 Unauthorized`.

## Check the User API

Use the bearer token to fetch the new user from the registration response's `Location` header, then check `GET /api/users` for the same user. Use the bearer token for the User, Server, Channel, and Message checks below. To confirm that PostgreSQL stored the user, connect with `psql -h localhost -U discord_user -d discord_clone` and run the query below.

```sql
SELECT id, username, email FROM users WHERE username = 'demo-user';
```

An invalid creation request returns `400 Bad Request`. A lookup for a missing ID returns `404 Not Found`. A creation request with an existing username or email returns `409 Conflict`.

To update a profile, send `PUT /api/users/{id}` with both `username` and `email` in the JSON body. The response is `200 OK` with the updated profile. Invalid fields return `400`, a missing ID returns `404`, and a username or email used by another account returns `409`.

Send `DELETE /api/users/{id}` to remove a dummy user. A successful deletion returns `204 No Content`. Fetching or deleting that ID again returns `404`.

## Check the Server API

Log in first. Send `POST /api/servers` with a name. The signed-in user becomes the owner and first member.

```json
{
  "name": "Study Group"
}
```

Successful creation returns `201 Created` and adds the owner to the server's members. Follow `Location` to fetch the server with `GET /api/servers/{id}`. An invalid creation request returns `400`, and an unknown server ID returns `404`.

`GET /api/servers` lists the signed-in user's joined servers in ascending ID order. To rename a server, send `PUT /api/servers/{id}` with a JSON body such as `{"name":"Weekend Study Group"}`. The response is `200 OK` with the updated server. A blank name or a name over 255 characters returns `400`.

`DELETE /api/servers/{id}` returns `204 No Content` and removes the server's memberships in the same transaction. The users keep their accounts. A server with channels returns `409 Conflict` and keeps its memberships. Renaming or deleting an unknown server ID returns `404`.

Deleting a user who owns a server or has authored messages returns `409 Conflict`. Successful user deletion also removes that user's ordinary server memberships.

### Manage server members

Use `GET /api/servers/{serverId}/members` to list members by user ID. To add an existing user, send `POST /api/servers/{serverId}/members` with a JSON body such as `{"userId":2}`. The response is `201 Created`, and its `Location` header points to `GET /api/servers/{serverId}/members/{userId}`. Member responses contain the user ID, username, and role.

Send `DELETE /api/servers/{serverId}/members/{userId}` to remove a member and receive `204 No Content`. Unknown servers, users, or memberships return `404` when referenced. An invalid add request returns `400`. Adding a duplicate or trying to remove the owner returns `409`.

The server owner can promote another member with `PUT /api/servers/{serverId}/members/{userId}/role` and `{"role":"MODERATOR"}`. Use `{"role":"MEMBER"}` to demote them. Successful changes return `200` with the updated membership. Invalid roles return `400`, and an unknown membership returns `404`.

Memberships start as `MEMBER`. Server ownership supplies owner permissions independently of that role, and trying to change the owner's role returns `409`. A moderator can manage channels and remove messages in that server. Role changes take effect on subsequent requests using the existing JWT. Flyway V2 assigns `MEMBER` to existing memberships.

## Check the Channel API

To create a text channel, send `POST /api/servers/{serverId}/channels` with `{"name":"general","type":"TEXT"}`. The response is `201 Created` with a `Location` header pointing to the new channel. `TEXT` is the supported channel type.

- `GET /api/servers/{serverId}/channels` lists that server's channels in ID order.
- `GET /api/servers/{serverId}/channels/{channelId}` fetches one channel.
- `PUT /api/servers/{serverId}/channels/{channelId}` renames the channel with a body such as `{"name":"study-chat"}` and returns `200 OK`.
- `DELETE /api/servers/{serverId}/channels/{channelId}` removes the channel and returns `204 No Content`. A channel with messages returns `409 Conflict`.

Invalid request bodies return `400`. Unknown IDs and channels that belong to a different server return `404`.

## Check the Message API

Use `/api/servers/{serverId}/channels/{channelId}/messages` as the collection URL. Send a `POST` with `{"content":"Hello!"}`. The signed-in user becomes the author. The response is `201 Created` with a `Location` header and a server-generated `createdAt` timestamp.

- `GET` on the collection returns `messages` in ascending ID order. Use `limit` to set the page size from 1 to 100 (default 20). When `nextAfterId` is present and non-null, send it as `afterId` to fetch the next page.
- `GET` on `/{messageId}` under the collection fetches one message.
- `PUT` on `/{messageId}` updates the content with a body such as `{"content":"Updated message"}` and returns `200 OK`.
- `DELETE` on `/{messageId}` removes the message and returns `204 No Content`.

Content must contain non-whitespace text and fit within 2,000 characters. Invalid inputs return `400`. Unknown IDs and requests that use the wrong server or channel return `404`.

## Access rules

Authenticated requests that lack permission return `403 Forbidden`.

| Operation | Allowed account |
| --- | --- |
| Fetch, update, or delete a user profile | That account's owner |
| List user profiles | Returns only the signed-in account |
| Read a server, its members, channels, or messages | A current server member |
| Rename or delete a server | The server owner |
| Create, rename, or delete channels | The server owner or a moderator in that server |
| Add members or remove another member | The server owner |
| Change another member's role | The server owner |
| Leave a server | The member leaving, with the owner required to stay |
| Post a message | A current server member |
| Edit a message | Its author, while still a server member |
| Delete a message | Its author while still a member, or the server owner or a moderator |

Server creation takes a name, and message creation takes content. Ownership and authorship come from the bearer token. Member lists expose user IDs and usernames. Email is available through the account owner's profile.

## Real-time chat with STOMP

Connect a STOMP-capable WebSocket client to `ws://localhost:8080/ws`. Include `Authorization: Bearer <accessToken>` as a STOMP `CONNECT` header. The browser WebSocket connection upgrades first, and the server authenticates the STOMP connection using that header.

1. Subscribe to `/topic/servers/{serverId}/channels/{channelId}/messages`.
2. Send to `/app/servers/{serverId}/channels/{channelId}/messages` with `content-type: application/json` and a body such as `{"content":"Hello!"}`.
3. Receive a message DTO containing the saved ID, channel ID, author ID, content, and timestamp. Messages created through REST also reach subscribers.

The server saves each message before broadcasting it. Subscribers must be current server members, and their tokens must remain valid. Membership and token validity are checked on delivery as well as on send and subscribe. A forbidden send or subscription produces a STOMP error and closes that connection.

After reconnecting, fetch missed messages through the REST history endpoint using `afterId` from the last saved message you received. The broker runs in the application process, and live delivery is best effort. PostgreSQL holds the persistent history. Real-time events currently cover newly created messages.
