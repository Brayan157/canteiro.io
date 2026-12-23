# Desfazer pela auditoria

Desenho aprovado pelo usuário em 22/12/2026 ("Pode seguir"). Motivo: se alguém da equipe errar ou estragar um cadastro, a empresa precisa conseguir voltar.

## O que faz

- Na Auditoria, uma alteração que pode voltar mostra **Desfazer**. A prévia compara como está e como vai ficar, pede o motivo e confirma.
- Primeira entrega: edição e desativação de cliente (com contatos e endereços), obra, fornecedor, funcionário e papel de acesso (nome, situação, permissões e papéis de cada usuário).
- Segunda entrega, ainda não feita: medição cancelada, dados de contratos e serviços.
- Fora: criação de registro, cobrança, NF, recebimento, pagamento e assinatura. Continuam nos cancelamentos e estornos próprios.

## Regras

1. O histórico é imutável. Desfazer grava um evento novo, ligado ao original por `undoOfEventId`, com o motivo. O evento novo também pode ser desfeito.
2. Só voltam os campos que aquele evento mudou. Se um deles mudou depois, a API recusa com `UNDO_CHANGED_LATER`. Os outros campos ficam como estão hoje.
3. Exige `AUDIT.READ`, leitura do módulo e a alçada da operação. Quem só pode solicitar gera `202`; na aprovação, o registro precisa estar igual ao da hora do pedido. Os limites de quem administra acessos continuam valendo.
4. Prazo de 90 dias (`audit.undo.retention-days`). Só vale para alterações feitas depois da V146: a auditoria anterior não tem os valores.
5. Os valores anterior e posterior ficam em `audit_undo_snapshot`, cifrados com AES-GCM e chave derivada de `EMPLOYEE_PAYMENT_ENCRYPTION_KEY` com rótulo próprio. A linha é apagada no fim do prazo e na exclusão da empresa. Trocar essa chave inutiliza as cópias existentes.
6. Obra cancelada e fornecedor inativo continuam sem edição comum. O Desfazer é a exceção para reverter o cancelamento ou a desativação.
7. O contato ou endereço principal volta junto; se o principal foi trocado depois, fica o atual.

## Contrato

- `GET /api/v1/company/audit-events`: cada item ganha `undoStatus` (`AVAILABLE`, `PENDING_APPROVAL`, `UNDONE` ou nulo) e `undoReason`.
- `GET /api/v1/company/audit-events/{id}/undo`: prévia, com `status`, `requiresApproval`, `expiresAt` e `fields`.
- `POST /api/v1/company/audit-events/{id}/undo` com `{"reason": "..."}`: `200` aplicado, `202` aguardando aprovação, `409` se mudou depois, já foi desfeito ou está pendente, `404` sem cópia disponível.

- A solicitação criada por um `202` mostra ao aprovador os campos em `fieldChanges` ([contrato](FRONTEND-API-ENDPOINTS.md), seção 2.9), com os mesmos rótulos desta prévia.

## Plano

- [x] V146, cifra, armazenamento e captura no `AuditEventRecorder`
- [x] Serviço, rotas, expiração diária e conferência na aprovação
- [x] Adaptadores (`UndoHandler`) de clientes, obras, fornecedores, funcionários e acesso
- [x] Testes de integração: volta de cada cadastro, conflito, `202`, permissão, outra empresa, prazo e conteúdo cifrado
- [x] OpenAPI, tipos do frontend, botão e diálogo na Auditoria, testes

## Ativação local em 22/12/2026

- Autorizada pelo usuário. Backup em `tmp/backups/canteiro-antes-v146-20261222.dump`, restaurado e conferido em banco descartável, com ensaio da V146.
- API em 8081 na V146, com as mesmas contagens de antes. Imagem anterior: `canteiroio-api:antes-desfazer-145`.
- Suíte do servidor: 1.042 testes, sem falhas, 2 pulados. Suíte do frontend: 2.263 testes, sem falhas.
- Conferido na tela local com uma empresa de teste ("Teste Desfazer Auditoria Ltda"): edição do nome do cliente, Desfazer, retorno do nome e histórico. Publicado em produção em 22/12/2026 (release `desfazer-2026-12-22`), com backup antes; falta conferir lá com usuário na Empresa Teste.
