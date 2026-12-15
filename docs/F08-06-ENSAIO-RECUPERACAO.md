# F08-06 — Recuperação local de documentos privados

O [teste de recuperação](../src/test/java/com/renovar/canteiro/io/recovery/PrivateRecoveryIntegrationTest.java) exercita o banco e os dois armazenamentos locais de contrato comercial e ASO. Usa apenas dados gerados durante o teste. Não informe credenciais, caminhos de volumes persistentes ou chaves existentes.

## Execução no PowerShell

Use JDK 21 em `JAVA_HOME`, Docker local com contêineres Linux e a imagem `postgres:17-alpine`. O modo offline do Gradle pressupõe wrapper e dependências já disponíveis. Testcontainers também precisa das imagens auxiliares locais para operar sem rede.

```powershell
.\gradlew.bat --offline --max-workers=2 "-PbuildOutputDir=build/recovery-f0806" --project-cache-dir .gradle/recovery-f0806 test --tests "*PrivateRecoveryIntegrationTest" --rerun
```

Exija execução efetiva de um teste, sem falhas nem testes ignorados. Consulte o XML em `build/recovery-f0806/test-results/test/` e o HTML em `build/recovery-f0806/reports/tests/test/index.html`. O JUnit remove o diretório temporário ao final. Os dois PostgreSQL são descartáveis, sem reutilização.

## Critérios de aceitação

1. O Spring inicia com os perfis `test` e `aso-local`. O Flyway prepara a origem. O teste cria duas empresas e usuários com permissões equivalentes, um contrato e um registro de ASO. Envia PDFs diferentes via MockMvc. O ASO passa por quarentena e verificação. O scanner simulado retorna CLEAN exclusivamente no teste.
2. O encerramento do contexto interrompe as escritas antes da cópia. A geração contém o dump PostgreSQL em formato custom, os objetos cifrados em duas árvores distintas e dois arquivos de chave aleatória de 32 bytes codificada em Base64. Cada cópia de objeto e chave é comparada byte a byte.
3. O teste encerra o banco de origem e retira o diretório original do caminho. Restaura arquivos em outra raiz e executa `pg_restore --single-transaction --exit-on-error` em um banco vazio antes de abrir outro contexto Spring.
4. Os IDs dos eventos de auditoria originais permanecem presentes. O SHA-256 registrado para o contrato coincide com o original. Para cada download, o usuário autorizado recupera os bytes exatos com `Cache-Control: no-store` e a outra empresa recebe 404.
5. Após a alteração do último byte em cada objeto restaurado, a API recusa o download com 503 para contrato e 409 para ASO. Ao repor o objeto íntegro, o teste exige novamente 200 e os bytes originais. A cópia de segurança permanece intacta.

## Limites e operação pendente

Este ensaio usa JWT de teste e scanner simulado. Não valida login, antimalware real, S3, cofre externo, rotação de chaves, recuperação contínua ou restauração de uma instalação existente. A cópia temporária das chaves junto dos dados serve apenas ao cenário sintético.

Antes de operar com dados reais, definir responsáveis, perda máxima de dados e tempo máximo de recuperação. Automatizar cópias externas cifradas, manter as chaves versionadas sob custódia separada e associar cada geração ao ponto consistente do banco e às versões dos objetos. Incluir todas as categorias e respectivos segredos na política de retenção, preservando a auditoria por pelo menos cinco anos. Repetir a restauração em ambiente segregado, registrar tempos e divergências e bloquear a liberação se faltar objeto, chave, evidência de integridade ou isolamento. O F08-06 permanece aberto para esses controles.
