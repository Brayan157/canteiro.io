# Verificação da cobrança da plataforma

## Contrato

- A leitura de assinaturas reutiliza `GET /api/v1/platform/companies` e o detalhe da empresa. O painel de cobranças usa a projeção paginada `charge-ledger`. O detalhe de avisos lê a fila existente por cobrança. Consulte o [guia e exemplo](FRONTEND-API-ENDPOINTS.md#217-administração-e-assinatura-da-plataforma--jwt-global) e o [OpenAPI](../postman/canteiro-io.platform-billing.openapi.json).
- `PLATFORM_OWNER` pode consultar as cobranças e os avisos. A situação da cobrança e o nível de acesso efetivo são campos distintos. A aplicação possui geração, envio e retentativa automáticos de avisos, com destinatário derivado da empresa e uma intenção por cobrança e tipo. A API administrativa documentada é de leitura.

## PostgreSQL descartável e capturador de testes

- A suíte dirigida passou com 35 testes. A jornada sintética usou a porta de gateway em teste, criou a cobrança, repetiu a solicitação e o evento confirmado e conferiu a atualização da projeção. Os testes também verificaram autorização, filtro por empresa, paginação e o cálculo de acesso.
- Uma rodada adicional de dois testes passou. O primeiro verificou a exportação dos três endpoints no OpenAPI. O segundo simulou uma confirmação perdida, reconciliou a cobrança, conferiu o retorno do acesso integral e verificou que a cobrança confirmada saiu do lote de reconciliação.
- O teste integrado da fila exercitou o adaptador SMTP com capturador de mensagens, falha induzida, espera de retentativa, nova tentativa bem-sucedida, deduplicação e cancelamento do aviso depois de confirmar a cobrança. O capturador verificou destinatário, valor e vencimento.

## API local e Mailpit

- Em PostgreSQL isolado, a resposta HTTP autenticada encontrou a cobrança sintética `199.00 BRL` em `OVERDUE` e o acesso em `BLOCKED`. O detalhe mostrou `DUE_DATE`, `READ_ONLY`, `DELINQUENT` e `BLOCKED` em `DELIVERED`, com uma tentativa por tipo. O Mailpit capturou quatro mensagens para o destinatário sintético.
- O teste em Chrome usou o bundle local do Frontend e a API de QA. Conferiu login de proprietário, valor, cobrança vencida, bloqueio total, filtro de confirmadas sem resultados e os quatro avisos entregues no painel.
- Um desbloqueio de 15 segundos no mesmo ambiente produziu a sequência `BLOCKED → FULL → BLOCKED` na API administrativa. A cobrança permaneceu `OVERDUE` nas três leituras.

## API de desenvolvimento na porta 8081

- Em 06/12/2026, a instância [http://127.0.0.1:8081](http://127.0.0.1:8081) ainda executava `canteiro-local-api:billing-approval-review-v113`. O OpenAPI servido incluía a consulta de empresas e omitia as três rotas `charge-ledger`.
- A instância passou a executar `canteiro-local-api:platform-charge-ledger-v113`. A atualização substituiu oito classes de cobrança no JAR da imagem anterior. Perfis, configurações, volumes e histórico Flyway foram preservados. O container anterior ficou disponível para reversão com o nome `canteiro-api-before-platform-charge-ledger`.
- [OpenAPI servido](http://127.0.0.1:8081/v3/api-docs), [contrato geral](../postman/canteiro-io.openapi.json) e [recorte testado](../postman/canteiro-io.platform-billing.openapi.json) coincidiram nas três rotas e nos cinco schemas. A comparação entre os contratos servidos antes e depois confirmou a preservação das rotas e dos schemas anteriores.
- Com `PLATFORM_OWNER` e a empresa sintética do seed local, a listagem filtrada, o detalhe da cobrança e a consulta de avisos responderam `200`. A cobrança estava em `OVERDUE`, o acesso em `BLOCKED` e a consulta retornou um aviso. A listagem anônima respondeu `401`.

## Asaas Sandbox

- A consulta inicial retornou `401` com a credencial configurada. A homologação externa de criação, confirmação simulada e sincronização fica pendente de uma credencial válida. Os casos de pagamento descritos aqui usam dados e provedor simulados.
- Na revisão de configuração, o adapter envia `access_token` e aceita apenas a URL oficial de Sandbox e a forma de chave desse ambiente. A chave em `.env` tem o prefixo esperado. A instância Compose de desenvolvimento opera com o adapter desativado. O prefixo identifica o ambiente e o `401` da consulta direta deixa a validade da chave sem confirmação. A causa específica do provedor continua indeterminada. [Autenticação do Asaas](https://docs.asaas.com/docs/authentication-2)

## Cortesia temporária F11

- Decisão de 19/12/2026 para a cortesia sem prazo: ao conceder, as cobranças em aberto ou vencidas são canceladas no provedor e preservadas no histórico. Se o provedor recusar, a concessão não acontece. As perguntas abaixo continuam valendo apenas para uma futura cortesia com data de término.

- Para cada cobrança em aberto no início da vigência, a Diretoria precisa escolher entre exigir conciliação antes de conceder a cortesia, suspender a exigibilidade durante a vigência e registrar um novo vencimento, ou preservar o vencimento original com retomada condicionada a uma decisão explícita. A escolha precisa cobrir cobranças que já estavam vencidas e pagamentos que cheguem durante a cortesia. Preservar o histórico e os eventos do gateway em todos os casos.
- Para expiração e revogação antecipada, a Diretoria precisa definir como determinar o primeiro vencimento após o fim do benefício e se há carência para avisos e restrições. A retomada deve registrar o próximo vencimento de forma auditável e idempotente antes de acionar nova cobrança. O dunning volta a avaliar somente as obrigações explicitamente válidas para a retomada.
- O código atual possui criação pontual pelo gateway e agendamentos para sincronização e inadimplência. A retomada recorrente pertence à F11. [Regras e critérios F11](CODEX-IMPLEMENTATION-BACKLOG.md#fase-11--cortesias-temporárias-de-assinatura)
