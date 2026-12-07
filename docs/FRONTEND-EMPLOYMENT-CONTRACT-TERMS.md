# Contrato de trabalho e histórico do vínculo

Recorte F10-01/F10-03 e integração FRONT-F12-05/06. A migração V105 acrescenta o histórico de termos ao vínculo existente `employee_employment`. Preserva IDs, datas efetivas e lotações anteriores. Vínculos sem termos cadastrados retornam histórico vazio. O contrato está ativo na API local `localhost:8081` desde 03/12/2026. O acesso exige atribuição explícita das permissões de RH.

O recorte V113 acrescenta cadastro atômico de vínculo com termo inicial, situação oficial no perfil e projeção da Visão geral. Consulte o [guia de datas de RH](FRONTEND-EMPLOYMENT-DATES.md).

## Contrato HTTP

| Método e caminho, sob `/api/v1/company/workforce` | Permissões | Resultado |
|---|---|---|
| `GET /employments?employeeId={id}&offset=0&limit=20` | `WORKFORCE.MANAGE_USERS` ou `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` | Lista mínima por funcionário com `id`, `employeeId`, `startedOn`, `endedOn` e `version` |
| `GET /employments/{employmentId}/contract-terms?offset=0&limit=20` | `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` | `employmentId`, `version` atual do vínculo e `revisions` da mais nova para a mais antiga |
| `PUT /employments/{employmentId}/contract-terms` | `EMPLOYEES.VIEW_EMPLOYMENT_TERMS` + `EMPLOYEES.MANAGE_EMPLOYMENT_TERMS` | `200` com a revisão registrada e o novo `employmentVersion` |

Uma revisão retorna `operation`, `contractType`, `plannedEndOn`, `employmentVersion`, `recordedByUserId` e `recordedAt`. As rotas de termos usam `Cache-Control: no-store`. A lista operacional mantém a projeção anterior, inclusive para quem gerencia lotações. A V105 cadastra as permissões no catálogo. Papéis existentes recebem essas permissões por concessão explícita de RH, sem alteração automática das atribuições.

O PUT recebe `expectedVersion`, `operation`, `contractType` e `plannedEndOn` quando aplicável. A versão é compartilhada com o encerramento do vínculo. Recarregue após `409` por versão antiga. A resposta `400` indica dados incompatíveis com o tipo ou o prazo. Usuário sem permissão recebe `403`. Vínculo ausente no tenant autorizado recebe `404`.

| Operação | Regra |
|---|---|
| `RECORD` | Primeiro registro da modalidade. `INDEFINITE` fica sem data prevista. `FIXED_TERM` admite data explícita ou ausência quando o termo depende de evento. `PROBATION` exige data explícita. |
| `EXTEND` | Vínculo aberto, uma prorrogação, modalidade preservada e data prevista posterior. |
| `MAKE_INDEFINITE` | Confirmação explícita para vínculo aberto a prazo ou de experiência. Registra nova revisão com modalidade `INDEFINITE` e data prevista nula. |

O prazo previsto e a data efetiva de desligamento são campos independentes. Chegar ao prazo previsto não encerra o vínculo, não muda lotação e não efetiva o funcionário. A confirmação de efetivação registra o instante de lançamento em `recordedAt`. Uma data jurídica retroativa exige tratamento próprio. Encerramento explícito continua usando `PUT /employments/{id}/end`. Uma readmissão registrada após o término usa outro vínculo e conserva o histórico anterior.

## Enquadramento verificado em 29/11/2026

