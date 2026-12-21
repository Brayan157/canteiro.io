# Licenças de acesso da assinatura

A partir de V139, user_limit positivo define capacidade e nulo significa ilimitado. Os contratos anteriores preservam seu acesso. O proprietário da plataforma pode alterar a capacidade de novas contratações. A assinatura guarda a capacidade de cada item, e a troca de plano guarda a nova condição a partir da data efetiva. Trocar apenas a periodicidade preserva a capacidade contratada. Em combinações vale a maior capacidade, inclusive ilimitada.

Um usuário da empresa ocupa uma licença mesmo com convite pendente ou bloqueio temporário. Desativar o vínculo de acesso libera a vaga, sem apagar o histórico. A conta de suporte e funcionários sem login não ocupam licença. O trigger PostgreSQL serializa por empresa a reserva e reativação, com erro 409 USER_LIMIT_REACHED. A cortesia vigente admite limite personalizado, com motivo e auditoria. Não se pode reduzir a capacidade de cortesia ou convertê-la para um plano menor que a ocupação.

## Contrato REST em /api/v1

- GET /catalog/licenses retorna lista de planId e userLimit dos planos ativos.
- GET /platform/plans/licenses inclui inativos para o proprietário da plataforma.
- PUT /platform/plans/{planId}/licenses recebe userLimit e reason, devolve planId e userLimit.
- GET /company/subscription/licenses exige leitura de COMPANY na própria empresa, retorna usedUsers, userLimit e customized.
- GET /platform/companies/{companyId}/licenses exige proprietário da plataforma e retorna o mesmo contrato de uso.
- PUT /platform/companies/{companyId}/licenses recebe userLimit, reason e customized. Use false para restaurar a capacidade contratada. Retorna o uso atualizado.

Em alterações, reason tem 1 a 250 caracteres. Informar userLimit nulo só para acesso ilimitado ou restauração. O servidor continua aplicando as permissões de usuário e as restrições de assinatura separadamente.
