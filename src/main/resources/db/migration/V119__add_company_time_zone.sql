-- Fuso horário da empresa para a data de negócio ("hoje"): limites de data futura, maxReceivedOn,
-- data de estornos, aceites, vencimentos e relatórios de caixa. Não altera datas já gravadas.
alter table company add column time_zone varchar(64) not null default 'America/Sao_Paulo';
alter table company add constraint ck_company_time_zone_not_blank check (length(btrim(time_zone)) > 0);
