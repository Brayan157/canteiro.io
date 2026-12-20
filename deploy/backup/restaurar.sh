#!/bin/sh
# Restaura um backup num banco VAZIO e confere o resultado. Nunca restaura em cima do banco em uso.
# Uso (dentro do serviço "backup"):
#   restaurar.sh ultimo                       baixa o backup mais recente do bucket
#   restaurar.sh canteiro/2026/12/canteiro-...dump.enc   baixa esse caminho do bucket
#   restaurar.sh /backups/canteiro-...dump.enc           usa um arquivo local
# Destino: RESTORE_DATABASE_URL, RESTORE_DATABASE_USERNAME e RESTORE_DATABASE_PASSWORD.
set -eu
. /usr/local/bin/comum.sh

origem="${1:?informe ultimo, um caminho do bucket ou um arquivo local}"
[ -n "${RESTORE_DATABASE_URL:-}" ] || falhar "RESTORE_DATABASE_URL não informado"
[ "${RESTORE_DATABASE_URL}" != "${DATABASE_URL:-}" ] || falhar "o destino é o banco em uso; restaure num banco novo e vazio"
chave="$(chave_de_backup)"

trabalho="$(mktemp -d)"
trap 'rm -rf "$trabalho"' EXIT
umask 077

case "$origem" in
	/*)
		cp "$origem" "$trabalho/backup.enc"
		[ -f "$origem.sha256" ] && cp "$origem.sha256" "$trabalho/backup.sha256"
		;;
	*)
		usar_bucket
		prefixo="${BACKUP_S3_PREFIX:-canteiro}"
		if [ "$origem" = ultimo ]; then
			origem="$(aws_s3 ls --recursive "s3://$BACKUP_S3_BUCKET/$prefixo/" | awk '{print $4}' | grep '\.dump\.enc$' | sort | tail -n 1)"
			[ -n "$origem" ] || falhar "nenhum backup encontrado em s3://$BACKUP_S3_BUCKET/$prefixo/"
		fi
		echo "Baixando $origem"
		aws_s3 cp --only-show-errors "s3://$BACKUP_S3_BUCKET/$origem" "$trabalho/backup.enc"
		aws_s3 cp --only-show-errors "s3://$BACKUP_S3_BUCKET/$origem.sha256" "$trabalho/backup.sha256" || falhar "não foi possível baixar o manifesto SHA-256 do backup"
		;;
esac

if [ -f "$trabalho/backup.sha256" ]; then
	esperado="$(cut -d' ' -f1 "$trabalho/backup.sha256")"
	obtido="$(sha256sum "$trabalho/backup.enc" | cut -d' ' -f1)"
	[ "$esperado" = "$obtido" ] || falhar "a soma SHA-256 não confere; o arquivo está corrompido ou incompleto"
	echo "Soma SHA-256 conferida."
else
	falhar "manifesto SHA-256 ausente; recupere o arquivo .sha256 original antes de restaurar"
fi

openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass "file:$chave" -in "$trabalho/backup.enc" -out "$trabalho/backup.dump" \
	|| falhar "não foi possível decifrar; confira se a chave de backup é a mesma usada no backup"
rm -f "$trabalho/backup.enc"

usar_banco "$RESTORE_DATABASE_URL" "${RESTORE_DATABASE_USERNAME:-}" "${RESTORE_DATABASE_PASSWORD:-}"
tabelas="$(psql -XtAc "select count(*) from pg_tables where schemaname = 'public'")"
[ "$tabelas" = 0 ] || falhar "o banco de destino $PGDATABASE já tem $tabelas tabelas; use um banco novo e vazio"

pg_restore --no-owner --no-privileges --exit-on-error --single-transaction --dbname="$PGDATABASE" "$trabalho/backup.dump"

echo
echo "Restauração concluída em $PGDATABASE. Conferência:"
psql -X -v ON_ERROR_STOP=1 <<'SQL'
select 'versão do banco (Flyway)' as item, max(version::int)::text as valor from flyway_schema_history where success
union all select 'migrations com falha', count(*)::text from flyway_schema_history where not success
union all select 'empresas', count(*)::text from company
union all select 'usuários', count(*)::text from app_user
union all select 'obras', count(*)::text from obra
union all select 'contratos', count(*)::text from contract
union all select 'eventos de auditoria', count(*)::text from audit_event;
SQL
