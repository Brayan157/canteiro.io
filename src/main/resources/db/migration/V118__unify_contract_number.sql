-- contractIdentifier (API) e reference (tela) passam a representar o mesmo número do contrato.
-- Contratos criados só com contract_identifier ganham o número em reference, usado na tela, PDFs e na checagem de unicidade.
-- Não altera contratos que já têm reference nem apaga contract_identifier.
update contract
set reference = btrim(contract_identifier)
where (reference is null or btrim(reference) = '')
  and contract_identifier is not null
  and btrim(contract_identifier) <> '';

comment on column contract.contract_identifier is
    'Compatibility alias of reference (contract number). New writes keep both columns equal; reference is authoritative.';
