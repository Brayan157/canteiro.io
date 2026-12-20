# Publicar o Canteiro.io em produção

Esta pasta sobe, num servidor com Docker, a API, o antivírus dos anexos (ClamAV) e o HTTPS automático (Caddy).
O banco é um PostgreSQL gerenciado e os arquivos ficam em object storage compatível com S3.
O front é um site estático publicado à parte (veja o fim deste guia).

## O que você precisa antes

- Um servidor Linux com Docker e Docker Compose, com pelo menos 2 vCPU e 4 GB de RAM. O ClamAV sozinho usa cerca de 1,5 GB.
- Um PostgreSQL 17 gerenciado, com backup automático ligado e conexão SSL.
- Dois buckets **privados** no object storage, um para os anexos e outro só para ASOs. Por exemplo, Cloudflare R2, AWS S3 ou Backblaze B2.
- Um terceiro bucket privado só para os backups do banco, de preferência em outro provedor ou outra conta, com credencial própria.
- Um domínio, com um registro DNS da API (por exemplo `api.seudominio.com.br`) apontando para o IP do servidor.
- Uma conta de e-mail transacional (SMTP) com SPF e DKIM do domínio configurados.
- A conta Asaas de **produção**, que exige CNPJ.

## Passo a passo no servidor

1. Copie o repositório para o servidor e entre na pasta `deploy/`. Proteja a pasta: `chmod 700 ..`.
2. Gere os segredos **uma única vez**:
   ```sh
   sh gerar-segredos.sh
   ```
   O script cria `deploy/secrets/` com as chaves em arquivo e mostra três valores para o `.env.prod`.
   **Guarde uma cópia de tudo num cofre de senhas, fora do servidor.** Sem essas chaves, os PDFs de contrato, os ASOs e os dados de pagamento cifrados não podem mais ser lidos.
3. Crie o `.env.prod` a partir do modelo e preencha os valores:
   ```sh
   cp env.prod.example .env.prod
   ```
   O `.env.prod` e a pasta `secrets/` são ignorados pelo git. Nunca os envie para o repositório.
4. Suba:
   ```sh
   docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build
   ```
   No primeiro início, o ClamAV baixa a base de vírus, o que leva alguns minutos. A API só sobe depois que o antivírus estiver pronto. As migrations do banco rodam sozinhas na primeira subida da API.
5. Confira:
   ```sh
   docker compose -f docker-compose.prod.yml ps
   curl -i https://api.seudominio.com.br/api/v1/auth/me
   ```
   O `curl` deve responder 401, que é o esperado para quem não fez login.

## Atualizar a versão

```sh
git pull
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build api
```

As migrations novas rodam na subida. Antes de atualizar, confira se existe um backup recente do banco.

## O que fica onde

| Item | Onde fica | Backup |
|---|---|---|
| Banco | PostgreSQL gerenciado | Backup automático do provedor **e** o backup diário cifrado desta pasta (seção abaixo). |
| Anexos, fotos, PDFs | Bucket `STORAGE_S3_BUCKET` | Ligue o versionamento do bucket. |
| ASOs | Bucket `SECURITY_ASO_S3_BUCKET` | Ligue o versionamento. O acesso deve ser ainda mais restrito. |
| Chaves de cifra e segredos | `deploy/secrets/` e `.env.prod` | Cópia no cofre de senhas. |
| Base do antivírus e certificado HTTPS | Volumes do Docker | Não precisam de backup: são recriados sozinhos. |

## Backup do banco

Consulte o [plano de recuperação, verificação de atraso e migração](RECUPERACAO.md) para as etapas de corte, validação dos arquivos e reversão.

O backup automático do provedor protege contra falha do servidor do banco, mas fica na mesma conta. Por isso há também um backup próprio: um `pg_dump` diário, cifrado com AES-256 pela chave `secrets/backup.key` e enviado para o bucket de backups. O arquivo no bucket é ilegível sem essa chave.

1. Preencha as variáveis `BACKUP_S3_*` do `.env.prod`. Se `secrets/` foi criada antes desta versão do kit, gere a chave uma vez:
   ```sh
   openssl rand -base64 48 | tr -d '\n' > secrets/backup.key && chmod 644 secrets/backup.key
   ```
   Guarde a chave no cofre de senhas junto com as outras.
