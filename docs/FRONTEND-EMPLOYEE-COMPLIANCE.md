# Histórico administrativo de cursos e ASOs

F10-06/F10-07 · V106 e V107. Cada funcionário pode ter vários registros independentes. Cursos e ASOs usam permissões separadas de RH e saúde ocupacional. A V106 cadastra as permissões no catálogo. Papéis existentes recebem acesso por atribuição explícita.

Em 03/12/2026, as rotas administrativas e a renovação de cursos foram ativadas na API local `localhost:8081`, com o banco já na V108. O contrato de anexos segue restrito ao perfil sintético.

## Contrato HTTP

Todos os caminhos abaixo começam em `/api/v1/company/employees/{employeeId}`.

| Método e caminho | Permissões | Resultado |
|---|---|---|
| `GET /training-records?scope=ALL&offset=0&limit=20` | `EMPLOYEES.VIEW_TRAINING_RECORDS` | `200` com lista paginada de cursos |
| `POST /training-records` | Leitura de cursos e `EMPLOYEES.MANAGE_TRAINING_RECORDS` | `201` com registro novo |
| `PUT /training-records/{recordId}/inactivate` | Leitura e gestão de cursos | `204` idempotente |
| `POST /training-records/{recordId}/renew` | Leitura e gestão de cursos | `201` com o sucessor ou `200` na repetição equivalente |
| `GET /aso-records?offset=0&limit=20` | `EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH` | `200` com lista de registros administrativos de ASO |
| `POST /aso-records` | Leitura de saúde ocupacional e `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | `201` com registro novo |
| `PUT /aso-records/{recordId}/inactivate` | Leitura e gestão de saúde ocupacional | `204` idempotente |

Curso recebe `title`, `issuedOn` e, quando disponíveis, `issuer` e `validUntil`. ASO recebe `examinedOn`, `examType` e, quando aplicável, `validUntil`. Tipos de exame são `ADMISSIONAL`, `PERIODIC`, `RETURN_TO_WORK`, `RISK_CHANGE` e `DISMISSAL`. A API aceita uma data de validade explicitamente informada e rejeita validade anterior à data de emissão ou exame. A data não representa conclusão de aptidão.

Na V110, ativa na API `localhost:8081` desde 03/12/2026, o cadastro e a consulta de ASO incluem o campo opcional `examName` de até 120 caracteres em uma linha. Use-o como nome administrativo, por exemplo **Exame clínico geral** ou **Audiometria**. `examType` continua a indicar a finalidade do ASO. Nomes vazios ficam ausentes no registro, assim como em ASOs legados. O nome fica restrito à consulta de saúde ocupacional e não é copiado para a auditoria.

As respostas incluem `id` e `inactiveAt`. Itens inativos permanecem no histórico. Para corrigir dados, inative o item incorreto e cadastre outro. Listas ordenam por data de emissão ou exame decrescente e ID, com limite máximo de 100. As respostas de sucesso usam `Cache-Control: no-store`. A auditoria registra a ação e a referência do registro. Conteúdo de curso, tipo de exame e datas administrativas ficam restritos ao contrato de RH e SST.

### Exames ocupacionais identificados pelo nome

A V109 acrescenta um histórico administrativo separado de exames. As três operações estão ativas na API local `localhost:8081` desde 03/12/2026. O funcionário pode ter vários registros, inclusive repetições do mesmo exame em datas diferentes. `examName` é preenchido pela equipe autorizada com o nome do procedimento, como **Exame clínico geral**, **Audiometria** ou **Exame de sangue**. O campo `examType` do ASO preserva a finalidade do atestado, como `ADMISSIONAL` ou `PERIODIC`.

| Método e caminho após `/api/v1/company/employees/{employeeId}` | Permissões | Resultado |
|---|---|---|
| `GET /occupational-exams?scope=ALL&offset=0&limit=20` | `EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH` | `200` com lista paginada |
| `POST /occupational-exams` | Leitura e `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | `201` com exame cadastrado |
| `PUT /occupational-exams/{recordId}/inactivate` | Leitura e gestão de saúde ocupacional | `204` idempotente, com preservação do histórico |

