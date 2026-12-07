param(
    [Parameter(Mandatory)][string]$Jar,
    [string]$Java = 'java.exe',
    [string]$FrontendOrigin = 'http://localhost:5173'
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$jarFile = (Resolve-Path -LiteralPath $Jar).Path
$run = (New-Item -ItemType Directory -Force (Join-Path $repo 'tmp/contract-pdf-qa')).FullName
$database = 'canteiro-contract-pdf-qa-postgres'
$dbPort = 55483
$apiPort = 18193

function LocalSecret([string]$name) {
    $path = Join-Path $run $name
    if (!(Test-Path -LiteralPath $path)) {
        $random = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
        [IO.File]::WriteAllText($path, [Convert]::ToBase64String($random))
    }
    return Get-Content -LiteralPath $path -Raw
}

$env:POSTGRES_PASSWORD = LocalSecret 'postgres.key'
$env:DATABASE_PASSWORD = $env:POSTGRES_PASSWORD
$env:DATABASE_URL = "jdbc:postgresql://127.0.0.1:$dbPort/contract_pdf_qa"
$env:DATABASE_USERNAME = 'contract_pdf_qa'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = "$apiPort"
$env:SPRING_PROFILES_ACTIVE = 'local,aso-synthetic'
$env:SPRING_FLYWAY_ENABLED = 'true'
$env:SPRING_JPA_SHOW_SQL = 'false'
$env:JWT_SECRET = LocalSecret 'jwt.key'
$env:EMPLOYEE_PAYMENT_ENCRYPTION_KEY = LocalSecret 'payment.key'
$env:PAYABLE_PAYMENT_DATA_ENCRYPTION_KEY = LocalSecret 'payable.key'
$env:SECURITY_ASO_SYNTHETIC_KEY = LocalSecret 'aso.key'
$null = LocalSecret 'contract-documents.key'
$env:SECURITY_CONTRACT_DOCUMENTS_KEY_FILE = Join-Path $run 'contract-documents.key'
$env:SECURITY_ASO_CLAMD_LOOPBACK_PORT = '18194'
$env:BOOTSTRAP_PLATFORM_OWNER_ENABLED = 'false'
$env:BOOTSTRAP_TRUST_UNLOCK_DEMO_ENABLED = 'false'
$env:ASAAS_ENABLED = 'false'
$env:MAIL_HOST = '127.0.0.1'
$env:MAIL_PORT = '1'
$env:MAIL_FROM = 'qa-contratos@example.test'
$env:SUBSCRIPTION_DUNNING_ENABLED = 'false'
$env:NOTIFICATION_DELIVERY_ENABLED = 'false'
$env:PAYMENT_SYNCHRONIZATION_ENABLED = 'false'
$env:LOCAL_STORAGE_BASE_PATH = Join-Path $run 'private-storage'
$env:CORS_ALLOWED_ORIGINS = $FrontendOrigin

if (Get-NetTCPConnection -State Listen -LocalPort $apiPort,18194 -ErrorAction SilentlyContinue) {
    throw 'QA porta 18193 ou 18194 já está em uso.'
}
$existing = docker ps -a --filter "name=^/$database$" --format '{{.Names}}'
if ($LASTEXITCODE -ne 0) { throw 'Docker indisponível.' }
if ($existing) {
    $guard = docker inspect --format '{{index .Config.Labels "canteiro.purpose"}} {{(index (index .HostConfig.PortBindings "5432/tcp") 0).HostPort}} {{(index (index .HostConfig.PortBindings "5432/tcp") 0).HostIp}}' $database
    if ($LASTEXITCODE -ne 0 -or $guard -ne "contract-pdf-qa $dbPort 127.0.0.1") { throw 'Banco QA divergente.' }
    docker start $database | Out-Null
} else {
    docker run -d --name $database --label 'canteiro.purpose=contract-pdf-qa' -p "127.0.0.1:${dbPort}:5432" -e POSTGRES_PASSWORD -e POSTGRES_USER=contract_pdf_qa -e POSTGRES_DB=contract_pdf_qa postgres:17-alpine | Out-Null
}
if ($LASTEXITCODE -ne 0) { throw 'Falha ao iniciar banco QA.' }
$ready = $false
for ($attempt = 0; $attempt -lt 25; $attempt++) {
    docker exec $database pg_isready -h 127.0.0.1 -U contract_pdf_qa -d contract_pdf_qa *> $null
    if ($LASTEXITCODE -eq 0) { $ready = $true; break }
    Start-Sleep -Seconds 1
}
if (!$ready) { throw 'Banco QA não ficou pronto.' }

$scannerArgs = @(('"' + (Join-Path $PSScriptRoot 'contract-pdf-scan.cjs') + '"'), ('"' + (Join-Path $run 'contrato-qa.pdf') + '"'))
$scanner = Start-Process -FilePath 'node.exe' -ArgumentList $scannerArgs -WorkingDirectory $run -WindowStyle Hidden -PassThru
$javaArgs = @('-jar', ('"' + $jarFile + '"'))
$api = Start-Process -FilePath $Java -ArgumentList $javaArgs -WorkingDirectory $run -WindowStyle Hidden -RedirectStandardOutput (Join-Path $run 'api.out.log') -RedirectStandardError (Join-Path $run 'api.err.log') -PassThru
$success = $false
try {
    $deadline = [DateTime]::UtcNow.AddSeconds(145)
    do {
        if ($api.HasExited -or $scanner.HasExited) { throw 'API ou simulador QA encerrou. Confira api.out.log e api.err.log.' }
        curl.exe --noproxy '*' -fsS --max-time 4 "http://127.0.0.1:$apiPort/v3/api-docs" -o (Join-Path $run 'active.openapi.json') 2>$null
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep -Seconds 2
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($LASTEXITCODE -ne 0) { throw 'API QA não ficou pronta.' }
    $doc = Get-Content -Raw (Join-Path $run 'active.openapi.json') | ConvertFrom-Json -AsHashtable
    if (!$doc.paths.Contains('/api/v1/company/contracts/{contractId}/document')) { throw 'JAR QA sem o contrato dos PDFs.' }
    $password = LocalSecret 'qa-user.key'
    Get-Content -Raw (Join-Path $PSScriptRoot 'contract-pdf-fixtures.sql') |
        docker exec -i $database psql -X -q -v ON_ERROR_STOP=1 --set "qa_password=$password" -U contract_pdf_qa -d contract_pdf_qa
    if ($LASTEXITCODE -ne 0) { throw 'Falha ao criar registros sintéticos de QA.' }
    $success = $true
    Write-Output "API QA http://127.0.0.1:$apiPort | PID API=$($api.Id) | PID scanner=$($scanner.Id)"
    Write-Output "Login sintético qa-contratos@example.test | senha em $run/qa-user.key"
    Write-Output "PDF sintético em $run/contrato-qa.pdf"
} finally {
    if (!$success) {
        foreach ($process in @($api, $scanner)) {
            if (!$process.HasExited) { Stop-Process -InputObject $process }
        }
    }
}
