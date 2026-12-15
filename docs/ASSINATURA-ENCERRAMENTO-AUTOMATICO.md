# Encerramento automático e renovação da assinatura

## Regra

O cancelamento confirmado em `subscription_service_request` interrompe imediatamente a emissão de novos ciclos para a combinação de empresa e assinatura. A data `effective_on` é exclusiva. Até a véspera o acesso segue as regras normais. Na própria data o backend bloqueia as operações da empresa, independentemente de gateway, job de faturamento ou rotina de encerramento. Permanece a exceção de consulta já existente para assinatura, histórico e recibos, sujeita às permissões normais.

A decisão de acesso usa a assinatura mais recente na mesma ordenação da consulta comercial e o relógio de negócio da plataforma. A restrição por término prevalece sobre eventual baixa tardia e desbloqueio de confiança. As cobranças anteriores continuam registradas, inclusive diferenças proporcionais válidas, e ainda podem impor restrições por inadimplência antes do corte. Uma baixa posterior altera a situação financeira do título sem desfazer o encerramento.

A situação do trial e o estado de inadimplência permanecem registros independentes do encerramento. Não use o campo legado de status do trial ou apenas a tabela de inadimplência para decidir acesso. Consulte `CompanySubscriptionAccessService` e, para informar a data, o histórico de assinatura do proprietário. Não há baixa fictícia, exclusão de dados ou reativação automática.

## Rotinas

- A V128 vincula o registro imutável de encerramento à solicitação da V127. `SubscriptionTerminationScheduler` inicia fora do perfil de teste e verifica pendências a cada 15 minutos após a execução anterior. O controle é independente do gateway. Use `PLATFORM_SUBSCRIPTION_TERMINATION_ENABLED=false` para desabilitar a rotina durante manutenção e `PLATFORM_SUBSCRIPTION_TERMINATION_DELAY` para mudar a frequência. Desabilitar o agendamento não adia o corte de acesso.
- A rotina grava um evento `SYSTEM` em `SubscriptionTermination` e a linha de conclusão na mesma transação. A chave da solicitação impede duplicação entre nós. Falhas isoladas ficam pendentes para o ciclo seguinte.
- O ciclo diário de faturamento encerra testes gratuitos vencidos sem cancelamento mesmo sem gateway. Com gateway, tanto a geração diária quanto a execução manual fazem a transição antes da listagem de candidatos. Linhas concorrentes travadas são reavaliadas na próxima execução. A configuração `PLATFORM_BILLING_CYCLE_ENABLED` controla o agendamento de faturamento.
- O preço e os nomes de planos usam a última troca por sequência, com o snapshot inicial como alternativa. O ciclo relê o preço sob a mesma trava transacional da empresa que protege trocas e cancelamentos. Diferenças proporcionais com chave `subscription-upgrade-` não deslocam a próxima mensalidade. Uma cobrança já emitida para o futuro exige tratamento no fluxo que aceita o pedido de cancelamento. O job de término não apaga títulos nem tenta cancelá-los externamente.

## Reprodução

Use Java 21 e Docker com PostgreSQL descartável. No PowerShell a partir da raiz do backend, execute:

```powershell
.\gradlew.bat -PbuildOutputDir=build/encerramento --project-cache-dir .gradle/encerramento --max-workers=2 test --tests "*SubscriptionTerminationIntegrationTest" --tests "*SubscriptionTrialServiceTest" --tests "*CompanySubscriptionAccessServiceTest" --tests "*PlatformChargeServiceTest"
```

A suíte sem gateway exercita o corte, a repetição do job, o recebimento tardio, a separação das empresas, a leitura de preço sob trava e o teste gratuito cancelado. A emissão externa e a entrega de e-mail exigem homologação própria.
