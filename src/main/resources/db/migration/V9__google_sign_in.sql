-- An account signs in with a password or with Google, never both. A Google account is known by
-- Google's own id for the person, the token's `sub`. Google never gives that id to anyone else. An
-- email can change hands, and register never checks one.
alter table users alter column password_hash drop not null;
alter table users add column google_sub text unique;
alter table users add constraint users_one_way_in check (num_nonnulls(password_hash, google_sub) = 1);

-- Each Google ID token is accepted once. A row is the SHA-256 of a token that was used, kept until
-- the token has run out. It names no account: a token is spent even when the sign-in is refused.
create table used_google_tokens (
    token_hash text        primary key,
    keep_until timestamptz not null
);

create index used_google_tokens_keep_until on used_google_tokens (keep_until);
