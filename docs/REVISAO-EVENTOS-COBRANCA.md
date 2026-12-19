# Revisão de eventos de cobrança

Somente PLATFORM_OWNER. A leitura e a nova tentativa usam o contexto autenticado do operador da plataforma.

- GET /api/v1/platform/subscriptions/gateway-events?page=0&size=20 lista eventos FAILED do mais recente ao mais antigo. PageResponse contém items, page, size, totalItems e totalPages. Cada item inclui id, provider, externalEventId, externalChargeId, eventType, occurredAt, receivedAt, status, chargeId e failureReason. O motivo apresentado é uma mensagem controlada. A resposta omite o payload do gateway e detalhes internos de exceção.
- POST /api/v1/platform/subscriptions/gateway-events/{id}/reprocess sem corpo devolve o item atualizado. HTTP 200 com FAILED significa que a pendência permanece. Um evento já processado retorna PROCESSED sem reaplicar a transição. Para RECEIVED aguarde o processamento inicial (409). Um identificador inexistente resulta em 404.

Se chargeId estiver vazio, confira se o lançamento externo deveria mesmo existir na plataforma. A associação exige igualdade de provedor e identificador externo da cobrança. Nunca inferir o vínculo por valor, CPF, nome ou empresa. A fila periódica considera novamente um evento falho quando o vínculo existe e o intervalo de nova tentativa foi cumprido. Eventos sem vínculo deixam de consumir os lotes de novas tentativas. A consulta pontual de cobranças abertas permanece independente.

O reprocessamento usa bloqueio transacional por evento e cobrança, preserva a ordenação temporal e registra o operador e a transição automática na auditoria. Reprocessar não cria outra cobrança.
