-- A reset starts the account's file over from a phone, and signs every other phone out at once.
-- An access token issued before tokens_from is refused, though it hasn't expired. Null until the
-- account's first reset.
alter table users add column tokens_from timestamptz;