Envie `examName` (até 120 caracteres), `examinedOn` e, se houver, `validUntil`. A validade deve ser igual ou posterior à realização. A resposta inclui esses campos, `id` e `inactiveAt`. A lista usa os mesmos escopos `ALL`, `CURRENT` e `HISTORY` dos cursos. Reserve `examName` para o nome do procedimento. O contrato guarda somente metadados administrativos e os anexos de ASO continuam vinculados exclusivamente ao atestado correspondente.

#### Comprovante administrativo de exame em PDF

O comprovante é vinculado ao registro de exame já salvo, em `/api/v1/company/employees/{employeeId}/occupational-exams/{recordId}/attachment`. Use um PDF de até 10 MiB e dez páginas que comprove a realização do exame. Resultados clínicos, laudos e prontuários ficam fora desse fluxo.

| Método e sufixo | Permissões adicionais a `EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH` | Resultado |
|---|---|---|
| `POST` | `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | Multipart `file` e `administrativeOnly=true`. `201` em quarentena, `200` para os mesmos bytes ou `409` se já houver outro arquivo |
| `GET` | `EMPLOYEES.VIEW_OCCUPATIONAL_EXAM_ATTACHMENT` | `200` com `id`, `contentType`, `sizeBytes`, `status` e `uploadedAt`, ou `404` quando ausente |
| `POST /verification` | `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | `200` com `AVAILABLE`, `REJECTED` ou `QUARANTINED` |
| `GET /download` | `EMPLOYEES.VIEW_OCCUPATIONAL_EXAM_ATTACHMENT` | `200` com o PDF original, ou `409` durante a quarentena ou após rejeição |

O formulário confirma a finalidade administrativa antes de enviar. O ClamAV verifica o arquivo em busca de ameaças. A confirmação da finalidade compete à pessoa autorizada que envia o documento. A lista de exames continua mostrando só metadados administrativos. A inativação do exame preserva o comprovante no histórico.

O perfil `occupational-exam-attachments` usa a V112, uma chave de cifragem própria e o scanner do ambiente. [OpenAPI do comprovante de exame](../postman/canteiro-io.occupational-exam-attachments.openapi.json).

Em 05/12/2026, a API local na porta `8081` respondeu com as quatro operações da V112 no OpenAPI. O envio anuncia `file` e `administrativeOnly` como obrigatórios. O download sem sessão retornou `401` e o ClamAV respondeu pelo socket configurado para a API.

### Correção de curso ou ASO cadastrado

Use `PUT /api/v1/company/employees/{employeeId}/training-records/{recordId}` com `title`, `issuer`, `issuedOn` e `validUntil`. Para ASO, use `PUT /api/v1/company/employees/{employeeId}/aso-records/{recordId}` com `examType`, `examinedOn`, `validUntil` e `examName`. Os dois corpos exigem `expectedVersion`, copiado de `version` na consulta ou na resposta mais recente. Campos opcionais vazios podem ser enviados como `null`, e omiti-los também limpa o valor.

O `200` devolve o registro corrigido, com o mesmo ID e a versão resultante. As permissões são as mesmas do cadastro da respectiva categoria. A correção também pode ser feita no histórico, preservando a inativação, o vínculo da renovação e os arquivos já anexados. A validade não pode anteceder a data registrada. Datas de emissão de cursos ligados por renovação precisam seguir a ordem do vínculo.

Em caso de `409`, exiba o motivo da API. Se a versão estiver desatualizada, recarregue o registro antes de enviar outra correção. O evento de auditoria identifica o registro e o responsável sem copiar os metadados ou o conteúdo do arquivo.

Em 05/12/2026, os dois `PUT` foram confirmados na API local da porta `8081`, com o banco na V113. [OpenAPI atualizado](../postman/canteiro-io.openapi.json).

### Renovação de curso vencido

`CURRENT` mostra registros ativos, inclusive vencidos que aguardam renovação. `HISTORY` mostra registros inativos. `ALL` preserva a consulta anterior. Paginação e ordenação são aplicadas após filtrar o escopo.

