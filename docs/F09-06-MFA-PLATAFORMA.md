# F09-06 · Segundo fator do proprietário da plataforma

## Escopo e implantação

O SDD exige MFA para PLATFORM_OWNER. Suporte e contas de empresa mantêm o contrato anterior. MFA configurável por empresa, gestão de dispositivos e desativação não fazem parte deste recorte. Não há endpoint para desativar o fator. A senha recuperada pelo e-mail não substitui o segundo fator.

Antes de iniciar a API, configure MFA_ENCRYPTION_KEY com 32 bytes aleatórios em Base64, exclusivos deste ambiente. Gere uma única vez com `openssl rand -base64 32` e guarde o valor no cofre separado do banco. Mantenha a chave estável nas réplicas e reinicializações. A configuração de teste sem perfil prod permite chave efêmera em base descartável. Em prod, a chave é obrigatória. Um backup sem a chave correta não recupera o segredo TOTP. Teste a restauração antes de substituir o serviço. Rotação exige recifrar os registros antes de trocar a chave ativa.

A V126 cria as tabelas de fator e recuperação e revoga as sessões anteriores de PLATFORM_OWNER. A validação do JWT e a renovação já verificam a sessão persistida. Na implantação, retire as versões antigas de tráfego antes da migração para impedir que uma instância anterior emita uma sessão apenas com senha. Libere o frontend compatível junto com a API. Não execute versões antigas em paralelo. Planeje retorno com uma cópia coerente do banco e da chave, sem reaproveitar sessões antigas.

## Contrato

- POST `/api/v1/auth/login` preserva a resposta 200 para os demais perfis. Para o proprietário com senha válida retorna 202 sem credenciais de sessão e com Cache-Control no-store. Os campos são challengeToken, expiresAt (UTC) e step (SETUP ou VERIFY).
- SETUP também retorna secret (Base32 com 32 caracteres) e recoveryCodes (oito valores de 16 dígitos hexadecimais). Configure o aplicativo autenticador com período de 30 segundos, seis dígitos e HMAC-SHA1. Guarde os códigos separadamente antes de enviar o primeiro TOTP. Somente o TOTP confirma o cadastro. O primeiro acesso ocorre em dispositivo confiável e sob supervisão do titular, pois a senha válida inicia o cadastro. Até a confirmação, cada novo login substitui o cadastro pendente e seus códigos.
- VERIFY omite os dois campos sensíveis. POST `/api/v1/auth/mfa/verify` recebe JSON com challengeToken e code. O sucesso 200 devolve accessToken, tokenType e accessTokenExpiresInSeconds com o cookie de refresh HttpOnly habitual. Preserva a preferência de lembrar o acesso. Um código de recuperação consome uma entrada e inicia sessão. Não redefine nem desativa o TOTP. A troca de dispositivo e perda simultânea do fator e dos códigos exigem política operacional ainda pendente.
- Verificação incorreta, já consumida ou expirada retorna 401. Bloqueio temporário retorna 429 com Retry-After. O desafio dura cinco minutos, vincula-se à credencial atual, é substituído no próximo login e consumido no sucesso. O limitador por origem é compartilhado com login e o limitador do fator é por titular, independente de reemissões. TOTP admite um intervalo para cada lado com contador estritamente crescente.
- Segredo persistido com AES-256-GCM e identificador do usuário autenticado como dado associado. Desafio e códigos são persistidos apenas como resumos. O registro é bloqueado durante a verificação, consumo e emissão da sessão. A auditoria SYSTEM em PLATFORM registra etapa, entidade PlatformOwnerMfa e usuário afetado. Não encaminhe segredos, códigos ou desafios a logs, analytics, URLs ou serviços de QR externos.

## Verificação

Use Java 21, PostgreSQL 17 descartável via Testcontainers e o comando abaixo em PowerShell. O export opcional destina-se à integração local do frontend.

```powershell
$env:MFA_EXPORT = 'true'
.\gradlew.bat --offline -PbuildOutputDir=build/mfa-api --project-cache-dir .gradle/mfa-api test --tests '*OwnerTotpTest' --tests '*ProductionPlatformOwnerIntegrationTest' --tests '*AuthenticationControllerTest'
```

O teste com reinício exige o mesmo segredo de teste nos dois contextos Spring. O export em build/mfa-api/openapi-mfa.json é uma fotografia do contrato local. Referências de interoperabilidade e controles: [RFC 6238](https://www.rfc-editor.org/rfc/rfc6238.html) e [OWASP MFA](https://cheatsheetseries.owasp.org/cheatsheets/Multifactor_Authentication_Cheat_Sheet.html).
