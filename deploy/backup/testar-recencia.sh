#!/bin/sh
# Rodar na imagem de backup com --network none. Simula somente a listagem S3.
set -eu
export BACKUP_S3_BUCKET=qa BACKUP_S3_ACCESS_KEY=qa BACKUP_S3_SECRET_KEY=qa BACKUP_MAX_AGE_HOURS=26
pasta="$(mktemp -d)"
trap 'rm -rf "$pasta"' EXIT
export PATH="$pasta:$PATH"
printf '%s\n' '#!/bin/sh' 'test "$CENARIO" != indisponivel || exit 2' 'printf "%s\n" "$LISTA"' > "$pasta/aws"
chmod 700 "$pasta/aws"
verificar() {
  export CENARIO="$1" LISTA="$2"
  if sh /usr/local/bin/verificar-recencia.sh > "$pasta/log" 2>&1; then status=0; else status=1; fi
  if [ "$status" != "$3" ]; then cat "$pasta/log"; exit 1; fi
  echo "OK $1"
}
linha() {
  printf '2026-01-01 00:00:00 512 canteiro/qa/canteiro-%s.dump.enc' "$(date -u -d "@$1" +%Y%m%dT%H%M%SZ)"
}
t="$(date +%s)"
atual="$(linha "$t")"
velho="$(linha "$((t-100000))")"
futuro="$(linha "$((t+86400))")"
verificar recente "$atual
$atual.sha256" 0
verificar indisponivel "" 1
verificar vazio "" 1
verificar incompleto "$atual" 1
verificar vencido "$velho
$velho.sha256" 1
verificar futuro "$futuro
$futuro.sha256" 1
verificar manifesto_errado "$atual
$velho.sha256" 1
verificar arquivo_vazio "$(echo "$atual" | sed 's/ 512 / 0 /')
$atual.sha256" 1
