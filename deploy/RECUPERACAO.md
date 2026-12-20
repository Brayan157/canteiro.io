# Recuperação e mudança de provedor

Responsáveis pelo incidente são Operações (isolar, copiar e reverter), Backend (banco, objetos e integrações) e Qualidade (aceite e registro). A Diretoria autoriza a troca em produção. Cronometre desde a interrupção até a liberação. Registre em UTC o incidente, a última gravação conhecida, o ponto recuperado e a janela potencial de perda. Sem evidência, declare a perda desconhecida.

## Antes de precisar recuperar

- Mantenha fora da VPS a imagem da aplicação identificada por digest, Compose, configuração, inventário de versões, cópia cifrada do banco e cópias dos arquivos privados. Guarde as chaves de backup e de leitura dos documentos, inclusive antigas necessárias, em cofre independente. Separe as permissões de gravação e recuperação. Teste a leitura sem acesso ao servidor original.
- Siga [o agendamento e retenção do banco](LEIA-ME.md). Monitore também a cópia de anexos comuns e de saúde separadamente. Para um conjunto consistente, pause gravações e tarefas, aguarde uploads e transações terminarem e registre identificador do dump, data UTC, inventários e versões dos arquivos correspondentes. Um dump diário sozinho pode perder até um dia se todos os ciclos funcionarem. Uma falha amplia essa janela. Para reduzir a perda, habilite recuperação pontual e versionamento e ensaie o ponto comum antes de prometer prazos.
- Reconstrua a imagem de backup após alterações. De deploy, execute a cada hora com supervisão independente do servidor:

```sh
docker compose -f docker-compose.prod.yml --env-file .env.prod run --rm --entrypoint verificar-recencia.sh backup
```

O comando sinaliza falha pela saída diferente de zero se não conseguir listar, faltar o par mais recente ou o dump ultrapassar 26 horas (margem de duas horas após o ciclo diário, ajustável por BACKUP_MAX_AGE_HOURS). Usa nomes UTC padronizados e tamanhos positivos. Configure aviso externo para erro do cron, atraso e ausência do próprio monitor. Verifique a última restauração bem-sucedida, investigue o job e mantenha o último conjunto válido. Listagem não valida os bytes.

## Ensaio e troca programada

1. Confira versões de PostgreSQL, extensões, collation, privilégios, espaço, TLS e versão Flyway. Prepare banco e buckets privados novos e vazios. Bloqueie acesso público, e-mail, cobranças, agendadores e webhooks de saída na cópia. Nunca conecte duas instâncias escritoras. Ensaie isolado antes da janela.
2. No ensaio local, use [ensaio-banco.ps1](backup/ensaio-banco.ps1) e [o laboratório de objetos](documentos/README.md). Para a troca real, comunique a janela, pause gravações, preserve eventos recebidos em fila durável ou confirme reentrega e reconciliação do provedor. Gere o conjunto final consistente. Se a origem foi perdida, use o último conjunto íntegro independente com data conhecida.
3. Siga o [procedimento de restauração](LEIA-ME.md) com o caminho exato do dump e credenciais do destino injetadas por cofre. Recrie papéis e privilégios mínimos separadamente. Confira SHA-256, decifragem, versão Flyway, tabelas, sequências, índices, vínculos e conteúdo. Compare por empresa saldos, pagamentos, recebimentos e estornos em centavos. Se a origem estiver indisponível, use o inventário preservado. Não declare equivalência sem referência.
4. Se apenas o banco mudar, preserve objetos e chaves. Para mudar arquivos, copie cada classe para seu destino conforme guia, compare inventários e conteúdo e confira referências do banco aos objetos recuperados. Preserve histórico exigido separadamente. Reaplique exclusões e restrições posteriores ao ponto restaurado antes de reabrir. Bloqueie em caso de divergência.
5. Em ambiente privado e sem efeitos externos, valide login, perfis, negativa entre empresas, leitura de PDF comum e ASO autorizado, relatório financeiro e trilha de auditoria. Registre somente totais, duração, versões e falhas sem dados pessoais. Mude a configuração de conexão e armazenamento em conjunto. Faça nova verificação antes de liberar escrita.
6. Reative apenas um conjunto de trabalhadores. Reconcilie eventos de pagamento por identificador antes de reenviar. Verifique erros, latência e próxima cópia independente. Registre a decisão e mantenha a origem protegida e somente leitura até o aceite, respeitando a retenção aplicável.

## Reversão

Antes da primeira escrita no novo destino, basta interromper a nova instância e restaurar a configuração e imagem anteriores compatíveis com a origem preservada. Valide saúde e saldos antes da reabertura. Se já houve gravações, pause ambas, preserve o novo estado e reconcilie alterações, arquivos e pagamentos antes de retornar. Se necessário, restaure em terceiro destino limpo. Nunca volte diretamente ao banco antigo após novas gravações.

Repita o ensaio mensalmente e antes de mudanças de provedor. A migração inicial prevê pausa de escrita. Replicação contínua exige ensaio próprio de sincronização, sequências e corte. Não prometa indisponibilidade zero.

## Reprodução no PC

A partir da raiz do backend, com Docker local e PowerShell 7.4 ou mais recente, execute em sequência. Evite gravações concorrentes e reserve 512 MiB de tmpfs para o clone do banco. O teste do centavo requer ao menos um título a pagar e só altera o clone. Se a base não couber, use um laboratório dimensionado para ela.

```powershell
pwsh -File deploy/backup/ensaio-banco.ps1
pwsh -File deploy/Test-DocumentGeneration.ps1
.\gradlew.bat test --tests '*PrivateRecoveryIntegrationTest'
docker build -t canteiro-backup:ensaio deploy/backup
docker run --rm --network none --mount "type=bind,source=$((Resolve-Path deploy/backup/testar-recencia.sh).Path),target=/teste.sh,readonly" --entrypoint sh canteiro-backup:ensaio /teste.sh
```

Exija saída zero em cada etapa e siga o ensaio S3 no guia de documentos. Registre versão, ambiente e duração. Não grave dumps, dados de clientes ou chaves no Git. O ensaio do banco compara conteúdo e valores originais de títulos por grupo. Ele não executa o corte da API nem testa permissões de um provedor gerenciado.
