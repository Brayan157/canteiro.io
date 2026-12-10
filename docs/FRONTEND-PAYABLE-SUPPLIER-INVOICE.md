# XML privado de NF-e em grupos de contas a pagar

O vínculo é criado depois do lançamento oficial do grupo. Use o `financialGroupId` devolvido pela criação ou consultado em uma conta do grupo. Uma solicitação de lançamento com retorno 202 precisa primeiro seguir o fluxo de aprovação. O mesmo documento fica disponível a partir de todos os títulos oficiais do grupo.

| Operação | Permissão e resposta |
|---|---|
| `GET /api/v1/company/payables/groups/{financialGroupId}/supplier-invoice` | `PAYABLES.READ`. Resposta 200 com metadados. Resposta 404 para grupo fora do alcance ou sem documento. |
| `PUT /api/v1/company/payables/groups/{financialGroupId}/supplier-invoice/source` | `PAYABLES.READ` e alçada direta de criação. Campo multipart `file` com XML de até 10 MiB, extensão `.xml` e MIME `application/xml` ou `text/xml`. Retorna 201 na primeira guarda, 200 para o mesmo arquivo e 409 para divergência de grupo, documento, parcelas, chave ou conteúdo. |
| `GET /api/v1/company/payables/groups/{financialGroupId}/supplier-invoice/source` | `PAYABLES.READ` e `PAYABLES.EXPORT`. Retorna bytes originais em `application/xml`, com nome seguro, consulta autenticada, integridade por SHA-256 e auditoria. |

Grupos ligados a uma obra exigem concessão efetiva `READ_FINANCIAL` nessa obra. A sessão resolve a empresa em todas as operações. Os metadados trazem `financialGroupId`, `accessKey`, `invoiceNumber` (texto), `issuedOn`, `filename`, `sizeBytes` e `uploadedAt`.

A evidência usa NF-e processada do modelo 55 com chave numérica, leiaute 4.00 e protocolo de produção compatível com autorização. O backend confere a chave e seus componentes, o destinatário contra a empresa e o emitente contra o fornecedor já selecionado no grupo. O grupo precisa usar BRL e, quando o XML informa parcelas completas, os vencimentos e valores precisam corresponder aos títulos oficiais. Documentos sem parcelas podem ser vinculados após a conferência de identidade do emissor e destinatário. A checagem é documental e local. A autenticação fiscal do XML e a situação atual da nota são verificadas no emissor. [Portal Nacional da NF-e](https://www.nfe.fazenda.gov.br/portal/listaConteudo.aspx?tipoConteudo=ndIjl+iEFdE%3D)

A migration V117 associa uma chave por empresa a um único grupo. Upload e download registram apenas o grupo e o tipo documental na auditoria. Guardar o XML é uma operação documental, com títulos, baixas e contas preservados. O frontend mantém sua prévia local de NF-e de fornecedor.
