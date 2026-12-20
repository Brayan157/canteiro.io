#requires -Version 7.2
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9._/-]+:[a-zA-Z0-9_.-]+$')][string]$Previous,
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9._/-]+:[a-zA-Z0-9_.-]+$')][string]$Candidate,
    [Parameter(Mandatory)][ValidateRange(1,99999)][int]$From,
    [Parameter(Mandatory)][ValidateRange(1,99999)][int]$To
)
$ErrorActionPreference = 'Stop'
$timer = [Diagnostics.Stopwatch]::StartNew()
$network = "pre5-$([guid]::NewGuid().ToString('N'))"
$green = $null
$containers = [Collections.Generic.List[string]]::new()
function Invoke-LocalDocker {
    $output = & docker @args
    if ($LASTEXITCODE) { throw "Docker failed ($($args[0]))" }
    $output
}
function Start-LabContainer([string]$aliasName) {
    $id = Invoke-LocalDocker run --pull never --network $network --network-alias $aliasName -d @args
    $containers.Add($id)
    return $id
}
function Get-History([string]$name, [int]$expected) {
    $sql = "select version || ':' || coalesce(checksum::text,'?') || ':' || script from flyway_schema_history where success order by installed_rank"
    $rows = @(Invoke-LocalDocker exec $pg psql -U postgres -d $name -Atc $sql)
    $failed = Invoke-LocalDocker exec $pg psql -U postgres -d $name -Atc 'select count(*) from flyway_schema_history where not success'
    if ($failed -ne '0' -or $rows[-1] -cnotmatch "^$expected`:" -or $rows -match ':\?:') {
        throw "Unexpected Flyway state for $name (expected V$expected)"
    }
    return $rows
}
function Wait-Contract([string]$api, [string]$aliasName) {
    $deadline = [datetime]::UtcNow.AddMinutes(12)
    do {
        if ((Invoke-LocalDocker inspect -f '{{.State.Running}}' $api) -ne 'true') {
            throw "$aliasName stopped before readiness"
        }
        & docker exec $probe wget -q -T 60 -O /tmp/api.json "http://${aliasName}:8080/v3/api-docs" 2>$null
        if (!$LASTEXITCODE) {
            $spec = (Invoke-LocalDocker exec $probe cat /tmp/api.json) -join '' | ConvertFrom-Json -AsHashtable -Depth 100
            if (!$spec.openapi -or !$spec.paths.Count) { throw 'Missing OpenAPI contract' }
            Write-Host "$aliasName OpenAPI $($spec.openapi), $($spec.paths.Count) paths"
            return ($spec.paths.Keys | Sort-Object) -join '|'
        }
        Start-Sleep 6
    } while ([datetime]::UtcNow -lt $deadline)
    throw 'Readiness timeout'
}
if ($To -lt $From -or $Previous -match ':latest$' -or $Candidate -match ':latest$') { throw 'Use ordered, versioned images' }
$endpoint = Invoke-LocalDocker context inspect --format '{{.Endpoints.docker.Host}}'
if ($env:DOCKER_HOST -or $endpoint -notmatch '^(npipe:////\./pipe/|unix:///)') { throw 'Local Docker context required' }
$old = Invoke-LocalDocker image inspect --format '{{.Id}}' $Previous
$new = Invoke-LocalDocker image inspect --format '{{.Id}}' $Candidate
if ($old -eq $new) { throw 'Identical images' }
Write-Host "$Previous $old -> $Candidate $new"
$null = Invoke-LocalDocker network create --internal $network
try {
    $pg = Start-LabContainer db --tmpfs '/var/lib/postgresql/data:rw,size=512m' -e POSTGRES_HOST_AUTH_METHOD=trust postgres:17
    # A imagem Debian do PostgreSQL não inclui wget.
    $probe = Start-LabContainer probe alpine:latest tail -f /dev/null
    Invoke-LocalDocker exec $pg sh -ec 'for i in $(seq 1 360); do pg_isready -q -h 127.0.0.1 -U postgres && exit 0; sleep 1; done; exit 1'
    Invoke-LocalDocker exec $pg createdb -U postgres blue
    $common = @('-e','JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2','-e','SPRING_PROFILES_ACTIVE=local','-e','API_DOCS_PUBLIC=true',
        '-e','DATABASE_USERNAME=postgres','-e','DATABASE_PASSWORD=synthetic',
        '-e','MAIL_HOST=offline.invalid','-e','MAIL_FROM=lab@example.invalid')
    foreach ($key in 'JWT_SECRET','MFA_ENCRYPTION_KEY','EMPLOYEE_PAYMENT_ENCRYPTION_KEY','PAYABLE_PAYMENT_DATA_ENCRYPTION_KEY') {
        $common += @('-e',"$key=$([Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))")
    }
    $blue = Start-LabContainer blue @common -e DATABASE_URL=jdbc:postgresql://db:5432/blue $old
    $contract = Wait-Contract $blue blue
    $before = @(Get-History blue $From)
    $null = Invoke-LocalDocker stop -t 30 $blue
    try {
        Invoke-LocalDocker exec $pg sh -ec 'cd /tmp; pg_dump -U postgres -Fc blue -f blue.dump; sha256sum blue.dump > generation.sha256; createdb -U postgres green; sha256sum -c generation.sha256; pg_restore -U postgres -d green --single-transaction --exit-on-error blue.dump'
        if ((@(Get-History green $From) -join "|") -cne ($before -join "|")) { throw 'Restore mismatch' }
        $green = Start-LabContainer green @common -e DATABASE_URL=jdbc:postgresql://db:5432/green $new
        $null = Wait-Contract $green green
        $after = @(Get-History green $To)
        if (($after[0..($before.Count-1)] -join "|") -cne ($before -join "|")) { throw 'History changed' }
        Write-Host "Validated $($before.Count) historical migrations, $($after.Count - $before.Count) additional"
    } finally {
        if ($green) { $null = Invoke-LocalDocker stop -t 30 $green }
        $null = Invoke-LocalDocker start $blue
        if ((Wait-Contract $blue blue) -cne $contract -or (@(Get-History blue $From) -join "|") -cne ($before -join "|")) {
            throw 'Rollback mismatch'
        }
        Write-Host "Rollback V$From OK after $($timer.Elapsed.TotalSeconds) seconds"
    }
} finally {
    foreach ($id in $containers) { & docker rm -fv $id | Out-Null }
    Invoke-LocalDocker network rm $network
}
