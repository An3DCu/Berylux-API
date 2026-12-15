-- Each push carries a key made on the phone. A batch sent again with the same key changes nothing
-- and gets the answer it got the first time. The fingerprint is the SHA-256 of the batch's
-- changes: the same key with different changes is refused. Keys are kept 30 days.
create table sync_batches (
    user_id     uuid        not null references users (id) on delete cascade,
    key         uuid        not null,
    fingerprint text        not null,
    answer      text        not null,
    created_at  timestamptz not null default now(),
    primary key (user_id, key)
);

create index sync_batches_created on sync_batches (created_at);
