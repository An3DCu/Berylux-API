# Berylux API

The server for [Berylux](https://github.com/An3DCu/Berylux): accounts, sync and a weekly leaderboard for the Android app.

[![CI](https://github.com/An3DCu/Berylux-API/actions/workflows/ci.yml/badge.svg)](https://github.com/An3DCu/Berylux-API/actions/workflows/ci.yml)
[![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)
![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-6db33f.svg)

## Overview

Berylux hands you a few challenges every day and keeps score of the ones you close. The app works fully offline, as a guest. This API is what signing in adds: your cases on every phone you use, and a weekly board to compare Lux with other players who opt in.

The phone stays the source of what you did. The server is the source of what it's worth. Cases get their ids on the phone. They can be made offline and synced later. The server counts Lux from the cases themselves, with the app's rules, and never takes a total from the phone.

This is a work in progress. Version 0.4 adds Google sign-in. It also lets a player start their account over from a phone's file. Hosting comes next ([roadmap](#roadmap)).

## Features in api-v0.4

- **Accounts:** register with the guest's profile, log in, log out and delete the account with everything in it.
- **Google sign-in:** the API checks Google's ID token itself. Each token is accepted once. It's off until the server has a client ID.
- **Starting over:** one phone's file replaces the account's. Every other phone is signed out.
- **Tokens:** 15-minute HS256 access tokens and 30-day refresh tokens that work once. A copied refresh token that comes back ends its chain.
- **Sync:** a pull of every change since a cursor, and a push of up to 100 changes, each answered on its own. A batch sent again with its key changes nothing. Every pull says when the account's file started.
- **Counted on the server:** each player's Lux, rank and streak, from their own cases by the app's rules, with every pull.
- **Weekly board:** the top 50 players who opted in, in the viewer's week, and your own row.
- **Rate limits:** on register, log in, Google sign-in, refresh, deleting an account, starting one over, sync and the board, per address and per account.
- **Database:** PostgreSQL, built only through Flyway migrations.
- **Challenges:** the app's 56 built-in challenges, loaded from the same [`challenges.json`](src/main/resources/seed/challenges.json) with the same ids.
- **Closed by default:** every route needs a signed-in player unless it's named in [`SecurityConfig`](src/main/kotlin/com/anadcurukovic/berylux/api/security/SecurityConfig.kt).
- **One command:** Docker Compose runs the API and the database, both on this machine only.
- **API docs:** the OpenAPI spec is committed as [`docs/openapi.yaml`](docs/openapi.yaml), and a test keeps it current. Swagger UI runs locally.

## Endpoints

The full spec is [`docs/openapi.yaml`](docs/openapi.yaml).

| Method | Path | Signed in | What it does |
|---|---|---|---|
| GET | `/actuator/health` | No | Says UP or DOWN, with no details |
| GET | `/swagger-ui.html`, `/v3/api-docs` | No | The API docs, only when running locally. 404 anywhere else |
| POST | `/auth/register` | No | Makes an account with the guest's profile and signs in. A taken email can't be used |
| POST | `/auth/login` | No | Trades an email and a password for a pair of tokens |
| POST | `/auth/google` | No | Signs in with a Google ID token. The first time, it makes the account from the phone's profile. Closed unless the server has a Google client ID |
| POST | `/auth/refresh` | No | Trades a refresh token for the next pair. The one sent stops working |
| POST | `/auth/logout` | Yes | Ends this phone's chain of refresh tokens |
| DELETE | `/account` | Yes | Deletes the account and everything in it, after the password or Google again |
| POST | `/account/reset` | Yes | Starts the account's file over from this phone, after the password or Google again. Every other phone is signed out |
| GET | `/sync` | Yes | The player's changes since a cursor, oldest first, 500 at a time, with their Lux, rank and streak. Also when the account's file started, and whether it holds anything |
| POST | `/sync` | Yes | Up to 100 changes from the phone, each checked and answered on its own |
| GET | `/leaderboard` | Yes | This week's top 50 players on the board, and your own row |

Every other route answers 401.

## Security

Nobody can reach the API without signing in, except where a route is named open. Today that's the health check, register, log in, refresh, Google sign-in when the server has a client ID, and the docs when running locally.

- A closed route answers 401, and one that doesn't exist answers the same. Nobody learns which routes are there.
- Errors never carry a stack trace, an exception name, a message or SQL.
- No sessions and no cookies. There's no sign-in state for another site to ride on.
- PostgreSQL and the API listen only on `127.0.0.1`.
- There are no default passwords. Compose won't start until `.env` has one.
- The container runs as a user without root.
- gitleaks finds nothing in the history.
- Passwords are hashed with Argon2id: 19 MiB of memory and 2 passes, the lightest setting OWASP recommends. Only a few hash at once, and a burst of sign-ups can't take all the memory.
- A request body over 8 KiB is turned away. A push to `/sync` may be up to 64 KiB. Only that exact route and method get the larger limit. One without a stated length is cut off at its limit while it's read.
- Register names each wrong field and never repeats the password.
- The pull reads only the signed-in player's own rows. A test checks that one player never sees another's.
- A push writes only the signed-in player's own rows. A test checks that one player can't change another's.
- Every pushed change is checked before it's stored. A time more than 5 minutes ahead is refused. A waiting start hour may be up to 2 days ahead.
- A player keeps at most 500 own challenges.
- A player keeps at most 50,000 cases. Every pull counts the player's numbers from all of them.
- Only the app's 17 commendations can be stored.
- A board row shows the place, name, sigil, the week's Lux and whether it's you, and nothing else. A test pins those fields.
- The board counts at most the first 5 closes of each game day, one of them daily. A player can't put more on it than the app lets them earn.
- Register says when an email can't be used. Without sending email, it can't keep that secret.

- Access tokens are HS256 JWTs that last 15 minutes. They carry the player's id and when they were issued, to the millisecond, and no email or name.
- The API won't start without a signing secret of at least 32 random bytes.
- Refresh tokens are 32 random bytes, stored only as their SHA-256, and last 30 days.
- Each refresh replaces the refresh token. An old one that comes back ends its whole chain, and that phone signs in again.
- Log in gives the same answer for a wrong password, an unknown email and a Google account's email. Each costs one password hash.
- Answers with tokens are never kept by caches.

The sign-in routes are rate limited per address or email, and the signed-in ones per account. Each window starts at the first try, and too many tries answer 429 with `Retry-After` in seconds.

| Route | Per address | Per email or account |
|---|---|---|
| `POST /auth/register` | 3 an hour, 10 a day | — |
| `POST /auth/login` | 5 a minute, 20 an hour | 5 tries in 15 minutes, whether or not the email has an account |
| `POST /auth/google` | 5 a minute, 20 an hour | — |
| `POST /auth/refresh` | 10 a minute | — |
| `DELETE /account` and `POST /account/reset` | — | 5 tries in 15 minutes, passwords and Google tokens, for both together |
| `GET /sync` | — | 60 a minute |
| `POST /sync` | — | 30 a minute, 500 a day |
| `GET /leaderboard` | — | 30 a minute |

The limits are kept in memory, in caches of at most 50,000 addresses or emails each. A flood of new addresses can't fill the memory. The address is the connection's own: behind a reverse proxy, the proxy's forwarded address will have to be trusted first.

Google sign-in takes an ID token the phone got from Google. The API checks it itself:

- The signature is checked with Google's public keys. Only RS256 is taken.
- The token has to come from Google, be made for this app alone, and not have run out.
- Google has to have verified the email.
- Each token is accepted once. The SHA-256 of what Google signed is kept until the token has run out.
- An account is known by Google's id for the person, never by the email. An address can change hands.
- An email with a password account is refused. Register doesn't check who owns an email. Joining the two would leave whoever registered it first a way in.
- The keys come from `www.googleapis.com`, the only outside address the API calls. It asks when a token needs them, and only so often. When Google can't be reached and no keys are held, the answer is 503.

Deleting an account asks for the password again. A Google account has none, and a fresh Google token takes its place. A stolen access token alone can't delete anything, and gets 5 guesses at the password in 15 minutes. The account and everything in it go in one statement, through the foreign keys' cascades. Every signed-in request checks the account still exists: a deleted account's access token stops at once, not 15 minutes later.

Starting an account over from a phone asks for the same proof, on the same 5 tries. The account's cases, own challenges and commendations are deleted. Each delete is logged for the account's other phones. The profile becomes the phone's, off the board. Every other phone is signed out at once. Their refresh tokens are revoked. The same check refuses an access token issued before the reset. The phone that reset gets a fresh pair, with when the new file started and the profile's new time.

Every pull says when the account's file started: at register, then again at each reset. A phone that sees a different start than the one it kept knows another phone started the file over. Every pull also says whether the account holds a case, an own challenge not deleted, or a commendation. Both come from one lookup by the account's id.

## Database

Ten tables. Every change goes through a migration in [`db/migration`](src/main/resources/db/migration). The columns are in [`docs/erd.md`](docs/erd.md).

```mermaid
erDiagram
    users ||--o{ refresh_tokens : "signs in with"
    users ||--|| profiles : has
    users ||--o{ custom_challenges : writes
    users ||--o{ cases : takes
    users ||--o{ achievement_unlocks : earns
    users ||--o{ sync_changes : "is synced by"
    users ||--o{ sync_batches : pushes
    challenges ||--o{ cases : "is about"
    custom_challenges ||--o{ cases : "is about"
```

- **profiles:** one per account: the name, the sigil's seed, the time zone, the hour a game day starts, and whether the player is on the board.
- **cases:** each names one challenge, built-in or the player's own. A closed case has the day it was closed on.
- **sync_changes:** the change log a phone reads from its last cursor.
- **sync_batches:** each push's key and the answer it got, kept 30 days. A batch sent again gets the same answer.
- **used_google_tokens:** the SHA-256 of each Google token that was used, until it runs out. It names no account.

## Tech stack

| Layer | Tools |
|---|---|
| Language | Kotlin 2.4 on JDK 21 |
| Framework | Spring Boot 4.1, Spring Security with its OAuth2 resource server, Actuator, springdoc-openapi 3.2 |
| Security | Argon2id on BouncyCastle, HS256 JWTs with Nimbus, Bucket4j with Caffeine |
| Data | PostgreSQL 18, Flyway, Spring Data JDBC with `JdbcClient` |
| Testing / CI | JUnit 5, Testcontainers, detekt, GitHub Actions |
| Running | Docker Compose, a multi-stage Dockerfile |
| Hosting | Not hosted yet |

## Architecture

Two filters come first: one turns away bodies over their route's limit, the next counts tries on the sign-in routes. Then Spring Security turns away any route that isn't open without a valid access token for an account that still exists, issued after the account's last reset. Behind it, the account, sync and board routes talk to PostgreSQL through `JdbcClient`. Flyway owns the schema. The app's rules for Lux, ranks and streaks are ported to Kotlin. The player's numbers and the weekly board both count from the cases. Neither is stored.

```mermaid
flowchart LR
  App[Berylux app] -->|JSON over HTTP| Size[Body size limit]
  Size --> Limits[Rate limits on sign-in]
  Limits --> Sec[Spring Security, closed by default]
  Sec --> Auth[Accounts and tokens]
  Sec --> Health[Health check]
  Sec --> Sync[Pull and push]
  Auth --> Data[JdbcClient]
  Sync --> Data
  Sec --> Board[Weekly board]
  Board --> Data
  Data --> Db[(PostgreSQL 18)]
  Flyway[Flyway migrations] --> Db
```

```text
src/main/kotlin/com/anadcurukovic/berylux/api/
  account/             register, log in, Google sign-in, refresh, log out, delete, reset
  security/            the open routes, tokens, Google's keys, password hashing, rate limits
  board/               the weekly leaderboard and what it believes
  stats/               Lux, ranks and streaks, by the app's rules
  sync/                the change log, the pull, the push and its rules
  web/                 the body limit and the problem answers
src/main/kotlin/db/migration/
                       the migration that loads the challenges
src/main/resources/
  db/migration/        the tables and their indexes
  seed/                challenges.json, the same file as the app's
src/test/              Testcontainers tests against PostgreSQL 18
docs/                  the ERD and the OpenAPI spec
```

## Getting started

### Prerequisites

- [Docker Desktop](https://www.docker.com/products/docker-desktop/), running. Compose, `bootRun` and the tests all use it.
- A JDK 17 or newer to start Gradle, for example [Temurin](https://adoptium.net/). Gradle downloads JDK 21 for the build on its own.

### Setup

```powershell
git clone https://github.com/An3DCu/Berylux-API.git
cd Berylux-API
Copy-Item .env.example .env
```

On macOS or Linux, the last line is `cp .env.example .env`.

### Configuration

Open `.env` and fill in the password and the signing secret:

| Variable | What it is | Where to get it |
|---|---|---|
| `POSTGRES_DB` | The database's name | Keep `berylux` |
| `POSTGRES_USER` | The database user | Keep `berylux` |
| `POSTGRES_PASSWORD` | The database password | Any long random string. Only this machine's PostgreSQL uses it |
| `BERYLUX_TOKEN_SECRET` | Signs access tokens | 32 random bytes in Base64, from the command below |
| `BERYLUX_GOOGLE_CLIENT_ID` | Turns on Google sign-in | Optional. A Web client's ID from the Google Cloud Console, not its secret |

Make the signing secret with:

```powershell
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

On macOS or Linux: `openssl rand -base64 32`.

`.env` is ignored by git and never committed.

### Run

The API and the database together:

```powershell
docker compose --profile app up --build
```

Then open http://localhost:8080/actuator/health. Its answer says `"status":"UP"`. Stop it with Ctrl+C, and remove it with `docker compose --profile app down`.

For development, `bootRun` starts only the database in Docker and runs the API with the docs turned on:

```powershell
.\gradlew bootRun
```

Swagger UI is then at http://localhost:8080/swagger-ui.html.

### Tests

```powershell
.\gradlew build detekt
```

The same command CI runs. Testcontainers starts its own PostgreSQL 18 for the tests. After changing a route, `.\gradlew test -PupdateSpec` rewrites `docs/openapi.yaml`.

## Key engineering decisions

| Decision | Why | Trade-off |
|---|---|---|
| Closed by default | A new route stays private until it's named in `SecurityConfig` | Every open route needs a line there, and the PR says what it opens |
| Lux counted from the cases, never stored | The phone can't claim Lux. There's one total, the server's | The Lux rules live in the app and in `stats/`, and both change together |
| Lux replayed in order, floored at 0 at each step | It matches the phone, where a drop at 0 Lux costs nothing | Every pull reads all of the player's closed and dropped cases |
| The board believes 5 closes a game day | No more than the app lets a player earn reaches a board other players see | A player's own Lux and their board Lux can differ. Backdated closes still count, up to the cap |
| The board orders by when the server stored a close | The phone sets `closed_at`, and a backdated one would win every tie | A close synced late counts as reached late |
| Ids made on the phone (UUIDs) | A case can be made offline and synced later without renumbering | 16-byte keys instead of 8 |
| Spring Data JDBC and `JdbcClient` over JPA | Plain tables, and sync needs SQL I can read | More mapping written by hand |
| The app's `challenges.json`, same ids | A case points at the same challenge on both sides | The file is copied. A change goes in both repos |
| The docs only locally, the spec committed | Nothing extra open in production, and the spec still public | The spec test fails until `-PupdateSpec` is run after a change |
| Testcontainers with PostgreSQL 18 | Tests run on the same database as Compose, not a stand-in | The tests need Docker |
| HS256 with one secret, not a key pair | One service signs and checks. Nothing else needs to | Another service checking tokens later would need the secret, or a switch to keys |
| Refresh tokens that work once, in chains | A copied token shows itself the first time both copies are used | Two refreshes sent at once by one phone sign it out |
| Rate limits in memory, in fixed windows | No extra service, and every wait can be worked out by hand | A restart resets them, and one server can't share them with another |
| A register that says an email is taken | Without sending email, there's no honest way to hide it | Register gets the tightest limit: 3 an hour from one address |

## Limitations

- Names on the board aren't checked by anyone. A player sees what another typed.
- The app reaches the API from debug builds only.
- Google checked an address outside Gmail at some point, and it may have a new owner since. The first Google account to use it here keeps it.
- The server trusts the times and the daily flag a phone sends. A backdated close can lengthen a streak. On the board, the caps bound what it can win.
- No email verification and no password reset: they need a mail service.
- Not hosted. It runs on your own machine.
- The tests need Docker running.
- `challenges.json` is a copy of the app's, kept in step by hand.

## Roadmap

- [x] **api-v0.2 Accounts:** register, log in, refresh, log out and delete account, with the security above.
- [x] **api-v0.3 Sync and leaderboard:** pull changes since a cursor, push batched writes, Lux, ranks and streaks on the server, and the weekly board.
- [x] **api-v0.4 Google sign-in:** the API checks Google ID tokens, and a phone can start an account over.
- [ ] **Hosting:** on a server, over HTTPS only.

## Credits and license

- The server side of [Berylux](https://github.com/An3DCu/Berylux), which started as a university project at IBU (International Burch University) and was rebuilt from scratch afterwards.
- The challenges were written for the app.
- Libraries are used under their own licenses, mostly Apache 2.0.
- License: Apache 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).

## Contact

Anad Čuruković · [an3dcu.github.io](https://an3dcu.github.io) · [LinkedIn](https://linkedin.com/in/anadcurukovic) · ancur26@proton.me
