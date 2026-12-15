# Publicar o Canteiro.io em produção

Esta pasta sobe, num servidor com Docker, a API, o antivírus dos anexos (ClamAV) e o HTTPS automático (Caddy).
O banco é um PostgreSQL gerenciado e os arquivos ficam em object storage compatível com S3.
O front é um site estático publicado à parte (veja o fim deste guia).

## O que você precisa antes

- Um servidor Linux com Docker e Docker Compose, com pelo menos 2 vCPU e 4 GB de RAM. O ClamAV sozinho usa cerca de 1,5 GB.
- Um PostgreSQL 17 gerenciado, com backup automático ligado e conexão SSL.
- Dois buckets **privados** no object storage, um para os anexos e outro só para ASOs. Por exemplo, Cloudflare R2, AWS S3 ou Backblaze B2.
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
| Banco | PostgreSQL gerenciado | Backup automático do provedor. Teste uma restauração antes de lançar. |
| Anexos, fotos, PDFs | Bucket `STORAGE_S3_BUCKET` | Ligue o versionamento do bucket. |
| ASOs | Bucket `SECURITY_ASO_S3_BUCKET` | Ligue o versionamento. O acesso deve ser ainda mais restrito. |
| Chaves de cifra e segredos | `deploy/secrets/` e `.env.prod` | Cópia no cofre de senhas. |
| Base do antivírus e certificado HTTPS | Volumes do Docker | Não precisam de backup: são recriados sozinhos. |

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
