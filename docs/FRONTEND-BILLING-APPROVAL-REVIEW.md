# Revisão de cobrança na central de aprovações

O campo opcional `items[].billingReview` de `GET /api/v1/company/change-requests?module=BILLING&operation=CREATE` resume propostas de criação de cobrança líquida (`entityType=NetBillingInstallment`), inclusive por serviço. A central exige `AUDIT.READ`. O resumo exige também `BILLING.READ` e `BILLING.APPROVE` no tenant da sessão.

Exemplo sintético do campo:

```json
{
  "contractId": "10000000-0000-4000-8000-000000000001",
  "contractName": "Montagem industrial",
  "contractReference": "CT-2026-014",
  "currency": "BRL",
  "dueOn": "2026-12-18",
  "proposedAmount": "150.00",
  "services": [
    {
      "serviceId": "10000000-0000-4000-8000-000000000002",
      "serviceName": "Montagem de tubulação",
      "proposedAmount": "150.00"
    }
  ]
}
```

O backend soma o líquido das alocações guardadas na proposta, inclusive quando várias composições destinam valores ao mesmo serviço. Os valores são textos decimais de duas casas. Use o rótulo **Valor proposto**. A proposta pendente está fora das cobranças, títulos e capacidades comprometidas. Os nomes vêm do cadastro do tenant na consulta. `contractReference` é o **Número do contrato**, vindo de `Contract.reference`, e fica nulo quando o número está ausente.

Quando o campo estiver ausente, use a apresentação genérica existente. Isso cobre outras operações, falta de alçada de leitura ou aprovação, e referências que o backend não consiga confirmar. O resumo não muda as regras de aprovação, o bloqueio de decisão pelo próprio solicitante ou a revalidação de capacidade no momento da aprovação.

Em 06/12/2026, o campo foi confirmado em `http://localhost:8081/v3/api-docs` na imagem `canteiro-local-api:billing-approval-review-v113`. O OpenAPI ativo acrescentou o campo opcional e os dois schemas da projeção. A rota retornou `401` sem sessão. Os testes autenticados com PostgreSQL descartável verificaram permissões, isolamento, o número do contrato e a aplicação oficial após aprovação. O histórico Flyway foi conferido antes e depois da publicação. O contêiner `canteiro-api-before-billing-approval-review-20261205` foi preservado para retorno. [OpenAPI do backend](../postman/canteiro-io.openapi.json)
