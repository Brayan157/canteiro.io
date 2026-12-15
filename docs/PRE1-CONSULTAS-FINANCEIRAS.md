# PRE1 — Leituras financeiras em volume

## Recorte e reprodução

Use Java 21, PowerShell e Docker. Para reproduzir na base anterior, inclua também o método padrão writeOpenCharges e ChargeWriter da interface ContractBillingReportRepository no código antigo para a verificação posterior à medição. O gerador antigo continua usando openChargePage.

```powershell
$env:PRE1_VOLUME = 'true'
.\gradlew.bat -PbuildOutputDir=build/pre1 --project-cache-dir .gradle/pre1 --max-workers=2 --offline test --tests "*FinancialVolumeIntegrationTest" --rerun
Select-String -Path build/pre1/test-results/test/*Volume*.xml -Pattern 'PRE1 '
```

O teste usa PostgreSQL 17 descartável do Testcontainers com porta dinâmica. A carga tem um contrato BRL de serviço único com 2.000 parcelas, 2.000 alocações ativas e 2.000 títulos em aberto de R$ 1,00. Outra empresa tem contrato USD de 1,00. A preparação fica fora da cronometragem. A primeira de quatro passagens aquece o processo. A medida de alocação é cumulativa na thread do teste pelo ThreadMXBean, inclui a leitura do JSON e exclui memória nativa, outras threads e PostgreSQL. Não mede pico de heap.

As leituras HTTP usam MockMvc com autenticação de teste. O PDF usa o gerador real e consultas reais em transação, com cabeçalho sintético e saída descartada em fluxo. A medição exclui download, autorização e auditoria do endpoint PDF. O teste confere separadamente as 20 janelas de 100 cobranças, referências distintas, saldos, ausência de NF e fim dos dados. Verifica também resposta 404 para contrato alheio e ausência de cobranças em consulta cruzada.

## Consultas e limites

- Detalhe contratual. O cálculo de cada saldo continua em InvoiceAllocationBalance.from. A consulta busca parcelas por empresa e contrato e agrupa valores registrados de NF em lotes de até 500 IDs. O cursor de 200 linhas valida todos os títulos do contrato, inclusive filhos de renegociação e parcelas sem alocação, e guarda apenas as posições originais por parcela. Uma inconsistência continua bloqueando a leitura com 409. Apenas RECEIVABLES.READ permite ler posições e caixa. O agrupamento por ID de serviço evita percorrer o contrato inteiro para cada soma. A resposta ainda materializa todas as alocações.
- Relatório contratual. O PDF percorre uma única consulta de títulos em aberto por cursor e busca contagens de NF por janela de 100. Evita repetir COUNT e OFFSET para cada janela. Mantém a mesma projeção, critérios de saldo em aberto, ordem por vencimento e ID, tamanho de janela e cache de PDF em disco. A matriz com muitas NFs é outro cenário de carga.
- Dashboard. O lado a receber de cash-flow/due já usa cursor com fetch de 200, com separação por moeda e vencimento. O ensaio cobre títulos vencidos. Não mede pagamentos, notificações ou a renderização da interface.
- Não foram criados índices ou migrations. A redução visada vem da eliminação de consultas repetidas. Não há evidência neste ensaio para aumentar o custo de escrita com índices adicionais.

## Evidência local de 14/12/2026

As cinco classes selecionadas passaram com o cursor final em 39 testes, sem falhas ou testes ignorados. Foram 12 em BillingReceiptsAndSettlementDateApiIntegrationTest, 14 em ReceivableReadApiIntegrationTest, 10 em PdfBoxContractBillingPdfGeneratorTest, 2 em GetBillingControlUseCaseTest e 1 em FinancialVolumeIntegrationTest. A suíte cobre também caixa restrito por permissão, estornos, créditos, retenção, títulos inconsistentes, renegociação, precisão e múltiplas janelas de serviços e NFs.

A primeira base sob concorrência de outros trabalhos teve medianas de 32.432 ms no detalhe, 26.150 ms no PDF e 130 ms em vencimentos. Na repetição da base isolando a classe de volume, foram 15.179, 11.929 e 75 ms. A variação impede extrapolar para produção. Uma tentativa intermediária de apenas dispensar a contagem por página ainda levou 11.776 ms no PDF. Por isso a versão final usa cursor.

Na execução conjunta dos 39 testes, a versão final levou 866 ms no detalhe, 1.193 ms no PDF e 974 ms nos vencimentos. O último valor merece atenção. O código da dashboard ficou intacto e os resultados variaram bastante entre execuções. Os tempos desta comparação inicial não controlaram as estatísticas do PostgreSQL.