A renovação usa o mesmo corpo do cadastro de curso e exige a emissão posterior à anterior. A validade do antecedente deve ser anterior à data UTC corrente. O servidor vincula o novo registro ao ID exato do anterior em `renewsRecordId` e inativa o anterior na mesma transação. Cursos de mesmo nome continuam independentes. Repetir a mesma solicitação retorna o mesmo sucessor com `200`. Dados diferentes para um antecedente já renovado ou antecedente sem elegibilidade retornam `409`. Um ID fora da empresa, do funcionário ou da categoria retorna `404`.

O certificado anterior permanece no histórico conforme a obrigação de guarda aplicável. A NR-1 prevê disponibilização ao trabalhador e arquivamento de cópia na organização no recorte de capacitação aplicável. [NR-1, item 1.7.3](https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/participacao-social/conselhos-e-orgaos-colegiados/comissao-tripartite-partitaria-permanente/normas-regulamentadoras/normas-regulamentadoras-vigentes/NR01atualizada2024II.pdf/%40%40download/file)

### Certificado de curso em PDF

O recurso está ativo na API local `localhost:8081` desde 04/12/2026, com a V111. A mesma instância mantém o cadastro e os anexos de ASO.

O certificado é vinculado a um registro já salvo. O prefixo é `/api/v1/company/employees/{employeeId}/training-records/{recordId}/certificate`. Todas as operações exigem `EMPLOYEES.VIEW_TRAINING_RECORDS`. O envio e a verificação exigem também `EMPLOYEES.MANAGE_TRAINING_RECORDS`. A consulta de metadados e o download exigem adicionalmente `EMPLOYEES.VIEW_TRAINING_CERTIFICATE`. [OpenAPI do perfil de certificados](../postman/canteiro-io.training-certificates.openapi.json)

| Método e sufixo | Resultado |
|---|---|
| `POST` | Multipart `file` com um PDF válido de até 10 MiB e dez páginas. `201` em quarentena, `200` para os mesmos bytes ou `409` quando já há outro arquivo |
| `GET` | `200` com `id`, `contentType`, `sizeBytes`, `status` e `uploadedAt`. `404` se não houver certificado |
| `POST /verification` | `200` com `AVAILABLE`, `REJECTED` ou `QUARANTINED` conforme o ClamD |
| `GET /download` | `200` com o PDF original quando disponível. `409` durante quarentena ou após rejeição |

O download exige autorização vigente e usa `no-store` e nome genérico. A lista de cursos é administrativa. Depois de renovar, o certificado permanece ligado ao registro histórico, e o sucessor tem seu próprio certificado. As rotas são anunciadas no OpenAPI somente quando o perfil `training-certificates` está ativo junto do serviço de verificação. O perfil local lê a chave exclusiva do certificado de `/run/training-certificate-key/certificates.key` em volume somente leitura.

A V111 adiciona a tabela privada e a permissão controlada do certificado. A versão de retorno deve reconhecer essa permissão no catálogo mesmo com o perfil de certificado desativado, pois a imagem V110 ainda usa o catálogo anterior.

## Vínculo previsto de comprovante por registro

O catálogo usa IDs estáveis e uma chave que identifica registro, empresa, funcionário e categoria. O futuro vínculo de certificado ou ASO deve referenciar essa chave. O PDF do contrato deve referenciar o vínculo de trabalho e a revisão de termos correspondente. Leitura e gravação de conteúdo exigem autorizações próprias, além do acesso ao registro.

O armazenamento privado existente fornece a porta `StorageProvider`. A API padrão publica apenas operações administrativas. A V108 acrescenta o contrato de anexos. O perfil descartável atende a testes com arquivos sintéticos. O perfil `aso-local` é o destinado ao armazenamento de ASOs na instalação local.

### ASO integral em PDF ou imagem

