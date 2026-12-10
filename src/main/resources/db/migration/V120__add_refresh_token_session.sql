-- Sessão de login: todos os refresh tokens de uma mesma entrada (renovações incluídas) compartilham session_id.
-- O access token leva a sessão (claim sid); o logout revoga o refresh atual e, sem refresh vivo na sessão,
-- o access token deixa de ser aceito na hora, sem esperar os 15 minutos.
alter table refresh_token add column session_id uuid;
update refresh_token set session_id = id;
alter table refresh_token alter column session_id set not null;
create index ix_refresh_token_live_session on refresh_token (session_id) where revoked_at is null;