- A CLT, arts. 443 e 445, prevê hipóteses de prazo determinado, inclusive vinculado a serviço/evento, limite geral de dois anos e experiência de até 90 dias. Para o fluxo CLT comum, o backend conta admissão e último dia dentro dos 90 dias e usa a véspera do segundo aniversário como limite de data do prazo determinado comum. O art. 451 prevê conversão jurídica após mais de uma prorrogação. A API bloqueia a segunda tentativa de prorrogar e permite registrar uma passagem explícita para prazo indeterminado. O art. 452 exige analisar sucessão em até seis meses e suas exceções. A API mantém o histórico de readmissão, sem classificar juridicamente a sucessão. [CLT compilada, arts. 443, 445, 451 e 452](https://planalto.gov.br/ccivil_03/decreto-lei/del5452compilado.htm)
- Aprendizagem e intermitente têm regras próprias na CLT. A Lei 9.601/1998 prevê recorte por instrumento coletivo com regra própria de prorrogação. O trabalho temporário da Lei 6.019/1974 depende da relação com a empresa de trabalho temporário e da condição de tomadora. Estágio tem legislação própria. Enquadrar regimes especiais e regularizar históricos divergentes são entregas separadas, com validação humana do regime e instrumento aplicável. [CLT compilada](https://planalto.gov.br/ccivil_03/decreto-lei/del5452compilado.htm) · [Lei 9.601/1998](https://planalto.gov.br/ccivil_03/leis/l9601.htm) · [Lei 6.019/1974](https://www.planalto.gov.br/ccivil_03/leis/l6019.htm) · [Lei 11.788/2008](https://www.planalto.gov.br/ccivil_03/_ato2007-2010/2008/lei/l11788.htm)

## Próximas fatias de RH

| Fatia | Entregável e condição de aceite |
|---|---|
| F10-06 | Vários cursos e certificados independentes por funcionário, com histórico, emissor e emissão e validade explícita quando aplicável. Guardar o vínculo ao certificado sem presumir renovação a partir da data. |
| F10-07 | Vários exames ocupacionais por funcionário, com metadados administrativos e datas informadas por RH autorizado. Acesso de saúde segregado. Prontuário, laudo clínico, diagnóstico e resultados ficam na esfera médica. O ASO tem política de acesso própria antes de qualquer upload. |
| F10-05 | PDFs privados por categoria vinculados ao contrato, certificado ou ASO específico. Validar tipo, vínculo, permissão, integridade e proteção do conteúdo. Aprovar por categoria finalidade, base, necessidade e prazo de guarda, com acesso rastreável, armazenamento cifrado, política antimalware e fluxo de descarte. Documentos pessoais ficam sujeitos à necessidade comprovada e à guarda autorizada. |
| F10-08 | Avisos internos sobre datas explícitas, com destinatários de RH autorizados no momento da geração, leitura e acesso ao detalhe. Se houver dados de saúde, exigir a permissão específica. Validar fuso, antecedência, cadência, deduplicação e reavaliação da pendência na origem. O aviso apresenta apenas a informação administrativa necessária. |

Para certificados e exames, validade operacional, aptidão e guarda documental são decisões distintas. A Lei 5.553/1968, art. 2º, trata de extrair os dados necessários em até cinco dias e devolver o documento apresentado, com regras próprias para retenção excepcional e acesso a estabelecimentos. Esse prazo de devolução do documento apresentado não estabelece uma política de guarda de cópias digitais. Para uma cópia, definir necessidade, base e guarda pelo tratamento aplicável. A LGPD prevê princípios e hipóteses para dados pessoais e sensíveis, término e conservação do tratamento e medidas de segurança. Nenhum prazo clínico ou obrigação geral de acumular cópias foi inferido dessas normas. [Lei 5.553/1968, art. 2º](https://www2.camara.leg.br/legin/fed/lei/1960-1969/lei-5553-6-dezembro-1968-358562-normaatualizada-pl.pdf) · [LGPD, arts. 6, 7, 11, 15, 16 e 46](https://planalto.gov.br/ccivil_03/_ato2015-2018/2018/lei/l13709compilado.htm) · [NR-1](https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/participacao-social/conselhos-e-orgaos-colegiados/comissao-tripartite-partitaria-permanente/normas-regulamentadora/normas-regulamentadoras-vigentes/nr-1) · [NR-7](https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/participacao-social/conselhos-e-orgaos-colegiados/comissao-tripartite-partitaria-permanente/normas-regulamentadora/normas-regulamentadoras-vigentes/norma-regulamentadora-no-7-nr-7)