2. No bucket de backups, crie uma regra de ciclo de vida que apague os arquivos com mais de **30 dias**. Esse é o prazo que os termos e a política de privacidade prometem para as cópias de segurança; se mudar um, mude o outro.
3. Rode um backup à mão e confira a mensagem `Backup concluído`:
   ```sh
   docker compose -f docker-compose.prod.yml --env-file .env.prod run --rm --build backup
   ```
4. Agende no cron do servidor (`crontab -e`), todo dia às 3h:
   ```sh
   0 3 * * * cd /CAMINHO/canteiro.io/deploy && docker compose -f docker-compose.prod.yml --env-file .env.prod run --rm backup >> backups/backup.log 2>&1
   ```
   Confira o `backups/backup.log` de vez em quando. Um dia sem `Backup concluído` precisa de atenção.

### Testar a restauração (antes de lançar e depois a cada 3 meses)

A restauração só vai para um banco **novo e vazio**. O script recusa o banco em uso e recusa um banco que já tenha tabelas.

1. Crie um banco vazio no provedor (por exemplo `canteiro_teste_restauracao`).
2. Restaure o backup mais recente do bucket:
   ```sh
   docker compose -f docker-compose.prod.yml --env-file .env.prod run --rm --entrypoint restaurar.sh \
     -e RESTORE_DATABASE_URL='jdbc:postgresql://HOST:5432/canteiro_teste_restauracao?sslmode=require' \
     -e RESTORE_DATABASE_USERNAME=... -e RESTORE_DATABASE_PASSWORD=... \
     backup ultimo
   ```
   Guarde sempre o par .dump.enc e .dump.enc.sha256. A restauração exige o manifesto original e para se ele faltar ou se a soma divergir. O script confere a soma SHA-256, decifra, restaura e mostra a versão do banco e algumas contagens (empresas, usuários, obras, contratos, auditoria). Compare com o sistema em produção.
3. Apague o banco de teste depois: ele tem dados reais.

### Recuperar de verdade

1. Pare a API: `docker compose -f docker-compose.prod.yml stop api`.
2. Restaure, como acima, num banco novo. Prefira a restauração do provedor quando a perda for recente: ela volta a um minuto exato, e esta, ao último backup diário.
3. Troque `DATABASE_URL` no `.env.prod` para o banco restaurado e suba a API.
4. Os arquivos (anexos, fotos, PDFs) não voltam no tempo com o banco. Com o versionamento dos buckets ligado, um arquivo apagado depois do backup ainda pode ser recuperado pelo painel do provedor.
5. Uma empresa cujos dados foram excluídos depois da data do backup volta no banco restaurado, mas a rotina de exclusão a apaga de novo na próxima rodada, porque o encerramento dela continua registrado.

## Front

O front é publicado como site estático (Cloudflare Pages, Vercel, Netlify ou outro). Para gerar os arquivos:

```sh
npm ci
npm run build
```

Antes do build, configure a origem HTTPS da API no provedor. A distribuição exige essa variável. Confira também a matriz de funcionalidades e a baixa por NF no ambiente integrado.

- `VITE_API_BASE_URL=https://api.seudominio.com.br`;
- os interruptores de funcionalidade decididos para o lançamento.

O domínio do front deve ser o mesmo informado em `CORS_ALLOWED_ORIGINS` e nas URLs `FRONTEND_*` do `.env.prod`.

## Pendências conhecidas antes de abrir para clientes

- **Primeiro dono da plataforma.** Antes da primeira subida, confira o [guia de ativação e catálogo](../docs/BOOTSTRAP-PLATAFORMA-PROD.md). Configure o convite uma única vez, retire as variáveis de inicialização e valide o acesso do responsável.
- **Plano e preço.** O plano "MVP Local" é só de desenvolvimento. Os planos de verdade são cadastrados pelo dono da plataforma.
- **Termos de uso, política de privacidade e contato de privacidade (LGPD).** Exigem a empresa aberta.
