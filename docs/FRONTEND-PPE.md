# EPI e almoxarifado — entregas 1 e 2

Contrato de `/api/v1/company/ppe`: almoxarifados, cadastro de EPIs, contagem, compra por lote, saldo, entrega, troca, devolução, assinatura e ficha. O produto e as próximas entregas estão no `docs/EPI.md` do frontend. Schemas exatos: [OpenAPI](../postman/canteiro-io.openapi.json).

**Estado em 22/12/2026:** código e testes na branch `epi`. Não publicado, não juntado à `main` e sem a V150 em banco persistente. O número da migration é provisório.

**Entrega 2 em 23/12/2026:** código e testes na branch `epi`, com a V152 (número provisório) só em banco temporário.

## Permissões

| Código | Libera |
|---|---|
| `PPE.READ` | Consultar. As demais exigem esta |
| `PPE.MANAGE_PPE_CATALOG` | Almoxarifados, EPIs e estoque mínimo |
| `PPE.MANAGE_PPE_PURCHASES` | Registrar e cancelar compra, listar fornecedores |
| `PPE.ADJUST_PPE_STOCK` | Contagem inicial e contagem |
| `PPE.DELIVER_PPE` | Entregar, trocar, receber, cancelar, assinar, recibo e pessoa de fora |
| `PPE.EXPORT` | Ficha em PDF da pessoa e da obra |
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
| `GET /people`, `/people/{personType}/{personId}`, `.../handovers` | Quem recebe (`EMPLOYEE` ou `EXTERNAL`), o que está com a pessoa e o histórico |
| `POST /external-people`, `PUT /external-people/{id}` | Diarista ou terceirizado; `PUT` completo com `expectedVersion` |
| `POST /handovers`, `GET /handovers/{id}`, `POST /handovers/{id}/cancel` | Entrega, troca e devolução em um ato; `201` na criação e `200` no reenvio igual |
| `POST/GET /handovers/{id}/signature` | Multipart `method` (`DRAWN` ou `PAPER`) e `file`. Leitura com `no-store` |
| `GET /handovers/{id}/receipt/pdf` | Um ato para imprimir e assinar |
| `GET /returns/awaiting-cleaning`, `POST /returns/{id}/resolve` | Conferir o que voltou bom: `RESTOCKED` ou `DISCARDED`; `204` |
| `GET /people/{personType}/{personId}/sheet/pdf`, `GET /works/{id}/sheets/pdf` | Ficha. `content=CURRENT` (padrão) traz só o que está com a pessoa hoje; `COMPLETE` traz o histórico e aceita `from` e `through`, juntos ou ausentes |
| `PUT/GET/DELETE /items/{id}/photo` | Foto do EPI, JPEG ou PNG até 8 MiB |

## Regras

- O saldo é a soma de movimentações imutáveis e não fica negativo. Não há etapa de aprovação no estoque (decisão do usuário, 22/12/2026).
- Toda gravação de estoque e compra usa `operationId`. O mesmo pedido não duplica; pedido diferente com a mesma chave responde `409 PPE_OPERATION_CONFLICT`.
- Pagamento: `PAID`, `TO_PAY`, `EXISTING` ou ausente (aguardando financeiro). Compra e conta são gravadas juntas. Com aprovação, a compra e o estoque valem e a conta fica `AWAITING_APPROVAL`.
- `costWorkId` define o escopo do título: com obra, `WORK`; sem obra, `COMPANY`. A categoria financeira ativa de código `EPI`, se existir, é aplicada.
- Frete e desconto são divididos pelo valor dos itens, fechando os centavos.
- Cancelar exige lote sem saída e conta sem pagamento. A conta criada pela compra é cancelada junto e pede `PAYABLES.CANCEL_DIRECT`. A conta que já existia só é desligada.
- O resultado da obra ainda usa a data de lançamento do título. A data da compra passa a valer na entrega 3.
- `deliveryBlock` marca lote que não pode ser entregue: CA vencido na compra ou validade do fabricante vencida.

## Regras da entrega 2

- **`used`** separa o material devolvido e higienizado do novo. Faz parte da identidade do saldo em estoque, contagem e entrega; ausente significa novo.
- **`previousItems`** registra o que a pessoa já tinha: sem almoxarifado, sem estoque e sem misturar com `deliveries` ou `returns`.
- Material comprado para uma obra só sai para ela (`PPE_COST_WORK_MISMATCH`). Lote com `deliveryBlock` não sai (`PPE_LOT_BLOCKED`).
- `LOST` só combina com o motivo `LOSS`. `RETURNED` exige almoxarifado e só vira saldo depois de conferido.
- Cancelar recusa se um item do ato já foi devolvido em outro (`PPE_HANDOVER_HAS_RETURNS`) ou se o usado já saiu de novo (`PPE_RETURN_ALREADY_USED`).
- Assinatura `DRAWN` é PNG não vazio até 512 KiB e definitiva (`PPE_ALREADY_SIGNED`). `PAPER` é JPEG, PNG ou PDF até 8 MiB e pode ser substituída.
- A ficha mostra nome, matrícula, função, admissão e local de trabalho. Não mostra CPF, carteira de trabalho, salário, saúde, valores nem atos cancelados. A folha em papel não é copiada para ela.
- Sem `ACCESS_ALL_WAREHOUSES`, `workId` é obrigatório e limitado às obras liberadas.
