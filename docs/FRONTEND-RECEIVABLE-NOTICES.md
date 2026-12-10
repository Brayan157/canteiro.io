# Avisos de cobrança ao cliente final

O detalhe do recebível apresenta o saldo oficial e pode pedir um envio de cobrança ao contato principal do cliente da própria obra. A API determina destinatário, moeda, saldo e vencimento no momento da solicitação e confere esses dados imediatamente antes de tentar o envio. Retenções, créditos, baixas e estornos compõem a posição oficial. Títulos cancelados, renegociados ou sem saldo ficam indisponíveis.

| Operação | Contrato |
|---|---|
| `GET /api/v1/company/receivables/{receivableId}/notices` | `200` com `canSend`, `blockedReason` e `items`, os 50 avisos mais recentes. Exige `RECEIVABLES.READ` e concessão ativa `READ_FINANCIAL` na obra. |
| `POST /api/v1/company/receivables/{receivableId}/notices` | JSON `{ "operationId": "<uuid>" }`. Exige também `RECEIVABLES.SEND_NOTICE`. `201` devolve a tentativa nova. `200` devolve a mesma tentativa quando a operação é repetida. `409` inclui `reason` quando o envio está indisponível. |

O item tem `id`, `status`, `createdAt`, `sentAt`, `currency`, `outstandingAmount` (decimal textual) e `dueOn`. A aplicação deriva o e-mail a partir do único contato ativo marcado como principal para o cliente do título. O histórico guarda o usuário solicitante e a posição financeira da tentativa. Endereço e conteúdo do e-mail não aparecem no histórico.

- `SENDING` representa uma tentativa reservada. `SENT` registra entrega ao transporte SMTP, sem confirmação de leitura ou recebimento na caixa postal.
- `DELIVERY_UNKNOWN` indica que a entrega precisa de confirmação. O mesmo identificador de operação não dispara outro envio. Um aviso inconclusivo bloqueia novos envios automáticos e manuais desse título até existir reconciliação operacional. Uma tentativa ainda em `SENDING` após cinco minutos é exibida como inconclusiva.
- `CANCELLED` indica que o destinatário ou a posição oficial mudou antes do envio.
- `blockedReason` informa `NO_SEND_PERMISSION`, `CHANNEL_DISABLED`, `NO_OUTSTANDING_BALANCE`, `PRIMARY_CONTACT_UNAVAILABLE`, `DELIVERY_IN_PROGRESS` ou `DELIVERY_UNCERTAIN`. As rotas devolvem `404` para títulos externos ou obra sem alcance financeiro.

A migration V116 adiciona o catálogo `RECEIVABLES.SEND_NOTICE` e o histórico. O papel protegido do dono passa a reconhecer a alçada conforme o catálogo e nenhuma permissão é atribuída automaticamente a outros papéis. As rotas usam `NotificationPort`. Em desenvolvimento, o canal fica desabilitado por padrão e pode ser habilitado com `RECEIVABLES_NOTICES_EMAIL_ENABLED=true` apontando para o transporte de teste autorizado.

## Verificação de 8 de dezembro de 2026

Passaram seis testes unitários e três testes de integração no PostgreSQL 17 do Testcontainers. Um título de USD 100,00 com USD 25,00 recebidos produziu um aviso de USD 75,00. A integração confirmou a concessão financeira da obra, resposta inicial `201`, repetição com `200`, persistência do histórico e bloqueio de nova tentativa após `DELIVERY_UNKNOWN`. Os testes substituíram o transporte de e-mail por um mock. O OpenAPI foi extraído do Spring e confirmou ambas as operações e o corpo obrigatório `operationId`.