#!/bin/sh
# Backup lógico do banco: pg_dump, cifra com a chave de backup e envia ao bucket de backups.
# Rodado pelo serviço "backup" do docker-compose.prod.yml (veja o LEIA-ME, seção Backup).
set -eu
. /usr/local/bin/comum.sh

usar_banco "${DATABASE_URL:?DATABASE_URL não informado}" "${DATABASE_USERNAME:-}" "${DATABASE_PASSWORD:-}"
usar_bucket
chave="$(chave_de_backup)"

momento="$(date -u +%Y%m%dT%H%M%SZ)"
pasta="${BACKUP_LOCAL_DIR:-/backups}"
nome="canteiro-$momento.dump.enc"
mkdir -p "$pasta"
umask 077

# Um erro em qualquer etapa do pipe precisa falhar o backup inteiro: o dump vai para um arquivo
# temporário antes de ser cifrado, para que um pg_dump interrompido não vire backup "válido".
temporario="$pasta/.em-andamento-$momento.dump"
trap 'rm -f "$temporario"' EXIT
pg_dump --format=custom --compress=6 --no-owner --no-privileges --file="$temporario"
pg_restore --list "$temporario" > /dev/null || falhar "o arquivo gerado pelo pg_dump não é legível"

openssl enc -aes-256-cbc -pbkdf2 -iter 200000 -salt -pass "file:$chave" -in "$temporario" -out "$pasta/$nome"
rm -f "$temporario"
sha256sum "$pasta/$nome" | sed "s#  $pasta/#  #" > "$pasta/$nome.sha256"

destino="s3://$BACKUP_S3_BUCKET/${BACKUP_S3_PREFIX:-canteiro}/$(date -u +%Y/%m)"
# Publique o manifesto primeiro. A busca pelo último dump só enxerga backups completos.
aws_s3 cp --only-show-errors "$pasta/$nome.sha256" "$destino/$nome.sha256"
aws_s3 cp --only-show-errors "$pasta/$nome" "$destino/$nome"

# Cópias locais servem só para restaurar rápido; o bucket é a cópia de verdade.
find "$pasta" -name 'canteiro-*.dump.enc*' -mtime "+${BACKUP_LOCAL_KEEP_DAYS:-3}" -delete

tamanho="$(du -h "$pasta/$nome" | cut -f1)"
echo "Backup concluído: $destino/$nome ($tamanho)"
