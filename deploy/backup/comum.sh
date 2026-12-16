# Funções compartilhadas por backup.sh e restaurar.sh. Não é executado sozinho.

falhar() {
	echo "ERRO: $*" >&2
	exit 1
}

# Converte uma URL JDBC (jdbc:postgresql://host:5432/banco?sslmode=require) nas variáveis PG* do psql.
usar_banco() {
	url="$1"
	usuario="$2"
	senha="$3"
	case "$url" in
		jdbc:postgresql://*) resto="${url#jdbc:postgresql://}" ;;
		*) falhar "a URL do banco precisa começar com jdbc:postgresql://" ;;
	esac
	endereco="${resto%%/*}"
	banco_e_parametros="${resto#*/}"
	PGDATABASE="${banco_e_parametros%%\?*}"
	PGHOST="${endereco%%:*}"
	PGPORT=5432
	case "$endereco" in *:*) PGPORT="${endereco##*:}" ;; esac
	PGSSLMODE=prefer
	case "$banco_e_parametros" in
		*sslmode=*) PGSSLMODE="$(printf '%s' "$banco_e_parametros" | sed -n 's/.*sslmode=\([a-z-]*\).*/\1/p')" ;;
	esac
	PGUSER="$usuario"
	PGPASSWORD="$senha"
	[ -n "$PGHOST" ] && [ -n "$PGDATABASE" ] && [ -n "$PGUSER" ] || falhar "banco, servidor ou usuário não informado"
	export PGHOST PGPORT PGDATABASE PGUSER PGPASSWORD PGSSLMODE
}

chave_de_backup() {
	arquivo="${BACKUP_KEY_FILE:-/run/canteiro-secrets/backup.key}"
	[ -s "$arquivo" ] || falhar "chave de backup ausente em $arquivo (gere com gerar-segredos.sh)"
	printf '%s' "$arquivo"
}

# Opções do aws-cli: endpoint próprio (R2, B2, MinIO) só quando informado.
aws_s3() {
	if [ -n "${BACKUP_S3_ENDPOINT:-}" ]; then
		aws --endpoint-url "$BACKUP_S3_ENDPOINT" s3 "$@"
	else
		aws s3 "$@"
	fi
}

usar_bucket() {
	[ -n "${BACKUP_S3_BUCKET:-}" ] || falhar "BACKUP_S3_BUCKET não informado"
	export AWS_ACCESS_KEY_ID="${BACKUP_S3_ACCESS_KEY:?BACKUP_S3_ACCESS_KEY não informado}"
	export AWS_SECRET_ACCESS_KEY="${BACKUP_S3_SECRET_KEY:?BACKUP_S3_SECRET_KEY não informado}"
	export AWS_DEFAULT_REGION="${BACKUP_S3_REGION:-auto}"
	# R2 e outros compatíveis ainda não aceitam as somas de verificação novas do aws-cli.
	export AWS_REQUEST_CHECKSUM_CALCULATION=when_required
	export AWS_RESPONSE_CHECKSUM_VALIDATION=when_required
}
