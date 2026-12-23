# EPI e almoxarifado — entrega 1

Contrato de `/api/v1/company/ppe`: almoxarifados, cadastro de EPIs, contagem, compra por lote e saldo. O produto e as próximas entregas estão no `docs/EPI.md` do frontend. Schemas exatos: [OpenAPI](../postman/canteiro-io.openapi.json).

**Estado em 22/12/2026:** código e testes na branch `epi`. Não publicado, não juntado à `main` e sem a V150 em banco persistente. O número da migration é provisório.

## Permissões

| Código | Libera |
|---|---|
| `PPE.READ` | Consultar. As demais exigem esta |
| `PPE.MANAGE_PPE_CATALOG` | Almoxarifados, EPIs e estoque mínimo |
| `PPE.MANAGE_PPE_PURCHASES` | Registrar e cancelar compra, listar fornecedores |
| `PPE.ADJUST_PPE_STOCK` | Contagem inicial e contagem |
| `PPE.VIEW_PPE_COSTS` | Ver valores. Sem ela, os campos de dinheiro vêm nulos |
| `PPE.ACCESS_ALL_WAREHOUSES` | Todos os almoxarifados. Sem ela, só os de obras com `work_access_grant` de leitura |

Criar a conta a pagar exige também `PAYABLES.CREATE_DIRECT` ou `REQUEST_CREATE`. Recurso fora do alcance responde `404`.

## Rotas

| Rota | Uso |
|---|---|
| `GET /works`, `GET /suppliers?search=` | Opções mínimas (id e nome) |
| `GET/POST /warehouses`, `PUT /warehouses/{id}` | Almoxarifado; edição com `expectedVersion` |
| `GET/POST /items`, `PUT /items/{id}`, `PUT /items/{id}/minimum-stock` | EPI, tamanhos e mínimo (`minimumQuantity` nulo remove) |
| `POST /warehouses/{id}/initial-counts` | Entrada sem valor do que já existia; `204` |
| `POST /warehouses/{id}/counts` | Contagem; `expectedQuantity` diferente do saldo atual responde `409 PPE_STOCK_CHANGED` |
| `GET /stock`, `/stock/below-minimum`, `/stock/movements` | Saldo por lote e dono do custo, mínimo e histórico |
| `GET/POST /purchases`, `GET /purchases/{id}` | Compra; `201` na criação e `200` no reenvio igual |
| `POST /purchases/{id}/payment`, `POST /purchases/{id}/cancel` | Completar o pagamento; cancelar com motivo |

## Regras

- O saldo é a soma de movimentações imutáveis e não fica negativo. Não há etapa de aprovação no estoque (decisão do usuário, 22/12/2026).
- Toda gravação de estoque e compra usa `operationId`. O mesmo pedido não duplica; pedido diferente com a mesma chave responde `409 PPE_OPERATION_CONFLICT`.
- Pagamento: `PAID`, `TO_PAY`, `EXISTING` ou ausente (aguardando financeiro). Compra e conta são gravadas juntas. Com aprovação, a compra e o estoque valem e a conta fica `AWAITING_APPROVAL`.
- `costWorkId` define o escopo do título: com obra, `WORK`; sem obra, `COMPANY`. A categoria financeira ativa de código `EPI`, se existir, é aplicada.
- Frete e desconto são divididos pelo valor dos itens, fechando os centavos.
- Cancelar exige lote sem saída e conta sem pagamento. A conta criada pela compra é cancelada junto e pede `PAYABLES.CANCEL_DIRECT`. A conta que já existia só é desligada.
- O resultado da obra ainda usa a data de lançamento do título. A data da compra passa a valer na entrega 3.
- `deliveryBlock` marca lote que não pode ser entregue: CA vencido na compra ou validade do fabricante vencida.
