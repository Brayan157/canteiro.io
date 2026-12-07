# PDFs privados de contratos

As seis operações estão disponíveis na instância isolada de QA em `http://127.0.0.1:18193`. O contrato servido em `GET /v3/api-docs` foi comparado com o [snapshot OpenAPI](../postman/canteiro-io.openapi.json).

| Contexto | Base da rota |
|---|---|
| Contrato de trabalho | `/api/v1/company/workforce/employments/{employmentId}/contract-terms/{employmentVersion}/document` |
| Contrato de prestação de serviços | `/api/v1/company/contracts/{contractId}/document` |

`GET` retorna `id`, `filename`, `contentType`, `sizeBytes` e `createdAt`, ou `404` se o PDF estiver ausente. `POST` multipart com `file` aceita um PDF legível de 1 a 100 páginas, sem criptografia no original e de até 10 MiB, e retorna `201`. Reenviar os mesmos bytes retorna `200`. Outro PDF no mesmo registro retorna `409`. A consulta do histórico RH usa `employmentVersion` da revisão de termos selecionada. Contratos anteriores podem ficar sem PDF.

`GET /download` devolve os bytes originais por sessão autenticada. Use `inline=true` na mesma rota para abrir. A resposta usa nome padronizado, `no-store` e `nosniff`. A interface de Serviços usa a mesma rota comercial quando conhece o `contractId`. O anexo pertence ao contrato da obra e é compartilhado pelos pontos de acesso autorizados.

RH exige `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` e `EMPLOYEES.VIEW_CONTRACT_DOCUMENT`. O envio exige também `EMPLOYEES.MANAGE_EMPLOYMENT_TERMS` e `EMPLOYEES.MANAGE_CONTRACT_DOCUMENT`. O fluxo comercial exige `WORKS.READ`, `CONTRACTS.READ` e `CONTRACTS.VIEW_CONTRACT_DOCUMENT`; o envio exige também `CONTRACTS.MANAGE_CONTRACT_DOCUMENT` e alçada efetiva direta para atualizar o contrato. O acesso é sempre pelo tenant da sessão. Uma conta só com solicitação de alteração não pode publicar um PDF no contrato.

PDF inválido ou reprovado na inspeção retorna `400`, excesso de tamanho retorna `413` e falta de permissão retorna `403`. Uma sessão ausente recebe `401` e uma origem de outro tenant recebe `404` para sessão com as permissões exigidas. A indisponibilidade da inspeção retorna `503` com motivo `CONTRACT_DOCUMENT_SCAN_UNAVAILABLE`. A interface pode permitir nova tentativa. O arquivo só é gravado depois de validado e inspecionado. A gravação usa chave dedicada e armazenamento privado, e a abertura verifica a integridade.

## Demonstração local com arquivos sintéticos

Use o [script de QA](../scripts/qa/start-contract-pdf.ps1) com PowerShell 7, Java 21, Node e Docker Desktop, a partir da raiz do backend.

```powershell
.\gradlew.bat -PbuildOutputDir=tmp/contract-pdf-build bootJar
.\scripts\qa\start-contract-pdf.ps1 -Jar tmp/contract-pdf-build/libs/canteiro.io-0.0.1-SNAPSHOT.jar
```

- API em `http://127.0.0.1:18193`, com banco e armazenamento próprios. Passe `-FrontendOrigin` para a origem exata do frontend de QA.
- Entre com `qa-contratos@example.test` e a senha sintética em `tmp/contract-pdf-qa/qa-user.key`. **Funcionário QA** e **Contrato comercial QA** em **Obra QA** já têm um PDF para consultar. Use **Funcionário QA para enviar PDF** para a demonstração trabalhista. Para o primeiro envio comercial, use **Contrato QA para enviar PDF** se estiver vazio ou **Contrato QA para novo envio** se o primeiro já tiver o arquivo.
- O arquivo `tmp/contract-pdf-qa/contrato-qa.pdf` é o único aceito pelo simulador da demonstração. Para simular `503` antes do primeiro envio, crie um arquivo vazio chamado `contrato-qa.pdf.offline` ao lado dele. Remova esse marcador e reenvie o PDF. Use exclusivamente os dados sintéticos nesta instância.
- Em ambiente com dados reais, a configuração exige o adaptador ClamD do perfil privado `aso-local` em operação e chave dedicada de 32 bytes em Base64, fornecida em arquivo privado por `SECURITY_CONTRACT_DOCUMENTS_KEY_FILE`. A política de guarda e descarte de documentos de RH segue o recorte F10-05.

## Verificação

Em 06/12/2026, a demonstração HTTP autenticada verificou nos dois fluxos `503` recuperável, consulta `404` após a falha, envio `201`, replay `200`, abertura com os bytes originais e `401` em acesso anônimo. A nova consulta depois de reiniciar o QA encontrou os dois arquivos gravados. A rodada de integração também exerceu negação para o solicitante sem alçada direta, isolamento multiempresa, recuperação após falha de storage e consulta da revisão antiga de RH. A V114 foi usada no PostgreSQL isolado e a API 8081 permaneceu atendendo o fluxo de cobrança.

O Gradle aprovou 32 testes na rodada de regressão. No pacote final, as duas verificações dirigidas confirmaram o contrato OpenAPI e a rejeição do PDF com a contagem de páginas adulterada. O `bootJar` e o Checkstyle também passaram.

Após o reteste no Chrome, o seed preencheu os campos obrigatórios dos dois perfis sintéticos. O GET autenticado retornou `200` para ambos. A abertura dos PDFs originais continuou devolvendo os mesmos bytes. O envio feito durante o reteste foi preservado, e os casos de primeiro envio trabalhista e comercial estavam vazios na conferência final.
