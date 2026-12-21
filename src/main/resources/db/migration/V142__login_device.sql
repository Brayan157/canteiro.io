create table login_device (
    session_id uuid primary key,
    user_id uuid not null references app_user(id) on delete cascade,
    device varchar(64) not null,
    signed_in_at timestamptz not null default clock_timestamp()
);
create index ix_login_device_user on login_device(user_id);
