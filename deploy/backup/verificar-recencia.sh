#!/bin/sh
# Checagem leve do par remoto. Não comprova integridade nem substitui o ensaio.
set -eu
. /usr/local/bin/comum.sh
usar_bucket
limite="${BACKUP_MAX_AGE_HOURS:-26}"
case "$limite" in ''|0*|*[!0-9]*) falhar "limite de horas inválido" ;; esac
[ "$limite" -le 720 ] || falhar "limite superior a 30 dias"
umask 077
lista="$(mktemp)"
trap 'rm -f "$lista"' EXIT
aws_s3 ls --recursive "s3://$BACKUP_S3_BUCKET/${BACKUP_S3_PREFIX:-canteiro}/" > "$lista" || falhar "falha ao listar backups"
agora="$(date -u +%s)"
formato='+%Y%m%dT%H%M%SZ'
inicio="$(date -u -d "@$((agora - limite * 3600))" "$formato")"
fim="$(date -u -d "@$agora" "$formato")"
awk -v inicio="$inicio" -v fim="$fim" '
  $3 > 0 {
    key=$4
    n=split(key,partes,"/")
    nome=partes[n]
    if (nome ~ /^canteiro-[0-9]+T[0-9]+Z\.dump\.enc$/ && length(nome)==34 && substr(nome,18,1)=="T") {
      hora=substr(nome,10,16)
      if (hora >= inicio && hora <= fim && hora > ultima) { ultima=hora; selecionado=key }
    }
    if (nome ~ /\.dump\.enc\.sha256$/) manifestos[key]=1
  }
  END {
    if (!selecionado || !manifestos[selecionado ".sha256"]) exit 1
    print "Par remoto recente encontrado (UTC)", ultima
  }
' "$lista" || falhar "backup remoto ausente, vencido ou sem manifesto"
