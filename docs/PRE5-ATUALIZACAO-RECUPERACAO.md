# PRE5 — Atualização e recuperação locais

Este laboratório descarta todos os dados ao terminar. Use PowerShell 7.2+, Docker Linux local e imagens já disponíveis. Não carregue arquivos de ambiente, chaves ou volumes de uma instalação existente. Não há publicação, roteamento para usuários ou agendamento.

## Troca de versão

Na raiz do repositório, execute

~~~powershell
.\deploy\Test-LocalRelease.ps1 -Previous canteiro-local-api:occupational-exam-v112 -Candidate canteiro-local-api:compliance-correction-v113 -From 112 -To 113
~~~

O script resolve as duas tags em IDs locais antes da execução, recusa latest, versões decrescentes e imagens idênticas. Cria uma rede interna exclusiva sem portas publicadas. PostgreSQL 17 Alpine usa tmpfs e autenticação trust só nesse laboratório. OpenAPI público e chaves aleatórias valem só nos contêineres descartáveis. O perfil local não recebe credenciais de integração. O limite de espera do OpenAPI é de 12 minutos por inicialização.

1. A imagem anterior inicializa o banco blue. O script exige OpenAPI legível e confere a última versão, ausência de falhas e presença de checksums Flyway.
2. Com a API parada, pg_dump gera um arquivo custom. Após conferir SHA-256, pg_restore restaura em outra base vazia, em transação única. A lista ordenada de versões, checksums e scripts deve coincidir.
3. Só a candidata acessa green. Ela executa Flyway e deve responder OpenAPI, atingir a versão prevista e preservar todo o histórico anterior. Uma divergência reprova o ensaio.
4. Mesmo após erro na preparação da cópia ou validação da candidata, o script tenta retornar ao par anterior. Confere novamente as rotas e o histórico de blue. Exija saída zero do processo inteiro. Os contêineres, seus volumes anônimos e a rede do teste são descartados.

O retorno pressupõe escritas externas suspensas. Depois da abertura para escrita, voltar à cópia antiga perderia alterações. Nesse caso, bloquear a troca, preservar ambas as gerações, reconciliar operações e auditoria e preparar correção compatível com o banco atual. Nunca desfazer SQL automaticamente, executar repair para ocultar divergência ou apontar uma imagem antiga a um schema novo sem prova de compatibilidade. A lista de caminhos OpenAPI não comprova equivalência de DTOs ou regras.

## Documentos

~~~powershell
.\deploy\Test-DocumentGeneration.ps1
~~~

O teste executa Alpine offline sem montar pastas. O utilitário document-generation.sh aceita backup ORIGEM DESTINO ou restore GERACAO DESTINO em Linux com ferramentas BusyBox do Alpine. Forneça árvore congelada, não vazia, sem links, com diretório pai do destino existente e destino novo fora da origem. O inventário usa SHA-256 por arquivo e inclui caminhos relativos. Somente gerações com COMPLETE e inventário integralmente conferido podem ser restauradas. Uma interrupção deixa um destino incompleto que não deve ser reaproveitado. O utilitário não copia ACLs ou versões de objetos e não fornece criptografia ou autenticação do manifesto.

Para uma geração consistente, interromper também tarefas assíncronas e aguardar uploads em trânsito. Associar o hash do dump ao do manifesto, versões de chaves em cofre separado, ID da imagem, histórico Flyway e versões dos objetos no mesmo corte. Proteger o inventário como dado privado e preservar seu digest em registro independente confiável. Conferir objetos contra as referências do banco antes de liberar acessos. A cópia de arquivos sozinha não detecta um objeto que já faltava na origem. Preservar auditoria por pelo menos cinco anos. Sem expurgo automático.

## Integração

Com JDK 21 em JAVA_HOME, Testcontainers local e cache Gradle disponível, execute

~~~powershell
.\gradlew.bat --offline "-PbuildOutputDir=build/pre5" --project-cache-dir .gradle/pre5 --max-workers=2 test --tests "*DocumentRecoveryIntegrationTest" --tests "*OfflineScannerTest" --tests "*ObjectStorageProviderIntegrationTest" --tests "*ClamdAsoAttachmentScannerTest" --tests "*PrivateRecoveryIntegrationTest" --tests "*WorkforcePersistenceIntegrationTest.quarantines*" --tests "*WorkforcePersistenceIntegrationTest.restrictsPrivateExam*"
~~~

Conferir XML em build/pre5/test-results/test. O [ensaio de contrato e ASO](F08-06-ENSAIO-RECUPERACAO.md) cobre a recuperação via API. DocumentRecoveryIntegrationTest usa bytes aleatórios em cinco prefixos de bucket S3Mock 5.2.3, remove a origem sintética e recupera em outro bucket do mesmo emulador. OfflineScannerTest exercita o adaptador com socket ausente. Os testes de RH simulam veredictos na aplicação.

O teste de S3 não valida IAM, versionamento real, assinatura de URLs ou restauração em outro provedor. O teste de indisponibilidade não certifica um daemon ClamAV com assinaturas atualizadas. O laboratório não implementa custódia, cópia externa periódica, recuperação pontual ou comutação de uma instalação persistente. F08-06 continua aberto para esses controles e para definição de responsáveis, RPO e RTO.

## Evidência local de 14/12/2026

- A referência compliance-correction-v112 (ID 60fdd6a45148) aplicou V113. O ensaio recusou a origem antes da cópia. Não usar essa tag para representar V112.
- occupational-exam-v112 (b78b3d38490c) → compliance-correction-v113 (fa7d5ca1113a) → origem, em 425,16 s até a verificação do retorno. OpenAPI 3.1.0 com 203 → 209 → 203 caminhos. Dump validado, 112 migrações históricas preservadas e uma adicional. Esse tempo inclui preparação e não representa RTO.
- Cinco arquivos de 2.048 bytes restaurados com digest de inventário idêntico. Destino ocupado, objeto extra, corrupção, ausência e link simbólico rejeitados. O teste monta a árvore sintética separadamente do ensaio de banco.
- Na primeira bateria, PrivateRecoveryIntegrationTest passou em 282,661 s. Houve timeouts ao iniciar S3Mock e PostgreSQL de RH. A repetição sem PrivateRecoveryIntegrationTest passou com 13 testes, zero falhas e zero ignorados em 4 min 22 s. Foram cinco testes S3, cinco do scanner e três de RH. O teste novo de recuperação S3 levou 57,871 s. Para reproduzir a repetição, remova o filtro de PrivateRecoveryIntegrationTest e defina na sessão de teste $env:JAVA_TOOL_OPTIONS="-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2". O relatório XML da repetição substitui o da bateria inicial.
