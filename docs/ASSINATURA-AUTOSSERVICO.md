# Autosserviço da assinatura da empresa

## Cinco planos por acessos · 21/12/2026

A V139 registra capacidade e reserva vagas no banco. A V142 registra sessões. A V143 permite entrada anual. A V144 autoriza upgrade anual. Aplicar [o catálogo](../deploy/planos-lancamento.sql) explicitamente após as migrações, com ON_ERROR_STOP. Reexecução preserva cadastros anteriores e recusa divergências nos cinco códigos. O perfil local pode manter ofertas de demonstração. Consulte [licenças](LICENCAS-DE-ACESSO.md), [sessões](SESSOES-DISPOSITIVOS.md) e [medição de armazenamento](../deploy/monitoramento/README.md).

Em /api/v1, GET /catalog publica amount e annualAmount. GET /catalog/licenses associa planId e userLimit. POST /onboarding/companies admite billingPeriod MONTHLY (padrão) ou ANNUAL e expectedAmount referente ao ciclo. POST /platform/companies/courtesy exige motivo. GET /company/subscription/licenses devolve usedUsers, userLimit e customized. A gestão de limites exige proprietário da plataforma. CHANGE_PLAN aplica o proporcional do ciclo e CHANGE_PERIOD agenda a periodicidade. A API revalida a capacidade ao confirmar uma cotação. Uma alteração entre prévia e confirmação exige nova consulta.

## Escopo

O titular ativo com vínculo de proprietário e papel protegido ativo pode confirmar um upgrade imediato ou agendar o cancelamento. A API exige COMPANY.READ e acesso FULL para a escrita. O filtro de inadimplência continua em vigor. O funcionário com COMPANY.READ conserva a consulta existente de faturas, porém não recebe ofertas, histórico do titular ou permissão de alteração. Não há fila de aprovação manual nem permissão nova para o suporte.

## Contrato da API

`GET /api/v1/company/subscription` continua mostrando plano, mensalidade e as 36 últimas cobranças. `GET /api/v1/company/subscription/requests` devolve canManage para upgrade, canCancel para cancelamento, periodStart, periodEndExclusive, cancelOn, offers e requests. Datas são ISO, instantes UTC e dinheiro BRL decimal textual com dois dígitos. Uma oferta identifica planId ou bundleId, name, plans, monthlyAmount, proratedAmount e quoteId. As respostas não devem ser armazenadas em cache.

Envie JSON para `POST /api/v1/company/subscription/requests`. Os UUIDs e datas abaixo são ilustrativos. Use as referências devolvidas pela API na última consulta.

```json
{"subscriptionId":"81785e50-bdc7-4809-9805-d9860ad2e9da","type":"CHANGE_PLAN","confirmed":true,"quoteId":"a1ff7f63-742e-47d3-937f-806a846ee2bd"}
```

```json
{"subscriptionId":"81785e50-bdc7-4809-9805-d9860ad2e9da","type":"CANCEL","confirmed":true,"periodEndExclusive":"2027-01-15"}
```

O sucesso é 200 com a operação gravada. O histórico registra id, subscriptionId, type, requestedAt, effectiveOn, planName, plans, monthlyAmount, proratedAmount e chargeId. Cancelamento tem planos vazios, preço e cobrança nulos e valor proporcional zero. A tela deve atualizar as duas consultas após sucesso. Dados incompletos retornam 400, falta de acesso 403, assinatura alheia 404 e oferta ou período desatualizados 409. Após erro ambíguo, releia o histórico antes de tentar outra operação.

## Decisões financeiras

A V127 guarda as operações em histórico imutável e não altera a fotografia inicial da contratação. A última mudança de plano identifica o preço vigente, a composição e os recursos preservados. Planos e pacotes usam preços ativos do catálogo público. A troca exige aumento estrito da mensalidade, composição diferente e preservação dos recursos ativos da composição anterior e dos recursos congelados no último upgrade. Planos originais sem mapeamento de recursos dependem do critério de preço e da composição. O titular não pode alterar as permissões ou os limites dos funcionários por esta operação.

