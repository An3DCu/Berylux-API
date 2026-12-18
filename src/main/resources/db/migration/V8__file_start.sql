-- When the account's file started: at register, then again at each reset. A phone keeps the last
-- one it saw. A different one at sign-in means another phone started the file over.
alter table users add column file_started_at timestamptz;

-- An account from before this migration started its file when it was made.
update users set file_started_at = created_at;

alter table users alter column file_started_at set not null;
alter table users alter column file_started_at set default now();
