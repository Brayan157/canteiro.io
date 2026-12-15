# PRE3 — Concorrência financeira local em 14/12/2026

Escopo das decisões F02-09/10, F05-13/32 e F06-07/13. Apenas testes com dados sintéticos. O perfil test usa PostgreSQL 17 Alpine por Testcontainers, porta dinâmica e Flyway. MockMvc exercita a cadeia HTTP em processo com JWT de teste. O gateway e o transporte SMTP são simulados.

## Resultado medido

Gradle terminou com sucesso em 5 min 05 s. Os seis XMLs JUnit registraram oito testes, zero falhas, zero erros e zero ignorados. O cenário multiempresa levou 8,253 s com preparação e conferências. O cenário de recuperação levou 0,361 s.

| Lote | Duração | Respostas HTTP |
| --- | ---: | --- |
| 16 tentativas de baixa | 442 ms | 4 × 201, 4 × 200, 4 × 403 e 4 × 404 |
| 16 tentativas de estorno | 298 ms | 4 × 201 e 12 × 409 |

Cada título de 25,00 terminou com duas linhas, pago 0,00 e aberto 25,00 após a repetição tardia. Na NF, operações concorrentes acima do limite retornaram 201 e 409. A repetição da mesma intenção retornou 201 e 200 com uma baixa e uma operação. A indisponibilidade simulada do gateway preservou o bloqueio. A confirmação liberou o acesso e o atraso reprocessado não regrediu a cobrança. Os três testes de aviso passaram, inclusive a repetição após falha SMTP.

Não houve divergência funcional nos cenários executados. Em tentativa anterior com a configuração padrão, sete testes ficaram impedidos por timeout ao iniciar PostgreSQL e um passou. A compilação também chegou a parar por imports ausentes em MonitoringIntegrationTest. O arquivo foi corrigido na árvore compartilhada e entrou na compilação final sem alteração da equipe PRE3. Não houve execução da suíte completa nem ensaio prolongado.

## Como reproduzir

A configuração temporária substitui apenas a classe de inicialização do contêiner no build PRE3. Usa tmpfs de 256 MiB por banco e prazo de prontidão de cinco minutos. Na raiz do backend, com o JDK 21, o Docker local e as dependências em cache, executar em PowerShell.

```powershell
$dir = 'build/pre3/overrides'
New-Item -ItemType Directory -Force $dir | Out-Null
$src = Get-Content 'src/test/java/com/renovar/canteiro/io/TestcontainersConfiguration.java' -Raw
$src.Replace('.withDatabaseName(', '.withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw,size=256m"))
    .withStartupTimeout(java.time.Duration.ofMinutes(5))
    .withDatabaseName(') | Set-Content "$dir/TestcontainersConfiguration.java"
@"
allprojects {
    afterEvaluate { p ->
        p.sourceSets.test.java.srcDir('build/pre3/overrides')
        p.tasks.named('compileTestJava') {
            exclude '**/io/TestcontainersConfiguration.java'
        }
    }
}
"@ | Set-Content build/pre3/timeout.gradle
$env:JAVA_HOME="$HOME/.jdks/ms-21.0.12"; .\gradlew.bat --offline -PbuildOutputDir=build/pre3 --project-cache-dir .gradle/pre3 --max-workers=2 test --tests '*Pre3SettlementLoadIntegrationTest.isolatesConcurrentPaymentsAndReversals' --tests '*Pre3GatewayRecoveryIntegrationTest' --tests '*ManualInvoiceSettlementApiIntegrationTest.preventsConcurrentExcessAndDuplicateIntent' --tests '*PlatformChargeNoticeDeliveryPersistenceIntegrationTest' --tests '*PaymentReconciliationIntegrationTest' --tests '*PayableApiIntegrationTest.serializesCompetingPaymentsAndRejectsFutureDatesAndNumericMoney' -I build/pre3/timeout.gradle
```

Os XMLs locais ficam em `build/pre3/test-results/test`. Procurar `PRE3 payments` e `PRE3 reversals` na saída do teste para obter tempos e códigos em ordem de submissão. Os tempos medem cada lote após a liberação da barreira até a coleta das respostas. Não incluem a criação das empresas e não representam capacidade sustentada, latência de rede ou SLA.

## Critérios

- `Pre3SettlementLoadIntegrationTest` cria quatro empresas, cada uma com o perfil de dono da fixture `owner()`, um funcionário de leitura e um com leitura e criação direta de baixas. São contas de usuário vinculadas à empresa com papéis persistidos. O teste não percorre onboarding, cadastro de RH ou autenticação por senha.
- Em cada empresa dois envios do caixa compartilham o mesmo identificador de operação, também reutilizado entre empresas. Em paralelo, um leitor tenta pagar e o administrador da empresa seguinte tenta acessar o título. Depois quatro estornos com chaves distintas disputam cada baixa. O replay tardio do pagamento deve preservar o histórico com duas linhas e o saldo integral em aberto.
- `Pre3GatewayRecoveryIntegrationTest` simula indisponibilidade durante a reconciliação, recuperação e reprocessamento de um evento neutro de atraso ocorrido dez minutos antes da confirmação. Verifica status, instante e nível de acesso. A entrada é posterior à autenticação do webhook.
- As regressões selecionadas cobrem recebimentos por item de NF, pagamentos concorrentes com chaves distintas, confirmação perdida e entrega de avisos com falha e nova tentativa.

