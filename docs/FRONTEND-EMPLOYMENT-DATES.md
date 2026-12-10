# Datas do vínculo na Visão geral e no perfil

Este recorte de RH usa a migração V113 e está ativo na API local `localhost:8081` desde 05/12/2026. Confirme a presença das rotas em `GET /v3/api-docs` de outros ambientes antes de integrar. Cada vínculo mantém seu próprio histórico, inclusive após readmissão.

## Cadastro do vínculo com termo inicial

Use `POST /api/v1/company/workforce/employments` para cadastrar o vínculo e seu primeiro termo na mesma transação. Esse fluxo requer `WORKFORCE.MANAGE_USERS`, `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` e `EMPLOYEES.MANAGE_EMPLOYMENT_TERMS`.

```json
{
  "employeeId": "108c0d41-a553-49cf-91aa-0553d552ce2c",
  "startedOn": "2026-12-04",
  "operationId": "4cf55ee3-41ed-4ad6-a8bc-23de74a17747",
  "contractTerm": {
    "contractType": "FIXED_TERM",
    "plannedEndOn": "2027-05-31"
  }
}
```

Envie uma UUID nova em `operationId` para cada cadastro e reutilize a mesma UUID nos retries do mesmo comando. O cadastro tipado cria vínculo aberto. Use `INDEFINITE` com início e término previsto nulo ou ausente, e `PROBATION` com início e término. Se a validação falhar, o vínculo e o termo são revertidos juntos. O corpo legado sem `contractTerm` continua disponível para cadastro histórico ou quando a modalidade ainda não foi informada.

Use o [contrato de termos](FRONTEND-EMPLOYMENT-CONTRACT-TERMS.md) para ler ou atualizar termos. No `PUT`, confirme a nova data em `plannedEndOn` para `EXTEND`. Um `operationId` opcional identifica retries da mesma revisão, mesma versão esperada e mesmo autor. `MAKE_INDEFINITE` registra a mudança imediatamente em `recordedAt`. O início continua sendo o do vínculo e o modelo atual não guarda uma data jurídica de efeito separada. Agendamento e retroatividade exigem decisão de produto.

## Consulta de perfil e mutações de férias e aviso

Base `/api/v1/company/workforce`.

| Método e caminho | Finalidade |
|---|---|
| `GET /employments?employeeId={id}` | Lista vínculos pelo funcionário. O perfil usa o ID do vínculo correspondente para as demais consultas. |
| `GET /employments/{employmentId}/contract-terms` | Termo atual, situação temporal, início e encerramento do vínculo, `asOf` e revisões. `current` permanece disponível ao paginar o histórico. |
| `GET /employments/{employmentId}/periods/{kind}` | Última revisão de cada período, incluindo cancelados e revogados. |
| `GET /employments/{employmentId}/periods/{kind}/{periodId}/revisions` | Revisões por período, da mais nova para a mais antiga. |
| `PUT /employments/{employmentId}/periods/{kind}/{periodId}` | Cria, corrige ou cancela o período administrativo. |

Use `kind=VACATION` para férias e `kind=NOTICE_PERIOD` para aviso prévio. Escolha uma UUID para `periodId` no cadastro e preserve-a para as revisões. A versão começa em 1 e é independente da versão do vínculo.

| `operation` | Corpo |
|---|---|
| `CREATE` | `expectedVersion: 0`, `startedOn`, `plannedEndOn` e motivo administrativo opcional em `reason`. |
| `UPDATE` | Versão oficial em `expectedVersion`, ambas as datas e motivo obrigatório. |
| `CANCEL` | Versão oficial e motivo obrigatório. Omita as datas. Para aviso, a situação oficial passa a `REVOKED`. |

O resultado direto `200` contém `asOf` e `period`. `202` contém `mode: REQUEST_APPROVAL` e `changeRequestId`. Em `202`, mantenha a leitura oficial e use a aprovação existente. Uma repetição idêntica do mesmo autor conserva a revisão gravada ou o mesmo pedido pendente. Ao receber `409`, recarregue a posição oficial antes de decidir a próxima ação.

Ao alterar um período, as datas incluem início e fim, com início igual ou posterior à admissão. Férias oficiais do mesmo vínculo não podem se sobrepor, inclusive no dia compartilhado. Só pode existir um aviso oficial não revogado por vínculo aberto, mesmo quando seu fim previsto passou. Férias e aviso são fatos administrativos separados e podem coexistir. Nenhuma das duas datas altera a vigência oficial do outro registro. O encerramento explícito continua em `PUT /employments/{employmentId}/end`. Corrija ou cancele férias que ultrapassem a data efetiva de encerramento e revogue um aviso cujo início seja posterior a ela. A data efetiva pode divergir do fim previsto do aviso. Após o encerramento explícito, as revisões desse vínculo ficam disponíveis para consulta.

## Visão geral

`GET /api/v1/company/workforce/employment-dates?kind={kind}&offset=0&limit=20` fornece referência mínima ao funcionário e ao vínculo, categoria, modalidade quando aplicável, início, término planejado e situação oficial. O filtro opcional aceita `CONTRACT_TERM`, `VACATION` ou `NOTICE_PERIOD`. A consulta retorna `asOf`, `timeZone`, `offset`, `limit`, `hasMore` e `items`. Use `offset + limit` para avançar. O limite máximo é 100. As consultas de períodos também usam essa paginação.