- O arquivo deve estar vinculado ao ID exato do exame. Cada leitura ou download exige autorização específica para conteúdo integral e revalida empresa e vínculo com o exame. A condição de titular do dado não concede acesso no sistema. A entrega ao empregado deve ter comprovação por canal apropriado, com fornecimento em meio físico quando solicitado. [NR-7, item 7.5.19](https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/participacao-social/conselhos-e-orgaos-colegiados/comissao-tripartite-partitaria-permanente/arquivos/normas-regulamentadoras/nr-07-atualizada-2022.pdf)
- Limites propostos para validação técnica. PDF de até 10 MiB ou fotos JPEG/PNG de até 8 MiB e 16 megapixels por página, até 10 páginas ordenadas e 32 MiB por conjunto. Conferir legibilidade, completude e ordem na prévia. Validar pelos bytes, decodificar com limites e remover metadados de imagem, inclusive EXIF, GPS e dados do dispositivo. Foto é cópia administrativa. Quando exigido, conservar o original assinado e os bytes assinados do PDF.
- A produção ainda depende da política de retenção e descarte, da gestão da chave própria de SST e da operação validada do antimalware. A entrega comprovada ao empregado permanece em escopo próprio.

### Contrato descartável de anexos de ASO na V108

Prefixo `/api/v1/company/employees/{employeeId}/aso-records/{recordId}/attachment`. Todas as operações exigem `EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH` e respeitam empresa, funcionário e exame exatos.

[OpenAPI do perfil sintético](../postman/canteiro-io.aso-synthetic.openapi.json)