### Comparação com apenas FinancialVolumeIntegrationTest

Medianas de três passagens após aquecimento. KiB alocados pela thread por operação.

| Operação | Antes (ms) | Depois (ms) | Antes (KiB) | Depois (KiB) |
|---|---:|---:|---:|---:|
| Detalhe de faturamento | 15.179 | 903 | 70.272 | 40.058 |
| PDF contratual | 11.929 | 1.183 | 176.997 | 176.203 |
| Vencimentos da empresa | 75 | 910 | 2.390 | 2.396 |

Tempos individuais em ms, na ordem das passagens medidas.

| Operação | Antes | Depois |
|---|---|---|
| Detalhe | 15.308 / 15.179 / 15.020 | 903 / 926 / 870 |
| PDF | 12.524 / 11.929 / 11.706 | 1.183 / 1.494 / 1.182 |
| Vencimentos | 75 / 65 / 124 | 884 / 912 / 910 |

O detalhe reduziu em 94% a mediana de tempo e em 43% o volume de alocações. O PDF reduziu em 90% a mediana de tempo, com volume de alocações praticamente estável. O lado a receber da dashboard apresentou piora observada de 835 ms. A rodada controlada abaixo investigou essa diferença. O teste mede a operação completa, sem atribuir o tempo a um operador SQL específico.

### Arquivos de implementação no módulo receivables

- application — GetBillingControlUseCase e CalculateInvoiceAllocationBalanceUseCase.
- domain — BillingInstallmentRepository, ReceivableRepository e ContractBillingReportRepository.
- infrastructure/persistence — BillingInstallmentJpaRepository, JpaBillingInstallmentRepository e JpaReceivableRepository.
- infrastructure/reporting — JdbcContractBillingReportRepository e apenas a chamada de escrita das cobranças em PdfBoxContractBillingPdfGenerator. Os ajustes existentes de cabeçalhos são independentes.
- Teste próprio em src/test/java/com/renovar/canteiro/io/receivables/FinancialVolumeIntegrationTest.java.

## Vencimentos com estatísticas equivalentes

Em 14/12/2026, a rodada focada reproduziu o caminho lento nas duas versões. Com estatísticas atualizadas, **a mediana foi 61 ms na base e 51 ms na versão final**. A regressão aparente de 75 para 910 ms não se repetiu em condições equivalentes. A diferença de 10 ms não demonstra ganho da aplicação.

Para cada versão, um PostgreSQL 17 novo recebeu a mesma carga sintética. O teste verificou a URL JDBC do contêiner, aqueceu o endpoint e executou seis leituras por fase. Entre as fases, executou ANALYZE nas oito tabelas da consulta. Tanto ANALYZE quanto EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) ficaram fora da medição HTTP. As 24 leituras conferiram 2.000 títulos vencidos em BRL e R$ 2.000,00. A outra empresa tinha uma parcela em USD.

| Versão e fase | MockMvc em ms | Mediana em ms | Execução SQL em ms, uma amostra |
|---|---|---:|---:|
| Base após carga | 899, 913, 1.000, 1.251, 923, 977 | 950 | 908,107 |
| Final após carga | 902, 937, 894, 901, 907, 922 | 904,5 | 1.320,340 |
| Base após ANALYZE | 61, 61, 72, 61, 54, 52 | 61 | 5,766 |
| Final após ANALYZE | 51, 66, 63, 51, 44, 48 | 51 | 6,203 |

O SQL do cursor permaneceu idêntico. Nos dois planos iniciais, a estimativa para billing_installment era uma linha e a leitura encontrou 2.000. O Nested Loop entre receivable e billing_installment descartou 3.998.000 pares pelo filtro de junção. Após ANALYZE, a estimativa de parcelas passou para 2.000 e o PostgreSQL usou Hash Join por billing_installment_id e contract_id. A mudança de plano reproduz a oscilação em base recém-carregada. Não há planos das primeiras medições para confirmar retrospectivamente o plano de cada chamada. O EXPLAIN mede o SELECT equivalente com o mesmo corte, separado do cursor Hibernate e da serialização HTTP.

Para repetir em cada versão, use o teste focado com a interface de relatório descrita acima. Os planos e as amostras estão na saída XML do Gradle.

```powershell
$env:PRE1_DUE = 'true'
.\gradlew.bat -PbuildOutputDir=build/pre1 --project-cache-dir .gradle/pre1 --max-workers=2 --offline test --tests "*FinancialVolumeIntegrationTest.compareDueStatistics" --rerun
```

O teste usa somente o contêiner descartável. Não houve alteração de SQL de produção, índice, configuração de autovacuum ou banco persistente nesta rodada.
