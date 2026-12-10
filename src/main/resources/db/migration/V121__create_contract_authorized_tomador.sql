-- Empresas autorizadas a receber a NF de serviço de um contrato além do cliente final da obra
-- (outra empresa do grupo, filial, gerenciadora). Nunca é apagado: a revogação fica registrada.
create table contract_authorized_tomador (
    id uuid primary key,
    company_id uuid not null references company (id),
    contract_id uuid not null references contract (id),
    final_customer_id uuid not null references final_customer (id),
    justification varchar(500) not null,
    created_by uuid not null references app_user (id),
    created_at timestamp with time zone not null,
    revoked_by uuid references app_user (id),
    revoked_at timestamp with time zone,
    constraint ck_contract_authorized_tomador_justification check (length(btrim(justification)) >= 10),
    constraint ck_contract_authorized_tomador_revocation check ((revoked_at is null) = (revoked_by is null))
);

create unique index ux_contract_authorized_tomador_active
    on contract_authorized_tomador (contract_id, final_customer_id) where revoked_at is null;
create index ix_contract_authorized_tomador_company_contract
    on contract_authorized_tomador (company_id, contract_id);
