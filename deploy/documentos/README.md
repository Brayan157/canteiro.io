# Transferência de documentos privados

Usar Python 3.11+ e AWS CLI v2 com suporte a PutObject IfNoneMatch. Para o ensaio, a partir da raiz do backend, usar um projeto Compose novo e aguardar os dois mocks ficarem prontos.

    docker build -t canteiro-backup:ensaio deploy/backup
    docker compose -p labdoc -f deploy/documentos/compose.yaml up -d origem destino
    docker compose -p labdoc -f deploy/documentos/compose.yaml run --rm teste
    docker compose -p labdoc -f deploy/documentos/compose.yaml down

O ensaio grava apenas dados sintéticos em mocks internos. Prova transporte binário, não a validade visual dos PDFs.

## Operação assistida

1. Congelar gravações na API e nos workers durante a captura do banco e a transferência. Preparar destino vazio, privado, criptografado, versionado e de uso exclusivo. Validar políticas e bloqueio público separadamente. Manter origem somente leitura. Repetir separadamente para documentos comuns e ASO, com acessos segregados.
2. Injetar via cofre no processo efêmero SRC_ENDPOINT, SRC_REGION, SRC_KEY, SRC_SECRET e os equivalentes DST_*. Endpoints HTTPS confiáveis e chaves sem token de sessão. Nunca salvar credenciais no repositório. Executar em volume temporário criptografado com espaço para o maior objeto.
3. Rodar python3 migrar.py copiar bucket-origem bucket-destino e depois python3 migrar.py validar bucket-origem bucket-destino. Guardar saída e código de retorno em relatório restrito. Saída diferente de zero bloqueia a troca. Em falha parcial, preservar o destino para análise e repetir em outro vazio.
4. Conferir referências do banco, testar leitura autorizada e recusa entre empresas antes da troca. Se falhar, manter origem e configuração anteriores. Após novas gravações, reconciliar banco e arquivos antes de reverter.

Escopo limitado a objetos atuais até 5 GB por PUT, nomes, bytes, metadados de usuário e cabeçalhos listados em HEADERS. Não transporta versões antigas, marcadores de exclusão, tags, ACL, bloqueios legais ou políticas. Preservar origem e histórico pelo prazo aplicável. Se houver dependência desses recursos, impedir a virada até migrá-los e validá-los separadamente. Conferir suporte a escrita condicional no provedor. O inventário fica em memória. Buckets vazios exigem revisão manual. Esta cópia não substitui backup independente.

Diagnóstico opcional com o mesmo algoritmo e transporte HTTP restrito aos simuladores, em bucket separado, após subir os mocks:

    docker compose -p labdoc -f deploy/documentos/compose.yaml run --rm --entrypoint python3 teste -Bu /doc/ensaio_http.py

Não valida assinatura, credenciais, escrita condicional ou paginação da AWS CLI. Usar rede interna e mocks novos a cada ensaio.
