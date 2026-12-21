# Sessões do usuário de empresa

GET /api/v1/auth/sessions devolve somente sessões vivas da própria conta. Cada item inclui id da sessão, device, signedInAt e current. A identificação é aproximada, obtida da família do navegador e do sistema declarados no login. A API não guarda o agente de usuário completo. Sessões anteriores à V142 exibem dispositivo desconhecido e data da última rotação.

POST /api/v1/auth/sessions/{id}/revoke responde 204. Encerra somente outra sessão própria e preserva o logout normal para a sessão atual. A validação existente de sid invalida o JWT depois da revogação. O escopo vem do usuário autenticado.

No login de empresa, PostgreSQL serializa os acessos por conta e revoga as sessões mais antigas para manter no máximo duas com o novo login. A rotação usa o mesmo bloqueio. A conta da plataforma mantém a política original. A sessão é por login, independentemente da licença ou do número de abas. O navegador não serve como prova da identidade do aparelho.
