#requires -Version 7.4
# Ensaio local. Nunca redireciona a API nem grava no banco de origem.
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$source = 'canteiro-postgres'
$target = 'dr-db-' + [guid]::NewGuid().ToString('N')
$clock = [Diagnostics.Stopwatch]::StartNew()
function Read-Manifest([string]$server) {
@'
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL timezone='UTC';
SET LOCAL extra_float_digits=3;
SET LOCAL search_path=public,pg_catalog;
SELECT format('SELECT %L,count(*),sha256(convert_to(coalesce(string_agg(h, '''' ORDER BY h COLLATE "C"),''''),''UTF8'')) FROM (SELECT encode(sha256(convert_to(to_jsonb(t)::text,''UTF8'')),''hex'') h FROM %I.%I t) x',tablename,schemaname,tablename)
FROM pg_tables WHERE schemaname='public' ORDER BY tablename COLLATE "C"
\gexec
SELECT format('SELECT %L,last_value,is_called FROM %I.%I',sequencename,schemaname,sequencename)
FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename COLLATE "C"
\gexec
SELECT 'balance',count(*),sha256(convert_to(string_agg(row_to_json(b)::text,'|' ORDER BY company_id,kind,status),'UTF8'))
FROM (SELECT company_id,kind,status,sum(original_amount) FROM (
SELECT company_id,'P' kind,status,original_amount FROM payable UNION ALL
SELECT company_id,'R',status,original_amount FROM receivable
) v GROUP BY company_id,kind,status) b;
SELECT 'fk',count(*),count(*) FILTER (WHERE NOT convalidated) FROM pg_constraint WHERE contype='f' AND connamespace='public'::regnamespace;
SELECT 'flyway',max(version::int),count(*) FILTER (WHERE NOT success) FROM flyway_schema_history;
SELECT 'indexes',count(*),count(*) FILTER (WHERE NOT indisvalid) FROM pg_index WHERE indrelid IN (SELECT oid FROM pg_class WHERE relnamespace='public'::regnamespace);
COMMIT;
'@ | docker exec -i $server sh -ec 'exec psql -XAtq -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
}
function Assert-EqualManifest($left,$right) {
    if (($left -join '|') -cne ($right -join '|')) {
        $diff = Compare-Object $left $right -CaseSensitive | ForEach-Object {($_.InputObject -split '\|')[0]} | Sort-Object -Unique
        throw "Divergência em $diff. Repita com gravações suspensas."
    }
}
$endpoint = docker context inspect --format '{{.Endpoints.docker.Host}}'
if ($env:DOCKER_HOST -or $endpoint -notmatch '^(npipe:////\./pipe/|unix:///)') {
    throw 'Use um contexto Docker local sem DOCKER_HOST'
}
$image = docker inspect --format '{{.Image}}' $source
$before = Read-Manifest $source
if (!($before -match '^company\|') -or ($before -match '^(fk|flyway|indexes)\|\d+\|[1-9]')) {throw 'Origem inconsistente'}
$id = docker run -d --rm --network none --name $target --tmpfs /var/lib/postgresql/data:rw,size=512m -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_DB=drtest -e POSTGRES_USER=postgres $image -c "listen_addresses="
try {
    docker exec $id sh -ec 'for i in $(seq 1 60); do if [ "$(cat /proc/1/comm)" = postgres ] && pg_isready -q -U postgres -d drtest; then exit 0; fi; sleep 1; done; exit 1'
    docker exec $source sh -ec 'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc --lock-wait-timeout=5s' |
        docker exec -i $id sh -ec 'umask 077; cat >/var/lib/postgresql/data/dr.dump; pg_restore -U postgres -d drtest -1 -O -x /var/lib/postgresql/data/dr.dump'
    docker exec $id pg_amcheck -U postgres --install-missing drtest
    $after = Read-Manifest $id
    Assert-EqualManifest $before $after
    $after -match '^(company|contract|app_user|obra|receivable|payable|audit_event|fk|indexes|flyway|balance)\|' | ForEach-Object {($_ -split '\|')[0..1] -join '='}
    "tabelas=" + ($after -match '^[^|]+\|\d+\|\\x' | Where-Object {$_ -notmatch '^balance\|'}).Count
    # Falha deliberada em cópia descartável de um título, sem trocar a quantidade.
    docker exec $id psql -X -U postgres -d drtest -v ON_ERROR_STOP=1 -c 'UPDATE payable SET original_amount=original_amount+0.01 WHERE id=(SELECT id FROM payable LIMIT 1)'
    $changed = Read-Manifest $id
    foreach ($key in 'payable','balance') {
        $pattern = "^$key\|"
        if (($after -match $pattern)[0] -eq ($changed -match $pattern)[0]) {throw "Teste negativo inconclusivo em $key"}
    }
    'Divergência de um centavo detectada no conteúdo e no agrupamento por empresa.'
} finally {
    docker stop -t 10 $id | Out-Null
}
Assert-EqualManifest $before (Read-Manifest $source)
"Origem reconferida. Duração em segundos: " + [math]::Round($clock.Elapsed.TotalSeconds,2)