A cotação inclui titularidade da assinatura pela empresa, valor vigente, data, período, oferta, recursos e proporcional. Na confirmação, a API bloqueia a empresa e reavalia as condições. O servidor calcula o valor devido usando a diferença mensal multiplicada pelos dias restantes, incluindo hoje, dividida pelos dias do período e arredondada em centavos por HALF_UP. O teste gratuito mantém a data original de término e não gera cobrança proporcional. A diferença positiva usa a porta de pagamento com referência determinística de upgrade. As operações e a auditoria são transacionais no banco. Uma transação SQL não torna o provedor externo atômico. Falhas de comunicação exigem reconciliação pela referência antes de uma nova tentativa.

O período pago se baseia em mensalidade CONFIRMED com chave exata subscription-cycle-{assinatura}-AAAA-MM e dia de início ancorado no término do trial, ajustado ao último dia do mês. Um vencimento deslocado para dar prazo de pagamento não altera o período. Sem cobertura comprovada, a API não inventa datas. A última data de acesso é a véspera de periodEndExclusive. Meses seguintes já pagos e contíguos prolongam o prazo de cancelamento. O upgrade não é ofertado quando a mensalidade seguinte já foi emitida. Uma renovação pendente exige cancelamento confirmado pelo gateway antes de agendar o término. Dívidas anteriores e regras de inadimplência permanecem vigentes. O histórico bloqueia novas operações após o agendamento e a V128 registra a execução do término.

## Ensaio local

Com Java 21, Docker e PostgreSQL descartável, execute em PowerShell.

```powershell
$env:SUBSCRIPTION_EXPORT='true'
.\gradlew.bat --offline -PbuildOutputDir=build/subscription-self --project-cache-dir .gradle/subscription-self test --tests '*SubscriptionBillingApiIntegrationTest'
```

O contrato local é exportado para build/subscription-self/openapi.json. O ensaio usa pagamentos simulados. A URL da instância ativa e o comportamento publicado precisam ser conferidos durante uma implantação autorizada.

## Plano anual (V129)

Decisões do usuário em 15/12/2026. O preço anual é opcional e cadastrado no catálogo em `annualAmount` (planos e pacotes, `plan_price`/`plan_bundle_price.annual_amount`). Item sem preço anual não é oferecido no anual. O catálogo público passa a devolver `annualAmount`.

- Mensal → anual: oferta `requestType=CHANGE_PERIOD`, `billingPeriod=ANNUAL`, para a composição atual e para composições de mensalidade maior que preservem os recursos. Começa em `startsOn`, que é o `periodEndExclusive` do período já pago ou do teste. Não há proporcional nem crédito. A primeira anuidade usa a chave `subscription-annual-{assinatura}-AAAA-MM` e vence nessa data pelo valor anual cheio. Uma mensalidade seguinte já emitida e pendente é cancelada no gateway, como no cancelamento.
- Anual → mensal: a opção de retorno ao mensal é `CHANGE_PERIOD`/`MONTHLY` da mesma composição. O preço é o mensal do catálogo, ou o registrado na troca quando o item saiu do catálogo. A troca começa no fim exclusivo do anual, e a mensalidade começa nesse dia. Desde a V144 também há upgrade dentro do ciclo anual pelo saldo proporcional.
- Cancelamento no anual: `periodEndExclusive` é o fim do anual. O acesso continua até a véspera e não há reembolso. Uma renovação anual já emitida é cancelada no gateway pela chave anual.

`GET /requests` devolve também `billingPeriod` (em vigor hoje), `scheduledBillingPeriod` e `scheduledChangeOn`. As ofertas trazem `requestType`, `billingPeriod`, `annualAmount` e `startsOn`. O histórico traz `billingPeriod` e `annualAmount`. Envie o `type` igual ao `requestType` da oferta. Com uma troca de periodicidade agendada, novas trocas devolvem 409. O cancelamento continua permitido. `GET /company/subscription` e o detalhe da empresa na plataforma informam `billingPeriod` e `annualAmount`. As condições em vigor (preço, composição, periodicidade) são as da última troca de plano ou de periodicidade com `effective_on` até a data. O ciclo de faturamento usa as condições da data de início do ciclo.

Limite conhecido: se a plataforma cancelar manualmente a primeira anuidade, o ciclo não a reemite pela mesma chave. Trate esses casos pela administração de cobranças.