- **Termos** incluem o último termo determinado ou de experiência de cada vínculo aberto, sem limite de antecedência. `plannedEndOn: null` com `END_DATE_MISSING` representa termo a prazo legado sem data. Vínculo sem termo retorna `NOT_RECORDED` no perfil. `NO_PLANNED_END` representa indeterminado e aparece somente no perfil.
- **Férias** entram na Visão geral do primeiro ao último dia inclusive, em `IN_PROGRESS`. O perfil também pode retornar `SCHEDULED`, `COMPLETED` após o último dia ou `CANCELLED`.
- **Aviso** entra enquanto o vínculo estiver aberto e o aviso não estiver revogado. Pode aparecer como `SCHEDULED`, `IN_PROGRESS`, `ENDS_TODAY` ou `END_PASSED`. O encerramento explícito faz o perfil retornar `COMPLETED` para o aviso oficial não revogado.
- **Ordenação** por término ascendente, com data ausente por último e desempate estável pelas referências. Vínculos encerrados saem da Visão geral.

A data civil oficial é `LocalDate` calculada pelo relógio do servidor em `America/Sao_Paulo`. O corte muda à meia-noite nesse fuso. Termos e avisos usam `ENDS_TODAY` no fim inclusivo e `END_PASSED` no dia seguinte enquanto seguem abertos. A passagem da data só muda a projeção. O backend não lança desligamento, folha, verbas, prazo legal ou notificação externa a partir dessas datas.

## Permissões e erros

- Termos exigem `EMPLOYEES.VIEW_EMPLOYMENT_TERMS`; gravação exige também `EMPLOYEES.MANAGE_EMPLOYMENT_TERMS`. Para listar vínculos mínimos, também valem `VACATIONS.READ`, `NOTICE_PERIODS.READ` ou `WORKFORCE.MANAGE_USERS`.
- Férias usam `VACATIONS` e avisos usam `NOTICE_PERIODS`. Exigem `READ` para leitura e gravação, além da alçada específica de criação, correção ou cancelamento. Solicitação isolada gera pendência. Permissão direta, ou solicitação com aprovação no mesmo módulo, grava oficialmente. Revisores precisam de `READ` no módulo, da permissão de decisão e das permissões aplicáveis à caixa de aprovação.
- A Visão geral sem filtro inclui apenas categorias autorizadas. Um filtro sem leitura ou a ausência de qualquer categoria autorizada retorna `403`, sem nomes, datas ou contagens. Uma coleção autorizada vazia retorna `200` com `items: []`. Consultas de RH usam `Cache-Control: no-store`.
- Use `400` para rever datas e entradas inválidas, `403` para acesso negado, `404` para vínculo/período ausente no tenant autorizado e `409` para versão ou conflito de estado. A assinatura somente consulta mantém os GETs autorizados e bloqueia mutações.

## Verificação local de 04/12/2026

O Gradle executou 27 testes de workforce, catálogo de permissões e contrato OpenAPI, sem falhas. O Flyway aplicou as 113 migrations em PostgreSQL 17 descartável. O Docker Desktop falhou antes que o Testcontainers pudesse iniciar o banco, por isso a execução usou um PostgreSQL nativo em loopback e a configuração de conexão de teste foi substituída somente em `tmp`. O snapshot [OpenAPI](../postman/canteiro-io.openapi.json) incorpora as seis entradas conferidas com o exportador oficial.

## Ativação em localhost em 05/12/2026

A API local está na imagem `canteiro-local-api:employment-v113`, com JAR SHA-256 `8ac3ae86404dd5e3bec84c91a9500b6072d0e0b775d6b4643dadf32ad5d64199`. A V113 já constava como bem-sucedida no banco local, com checksum `2015788944`, antes da troca do contêiner. O OpenAPI servido confere com as seis entradas e os 15 esquemas do snapshot de RH e conserva as operações anteriores. A Visão geral, férias e aviso retornam `401` em consulta anônima. O contêiner anterior está preservado como `canteiro-api-employment-v113-rollback`. Testes de interface com sessão autenticada dependem de um usuário com as permissões de RH aplicáveis.

## PDFs das revisões de férias e aviso prévio

Base `GET` e `POST`: `/api/v1/company/workforce/employments/{employmentId}/periods/{kind}/{periodId}/revisions/{version}/document`. Use `kind=VACATION` ou `NOTICE_PERIOD`. A versão é a do período, não a do vínculo. Consulte a lista ou o histórico oficial antes de montar a rota.

| Operação | Contrato |
| --- | --- |
| GET | `200` com `id`, `filename`, `contentType`, `sizeBytes` e `createdAt`. `404` para documento ausente ou origem fora do tenant da sessão. |
| POST multipart `file` | `201` ao salvar e `200` para reenvio com bytes idênticos. Outro PDF na mesma revisão retorna `409`. PDF inválido retorna `400`, tamanho superior a 10 MiB retorna `413` e falha de inspeção ou storage retorna `503`. |
| GET `/download` | `200` com PDF e `Cache-Control: no-store`. Use `inline=true` para abrir no navegador. |

Para `VACATION` use o módulo `VACATIONS`. Para `NOTICE_PERIOD` use `NOTICE_PERIODS`. A leitura exige `READ` e `VIEW_PERIOD_DOCUMENT` no módulo correspondente. O envio também exige `MANAGE_PERIOD_DOCUMENT` e sessão com mutação habilitada. A autorização usa o tenant da sessão. O armazenamento é privado e cifrado com a configuração de documentos de contratos, incluindo inspeção obrigatória antes de gravar o arquivo.

Corrigir, cancelar ou revogar um período cria uma nova revisão e mantém o PDF na revisão anterior para consulta autorizada. O anexo usa uma revisão oficial. A aplicação guarda o documento fornecido e não valida assinatura digital. A V115 não introduz descarte automático. A guarda e a eliminação definitiva de documentos de RH seguem a análise de finalidade, prescrição ou decadência e o fluxo de privacidade de F10-05.
