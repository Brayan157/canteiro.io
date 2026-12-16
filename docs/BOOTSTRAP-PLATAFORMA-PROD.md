# Primeira inicialização da plataforma em produção

Gere e preserve uma `MFA_ENCRYPTION_KEY` exclusiva de 32 bytes em Base64 antes de iniciar a API. Veja [segundo fator do proprietário](F09-06-MFA-PLATAFORMA.md) para implantação e guarda da chave.

Use uma base de produção provisionada e migrada pelo Flyway. Mantenha o acesso público fechado até validar a ativação e o catálogo. O bootstrap não cria empresa, trial, plano, preço ou senha. Não há endpoint público para criar o dono.

## Convidar o primeiro dono

1. Use somente o perfil `prod`. Defina `FRONTEND_ACTIVATION_URL` com a página HTTPS oficial de ativação sem fragmento. Configure o remetente `MAIL_FROM` e o SMTP autenticado com transporte seguro, inclusive exigência de TLS e verificação do certificado. Valide previamente a entrega em caixa controlada. Preserve as demais configurações de produção.
2. Injete **apenas na primeira partida** as duas variáveis abaixo no processo da API. Substitua o marcador pelo endereço individual verificado do responsável. Confira o domínio e o controle da caixa antes de iniciar. Em contêineres, confira se o orquestrador realmente encaminha as variáveis. Não coloque senhas ou tokens em arquivos versionados.

```text
BOOTSTRAP_OWNER_ENABLED=true
BOOTSTRAP_OWNER_EMAIL=<endereço verificado>
```

3. Inicie a API. A opção é desligada por padrão. A transação bloqueia escritas concorrentes em `platform_user`, verifica todos os donos independentemente do status, cria um usuário global pendente, atribui `PLATFORM_OWNER` e registra um evento `SYSTEM` de criação em `PLATFORM`, entidade `PlatformOwner`, ID do usuário, origem `production-owner-bootstrap`. Confira um único evento na auditoria operacional restrita. O convite usa o fluxo normal de ativação e somente o hash do token é persistido.
4. Remova ambas as variáveis e reinicie. O convite continua válido. Com o mesmo endereço e um único dono, repetir a partida habilitada também preserva senha, estado e convite. Outro dono, múltiplos donos ou endereço ocupado por outra conta impedem a inicialização habilitada. Não há promoção, troca ou reativação. Em conflito, desative a opção e investigue os vínculos com o responsável. Não altere registros manualmente.
5. Abra o convite e defina uma senha pessoal. A página envia `activationToken` e `password` para `POST /api/v1/auth/activate` (204). Entre por `POST /api/v1/auth/login` com `email` e `password`. O login do dono responde 202. Em dispositivo confiável, cadastre o segredo no autenticador, salve os oito códigos de recuperação separadamente e confirme o TOTP em `POST /api/v1/auth/mfa/verify` com `challengeToken` e `code`. Apenas depois da confirmação use o `accessToken` como Bearer nas operações administrativas. Nunca copie links ou credenciais para logs ou chamados.

Se o envio falhar durante a partida, a transação é revertida. Corrija a configuração antes de repetir. O SMTP é externo à transação e pode entregar um link inválido se o commit falhar. Se a conta já estiver pendente e o convite expirar ou não chegar, use `POST /api/v1/auth/activation/resend` com o campo `email`. O reenvio substitui o convite anterior.

## Ensaio validado

Em 16/12/2026 o roteiro acima foi ensaiado ponta a ponta numa cópia isolada (perfil `prod`, banco vazio com as 132 migrations, caixa de e-mail de teste): um único convite, ativação pela tela, cadastro do autenticador com os oito códigos, código errado recusado, entrada na área da plataforma, cadastro do plano com preço e consulta pública do catálogo. Também foram conferidos: reiniciar com as variáveis ainda ligadas não cria nada nem reenvia convite; reiniciar sem elas mantém o login com segundo fator; configurar outro e-mail com um dono existente impede a API de subir; um único evento de auditoria de criação.

## Configurar a oferta aprovada

Use a sessão do dono e JSON. O suporte não administra o catálogo. Não reutilize valores do perfil local. Obtenha códigos, nomes, escopo, preços e vigências aprovados pela Diretoria antes de cadastrar.

1. Envie `POST /api/v1/platform/catalog/plans` com `code`, `name` e, se aplicável, `description`. Guarde o `id` devolvido.
2. Para módulos, cadastre em `POST /api/v1/platform/catalog/features` com `code`, `type` igual a `MODULE` e `name`. Vincule pelo campo `featureId` em `POST /api/v1/platform/catalog/plans/{planId}/features`.
3. Envie `POST /api/v1/platform/catalog/plans/{planId}/prices` com `amount` como texto decimal com ponto e duas casas, `validFrom` em `AAAA-MM-DD` e `validUntil` opcional. Para oferecer também o pagamento anual, envie no mesmo preço `annualAmount`, no mesmo formato (por exemplo `amount` `197.00` e `annualAmount` `1970.00`). Não sobreponha vigências. Para pacotes aprovados, crie em `POST /api/v1/platform/catalog/bundles`, associe cada `planId` em `POST /api/v1/platform/catalog/bundles/{bundleId}/plans` e configure o preço da combinação em `POST /api/v1/platform/catalog/bundles/{bundleId}/prices`.
4. Consulte `GET /api/v1/catalog` sem autenticação. Confira `effectiveOn`, códigos, composição, valores e vigências. Só libere o onboarding quando pelo menos um plano ativo com preço vigente estiver disponível. Um preço futuro não disponibiliza o plano hoje.