| Método e sufixo | Permissão adicional | Resultado |
|---|---|---|
| `POST` | `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | Parte multipart `file`. `201` com status `QUARANTINED`, `200` na repetição equivalente ou `409` se já houver outro anexo no exame |
| `GET` | `EMPLOYEES.VIEW_ASO_ATTACHMENT` | `200` com os metadados do anexo, `404` quando ausente |
| `POST /verification` | `EMPLOYEES.MANAGE_OCCUPATIONAL_HEALTH` | `200` com status `AVAILABLE`, `REJECTED` ou `QUARANTINED`; pode repetir enquanto em quarentena |
| `GET /download` | `EMPLOYEES.VIEW_ASO_ATTACHMENT` | `200` com bytes e MIME oficial se disponível, `409` durante quarentena ou após rejeição |

Metadados retornam `id`, `contentType`, `sizeBytes`, `status` e `uploadedAt`. O download usa `no-store`, `nosniff` e nome genérico. Auditoria de inclusão, transição e download guarda apenas referências seguras. Falta de permissão retorna `403` e uma cadeia fora do tenant retorna `404` para quem tem a permissão da operação.

Aceita um arquivo por exame. PDF de até 10 MiB e dez páginas mantém os bytes originais. JPEG ou PNG de até 8 MiB e 16 megapixels é decodificado e regravado sem copiar metadados. O piloto aceita uma única foto por exame. O conjunto ordenado de imagens e a substituição de anexos ficam para outro recorte. Conteúdo inválido retorna `400` e excesso de tamanho retorna `413`.

Habilite o perfil `aso-synthetic` exclusivamente na API descartável com V108 e base de storage separada. Configure `SECURITY_ASO_SYNTHETIC_KEY` com uma chave aleatória exclusiva de 32 bytes em Base64. Os objetos são cifrados com AES-GCM e vinculados criptograficamente ao exame, tipo e tamanho. A aplicação não serve o conteúdo antes de uma resposta conclusiva do verificador.

`SECURITY_ASO_CLAMD_LOOPBACK_PORT` é opcional. A porta ausente, erro de conexão, resposta inconclusiva ou tempo excedido mantêm o arquivo em quarentena. Se houver ClamD local, mantenha o serviço em loopback, com assinaturas atualizadas, limites compatíveis com 10 MiB e `AlertExceedsMax yes`. Respostas que indiquem limites de inspeção mantêm a quarentena. [Protocolo do ClamD](https://docs.clamav.net/manual/Usage/ClamdProtocol.html) · [Configuração oficial](https://raw.githubusercontent.com/Cisco-Talos/clamav/main/etc/clamd.conf.sample)

### Preparação local para arquivos reais de ASO

O perfil `aso-local` está ativo na API `localhost:8081` desde 03/12/2026. Usa as mesmas quatro operações, permissões, tipos de arquivo, limites, estados e cabeçalhos do contrato acima. Detecte a disponibilidade pelas rotas anunciadas no OpenAPI da API que a tela consome. A V109 administrativa continua independente. O modo local e o sintético devem ser usados em instâncias distintas. [OpenAPI exportado da API local](../postman/canteiro-io.aso-local.openapi.json)

O perfil local usa `/run/aso-key/sst.key` para a chave exclusiva, `/mnt/aso-private` para os arquivos cifrados e `/run/aso-clamd/clamd.sock` para o antimalware. A chave é fornecida por volume somente leitura. O volume de arquivos mantém os bytes cifrados separados dos outros anexos. O ClamD usa apenas um soquete Unix privado, sem portas TCP nem acesso às bases de negócio. A operação precisa manter as assinaturas atualizadas e verificar o funcionamento do scanner antes da abertura do envio. [Imagem e operação do ClamAV](https://docs.clamav.net/manual/Installing/Docker.html)

**Regra de guarda definida pelo Gustavo.** Enquanto o funcionário estiver ativo, mantenha a cópia administrativa do ASO, inclusive vencido, até que um substituto identificado esteja disponível e validado pelo scanner. Para empregado desligado, o marco de revisão é três meses corridos após o vencimento registrado do ASO. Se o desligamento efetivo ocorrer depois desse marco, a revisão pode ocorrer no desligamento e o prazo não reinicia. Sem validade registrada ou desligamento efetivo do vínculo correspondente, a revisão por esse critério fica indisponível. Vínculos posteriores não são usados para inferir a data de desligamento de um ASO anterior.

Esses marcos permitem revisar ou arquivar o documento. Qualquer descarte físico exige avaliação de SST e autorização aplicável, com preservação por obrigação ou litígio e tratamento das cópias de backup. O prazo do prontuário tem disciplina própria. A trilha de auditoria permanece preservada. [NR-7, itens 7.5.19 e 7.6.1](https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/participacao-social/conselhos-e-orgaos-colegiados/comissao-tripartite-partitaria-permanente/arquivos/normas-regulamentadoras/nr-07-atualizada-2022.pdf) · [LGPD, arts. 15 e 16](https://planalto.gov.br/ccivil_03/_ato2015-2018/2018/lei/l13709compilado.htm)

**Proposta para substituição e revisão de guarda.** Registrar o sucessor em outro ASO do mesmo funcionário. Depois de seu anexo ficar `AVAILABLE`, uma ação de substituição receberia os IDs exatos do antecedente e do sucessor, com validação por empresa, funcionário e versão. A ação seria atômica, auditada e idempotente para o mesmo par. O anterior passaria ao histórico com seu arquivo e vínculo de origem preservados. A revisão de guarda por vencimento/desligamento seria uma consulta administrativa com motivo e data calculada a partir do vínculo exato. Esses fluxos ainda não fazem parte do OpenAPI.

### Dossiê para integração na obra

A finalidade é integrar trabalhadores da prestadora para tomadora e obra específicas. A exportação exige autorização própria, prévia, seleção individual dos comprovantes mínimos exigidos e auditoria da operação. A entrega será por ação explícita em canal autorizado. Tipo sanguíneo é dado sensível opcional e fica fora da projeção padrão. A futura coleta exige finalidade definida e hipótese aplicável do art. 11 da LGPD. A guarda por categoria é independente de `validUntil`, com finalidade, base, prazo e exceções documentadas. Documentos de identificação seguem fluxos específicos e justificados. [LGPD, arts. 6, 11, 15, 16 e 46](https://planalto.gov.br/ccivil_03/_ato2015-2018/2018/lei/l13709compilado.htm) · [Enquadramento e guarda](FRONTEND-EMPLOYMENT-CONTRACT-TERMS.md#enquadramento-verificado-em-29112026)
