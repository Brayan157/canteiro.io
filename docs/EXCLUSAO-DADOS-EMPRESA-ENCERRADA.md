# Encerramento de assinatura: consulta por 90 dias e exclusão dos dados

Decisão do usuário em 15/12/2026: depois do encerramento, a empresa consulta e exporta os dados por 90 dias. Passado o prazo, os dados operacionais são apagados de forma definitiva.

## Linha do tempo

| Quando | Acesso (`/auth/me` → `access`) | O que acontece |
|---|---|---|
| Encerramento registrado (`subscription_termination`) | `ENDED_READ_ONLY`, `dataDeletionOn` = encerramento + prazo | Só leitura (GET/HEAD/OPTIONS). Escrita: 403 com o motivo. Mensalidade atrasada não muda mais o nível. |
| A partir de `dataDeletionOn` | `BLOCKED` | `CompanyDataPurgeScheduler` (a cada 6 h) apaga os dados e anonimiza os usuários. |
| Depois da exclusão | sem login | Os usuários exclusivos da empresa ficam `INACTIVE`, com e-mail `removido-<id>@removido.invalid` e sem sessões. |

O prazo vem de `PLATFORM_SUBSCRIPTION_DATA_RETENTION_DAYS`: o padrão é 90 e o mínimo é 30. Ao mudá-lo, atualize os termos e a política de privacidade.

## O que fica e o que sai

- **Ficam** os dados do próprio Canteiro:
  - `company`, que fica inativa e sem logo;
  - `subscription*`, `platform_charge*` e `platform_gateway_customer`;
  - `trust_unlock`, `company_subscription_access` e `company_onboarding_plan_selection`;
  - `company_user`, citado nos pedidos de cancelamento;
  - `audit_event`, anonimizado (ver abaixo);
  - `company_data_purge`, o registro da própria exclusão;
  - a pasta `platform-charges/{empresa}/`, com os comprovantes de mensalidade.
- **Saem** todas as outras tabelas com `company_id`, inclusive as que forem criadas no futuro. Também saem:
  - `role_permission` dos papéis da empresa;
  - os tokens dos usuários.
- A ordem de exclusão é calculada pelas chaves estrangeiras do banco. As chaves adiáveis, como diário → revisão atual, são conferidas só no fim da transação.
- **Arquivos** saem do armazenamento principal e também do armazenamento separado de ASO. As pastas apagadas são:
  - `companies/{c}/`;
  - `{c}/`;
  - `invoices/{c}/`;
  - `measurements/{c}/`;
  - `payables/{c}/`;
  - `payables/supplier-invoice/{c}/`;
  - `receivable-settlements/{c}/`.

  `deleteByPrefix` só aceita uma pasta que termina no ID da empresa. Os arquivos são apagados depois do commit. Se falharem, `files_deleted_at` fica nulo e o próximo ciclo tenta de novo.
- **Cópias de segurança** não são editadas: a exclusão vale nelas quando elas vencem (30 dias, `deploy/LEIA-ME.md`, seção Backup). Se um backup anterior à exclusão for restaurado, a empresa volta, mas a rotina a exclui de novo na rodada seguinte: o encerramento continua registrado e não há linha em `company_data_purge` no banco restaurado.

## Auditoria anonimizada

Os registros de auditoria ficam, mas sem conteúdo pessoal:

- **Módulos operacionais** (todos, exceto `PLATFORM` e `COMPANY`): ficam autor (ID técnico), tipo de autor, ação, módulo, entidade (tipo e ID), data, origem e correlação. Saem dados antes e depois, metadados, nome e referência da entidade, resumo e nome do autor usuário da empresa.
- **Entradas no sistema** (`SECURITY`/`LOGIN`): o IP fica nos metadados até a entrada completar 6 meses, prazo do art. 15 do Marco Civil da Internet. O nome do autor sai na exclusão. Depois do prazo, o ciclo seguinte da rotina apaga o IP. Empresas ativas não são alteradas.
- **`PLATFORM` e `COMPANY`** (assinatura, mensalidades): o conteúdo fica como prova da relação comercial. Sai só o nome dos usuários anonimizados.

A V131 troca a função `prevent_audit_event_mutation`. Na transação de exclusão, ela aceita apenas esvaziar esses campos. Apagar um registro ou alterar autor, ação, data, módulo, entidade ou origem continua proibido, inclusive dentro da exclusão (coberto pelo teste).

## Gatilhos de imutabilidade

A migration V130 recria os 29 gatilhos de histórico das tabelas da empresa com `WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')`.

Só a transação de exclusão liga essa variável, com `set_config(..., true)`, que vale apenas dentro da transação. Fora dela, a proteção continua igual. O teste `CompanyDataPurgeIntegrationTest` confere três coisas:
- um DELETE comum continua barrado;
- outra empresa não é tocada;
- toda tabela nova com `company_id` precisa estar em `RETAINED_TABLES` ou ser apagada.

## Pendências

- Exportação completa sob pedido: por enquanto é manual, pedida pelo canal privacidade@ do domínio.
- O teste de integração cobre o armazenamento local. Antes do lançamento, confirmar no ensaio a exclusão em S3/R2 (`DeleteObjects` em lotes de 1.000).
- A V130 ainda não foi aplicada ao banco local persistente.
