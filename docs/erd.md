# Database

PostgreSQL, changed only through Flyway migrations in [`src/main/resources/db/migration`](../src/main/resources/db/migration). The app keeps its own copy of the same data in Room and syncs it with these tables.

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

    users {
        uuid id PK
        text email UK
        text password_hash
        text google_sub UK
        timestamptz created_at
        timestamptz tokens_from
        timestamptz file_started_at
    }
    refresh_tokens {
        uuid id PK
        uuid user_id FK
        uuid family_id
        text token_hash UK
        timestamptz created_at
        timestamptz expires_at
        timestamptz used_at
        timestamptz revoked_at
    }
    profiles {
        uuid user_id PK, FK
        text name
        bigint sigil_seed
        bigint pick_seed
        text time_zone
        smallint day_start_hour
        smallint next_day_start_hour
        timestamptz next_hour_from
        boolean on_leaderboard
        timestamptz updated_at
    }
    challenges {
        bigint id PK
        bigint category_id
        text title
        text description
        text difficulty
    }
    custom_challenges {
        uuid id PK
        uuid user_id FK
        text title
        text description
        timestamptz updated_at
        timestamptz deleted_at
    }
    cases {
        uuid id PK
        uuid user_id FK
        bigint challenge_id FK
        uuid custom_challenge_id FK
        text status
        boolean is_daily
        timestamptz accepted_at
        date accepted_on
        timestamptz closed_at
        date closed_on
        timestamptz updated_at
        timestamptz closed_stored_at
    }
    achievement_unlocks {
        uuid user_id PK, FK
        text key PK
        timestamptz unlocked_at
    }
    sync_changes {
        bigserial seq PK
        uuid user_id FK
        text entity
        text entity_id
        text op
        timestamptz changed_at
    }
    sync_batches {
        uuid user_id PK, FK
        uuid key PK
        text fingerprint
        text answer
        timestamptz created_at
    }
    used_google_tokens {
        text token_hash PK
        timestamptz keep_until
    }
```

## The rules in the schema

- **One profile per account.** Its time zone and the hour the day starts make game days on the server what they are on the phone. A new start hour waits in `next_day_start_hour` until `next_hour_from`, as in the app.
- **An account has one way in**, a password or Google, and a check keeps it to one. `users.google_sub` is Google's id for the person. No two accounts share one.
- **`used_google_tokens`** holds the SHA-256 of each Google token that was used. Its key lets a token through once. A row goes when its token has run out. It points at no account: a token is spent even when the sign-in is refused.
- **Ids a phone creates are UUIDs.** Cases and the player's own challenges get their id on the phone, offline, and the server keeps it.
- **Built-in challenges** come from the app's own `challenges.json`, copied to [`src/main/resources/seed`](../src/main/resources/seed) and loaded by the migration `V2__Load_challenges`, with the same ids. The server needs each one's difficulty to count Lux.
- **A case is about one challenge**, a built-in one or the player's own, never both. A closed case has the game day it was closed on, and only a closed case has one.
- **An own challenge that's deleted is kept** with `deleted_at`. That's how the deletion reaches the player's other phones.
- **Deleting an account** deletes everything that was theirs, through `on delete cascade`.
- **A reset** deletes the account's cases, own challenges and commendations. Each delete is logged. The profile becomes the phone's. Own challenges go outright here. The phone sends its file again with new ids. `users.tokens_from` is when it happened. An access token issued before it is refused.
- **`users.file_started_at`** is when the account's file started: at register, then at each reset. An account from before V8 started its file when it was made.
- **`sync_changes`** lists every change in order. A phone's cursor is the last `seq` it has seen.
- **`sync_batches`** keeps each push's key per player, with the SHA-256 of its changes and the answer it got. The same key with the same changes gets that answer again. With other changes it's refused. Keys go after 30 days.

## The weekly leaderboard

The board is counted in the API, in `board/`, from one week of closes by players who opted in. It isn't stored. The week is the viewer's, from the Monday of their game day. Each player's closes count on their own game days. Lux follows the app's rules: Easy 10, Medium 25, Hard 50, the daily case 1.5 times that with a half rounded up, and the player's own challenges nothing. Only the first 5 closes of each game day count, with one daily case among them. They're ordered by `closed_stored_at`, when the server stored each close, never by a time the phone sent. A tie goes to whoever the server had at that Lux first. Drops don't take Lux off the board. The partial index `cases_closed_week` lets it read one week at a time. Until V6 this was the view `weekly_leaderboard`, which summed every close.
