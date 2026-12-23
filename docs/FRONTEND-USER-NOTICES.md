# Avisos por pessoa — sininho e resumo por e-mail

Primeira etapa: 22/12/2026, migration V147. Segunda etapa (aprovações, obras, medições a cobrar e cobranças sem nota): 22/12/2026, migration V151, testada só em banco temporário. Aplicar migration e ligar em cada ambiente exige autorização própria.

## Quem recebe

A permissão atual da pessoa decide, na geração, no envio e em cada consulta. Perdeu a permissão, o aviso some da lista e não sai por e-mail. Não há papéis fixos: o dono recebe tudo porque tem todas as permissões.

| `topic` | Permissão | `kind` | Antecedência em dias |
|---|---|---|---|
| `CONTRACT_END` | `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` | `PROBATION_END`, `FIXED_TERM_END` | 15, 7 e 1 |
| `VACATION` | `VACATIONS.READ` | `VACATION_START` / `VACATION_RETURN` | 7 / 1 (véspera da volta) |
| `HEALTH` | `EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH` | `ASO_EXPIRY`, `EXAM_EXPIRY` | 30, 7 e no dia |
| `TRAINING` | `EMPLOYEES.VIEW_TRAINING_RECORDS` | `TRAINING_EXPIRY` | 30, 7 e no dia |
| `PAYABLE` | `PAYABLES.READ` | `PAYABLE_DUE` | 3 e no dia |
| `RECEIVABLE` | `RECEIVABLES.READ` | `RECEIVABLE_OVERDUE` | uma vez, depois de vencer |
| `APPROVAL` | `AUDIT.READ` e poder aprovar a área do pedido | `APPROVAL_PENDING` | na manhã seguinte ao pedido |
| `WORK` | `WORKS.READ` | `WORK_COMPLETION` | 15, 7 e uma vez depois de atrasar |
| `MEASUREMENT_BILLING` | `MEASUREMENTS.READ` e `BILLING.READ` | `MEASUREMENT_UNBILLED` | 3 dias depois do aceite |
| `INVOICE` | `BILLING.READ` e `INVOICES.READ` | `INVOICE_MISSING` | 3 dias depois de criada |

- O funcionário ligado a um usuário (`employee.user_id`) não recebe aviso de gestão sobre si mesmo.
- Pedidos: exige `AUDIT.READ`, que abre a lista, e `APPROVE` na área. Férias, aviso prévio e Diário exigem também `READ` da área; o Diário exige ainda liberação de leitura e aprovação naquela obra. Quem pediu nunca recebe. O aviso traz quem pediu e a área, sem o conteúdo da proposta.
- Obras: só `ACTIVE` com conclusão prevista, como no quadro da Visão geral.
- Medições: um aviso por versão aceita com valor ainda a cobrar, pela mesma regra oficial das origens a cobrar do contrato.
- Cobranças: `OPEN` com pelo menos um serviço inteiro sem nota registrada. Nota cancelada não conta. O dia da criação usa o fuso da empresa.
- Contas valem para a empresa inteira, como nas telas atuais. Não há limite por obra neste recorte.
- Empresa inativa, bloqueada ou com assinatura encerrada não gera nem envia. Somente consulta continua recebendo.

## Rotina da manhã

- Segunda a sexta, a partir das 7h de São Paulo. As repetições até 11h50 só retomam falhas.
- Na sexta, os prazos contam também sábado e domingo, exceto nos avisos de atraso ou contados depois de uma data. Não há calendário de feriados.
- Lançamento atrasado recebe só a antecedência mais próxima já alcançada, uma vez.
- `user_notice` guarda apenas a referência do prazo. Nome e texto vêm da origem na hora. Conta paga, documento renovado e prazo corrigido saem da lista; uma data nova gera aviso novo.
- Um e-mail por pessoa por dia, no máximo. Marcação e envio ficam na mesma transação: falha no SMTP volta para o próximo ciclo.
- O e-mail não traz valores. ASO e exames saem como “Documento de funcionário”, sem nome e sem tipo.

Configuração: `USER_NOTICES_COMPANIES` (vazio desliga; IDs separados por vírgula; `*` liga todas) e `USER_NOTICES_APP_URL` (link no e-mail).

## Rotas

Empresa e pessoa vêm da sessão. Respostas de consulta usam `no-store`.

| Método | Rota | Contrato |
|---|---|---|
| GET | `/api/v1/company/notices?offset=0&limit=20` | `limit` até 100. `enabled=false` quando a empresa está desligada. `unreadCount` e `total` cobrem toda a lista visível. Um item por prazo, do mais recente ao mais antigo. |
| POST | `/api/v1/company/notices/{noticeId}/read` | `204`, idempotente. Aviso de outra pessoa ou não visível: `404`. |
| POST | `/api/v1/company/notices/read` | `204`. Marca todos os visíveis. |
| GET | `/api/v1/company/notices/preferences` | Só assuntos permitidos. O e-mail começa ligado. |
| PUT | `/api/v1/company/notices/preferences/{topic}` | `{"emailEnabled": false}`. Assunto sem permissão: `403`. Não afeta o sininho. |

`targetId` é o funcionário nos avisos de equipe, o título nas contas, ou o pedido, a obra, a medição ou a cobrança. `contractId` vem só em `INVOICE_MISSING`, para abrir a cobrança. `dueOn` é a data de referência: vencimento, pedido, aceite ou criação. Ler um aviso não resolve a pendência. Em acesso somente consulta, POST e PUT continuam bloqueados pelo filtro da assinatura.
