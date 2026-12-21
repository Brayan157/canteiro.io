# Executar com PowerShell 7 na raiz do backend. Apenas Docker local descartável.
$ErrorActionPreference = 'Stop'
$report = Get-Content -Raw "$PSScriptRoot/armazenamento.sql"
$files = Get-ChildItem "$PSScriptRoot/../../src/main/resources/db/migration/V*__*.sql" |
    Sort-Object { [int]$_.Name.Split('_')[0].Substring(1) }
$name = "storage-test-$([guid]::NewGuid().ToString('N'))"

function Invoke-IsolatedSql([string]$sql, [string]$database = 'postgres', [string]$role = 'postgres') {
    $result = $sql | docker exec -i $name psql -XqAt -v ON_ERROR_STOP=1 -U $role -d $database
    if ($LASTEXITCODE) { throw "Falha no PostgreSQL de teste ($database)" }
    return $result
}

docker run --rm -d --pull=never --network none --name $name --tmpfs /var/lib/postgresql/data -e POSTGRES_HOST_AUTH_METHOD=trust postgres:17-alpine | Out-Null
if ($LASTEXITCODE) { throw 'Não foi possível iniciar o PostgreSQL isolado' }
try {
    for ($i = 0; $i -lt 60; $i++) {
        docker exec $name pg_isready -h 127.0.0.1 -U postgres *> $null
        if (!$LASTEXITCODE) { break }
        Start-Sleep -Milliseconds 500
    }
    if ($LASTEXITCODE) { throw 'PostgreSQL indisponível' }
    $schema = ($files | ForEach-Object { Get-Content -Raw -LiteralPath $_.FullName }) -join "`n"
    Invoke-IsolatedSql "BEGIN;`n$schema`nCOMMIT;" | Out-Null
    Invoke-IsolatedSql $report | Out-Null
    Write-Output "Consulta compatível com $($files.Count) scripts até $($files[-1].Name)"
    Invoke-IsolatedSql 'CREATE DATABASE amostra; CREATE ROLE leitor LOGIN; ALTER ROLE leitor SET default_transaction_read_only = on;'
    Invoke-IsolatedSql @'
CREATE TABLE company (id uuid, logo text);
CREATE TABLE employee (company_id uuid, photo_storage_key text);
CREATE TABLE measurement_document (company_id uuid, content_size bigint);
CREATE TABLE invoice_attachment (LIKE measurement_document);
CREATE TABLE receivable_settlement_attachment (LIKE measurement_document);
CREATE TABLE payable_payment_instruction (company_id uuid, pdf_size bigint, pdf_storage_key text);
CREATE TABLE platform_charge_manual_payment (company_id uuid, proof_size integer, proof_storage_key text);
CREATE TABLE work_diary_photo (company_id uuid, size_bytes integer);
CREATE TABLE employee_aso_attachment (LIKE work_diary_photo);
CREATE TABLE employee_training_certificate (LIKE work_diary_photo);
CREATE TABLE employee_occupational_exam_attachment (LIKE work_diary_photo);
CREATE TABLE contract_document (LIKE work_diary_photo);
CREATE TABLE employment_period_document (LIKE work_diary_photo);
CREATE TABLE payable_supplier_invoice (LIKE work_diary_photo);
INSERT INTO company SELECT md5(n::text)::uuid, CASE WHEN n IN (1,4) THEN 'logo' END FROM generate_series(1,4) n;
INSERT INTO employee VALUES (md5('1')::uuid,'foto'),(md5('2')::uuid,NULL);
INSERT INTO measurement_document VALUES (md5('1')::uuid,2147483648),(md5('2')::uuid,1048576);
INSERT INTO invoice_attachment VALUES (md5('1')::uuid,1);
INSERT INTO receivable_settlement_attachment VALUES (md5('1')::uuid,2);
INSERT INTO payable_payment_instruction VALUES (md5('1')::uuid,4,'pdf'),(md5('3')::uuid,NULL,NULL);
INSERT INTO platform_charge_manual_payment VALUES (md5('1')::uuid,8,'proof'),(md5('3')::uuid,NULL,NULL);
INSERT INTO work_diary_photo VALUES (md5('1')::uuid,16);
INSERT INTO employee_aso_attachment VALUES (md5('1')::uuid,32);
INSERT INTO employee_training_certificate VALUES (md5('1')::uuid,64);
INSERT INTO employee_occupational_exam_attachment VALUES (md5('1')::uuid,128);
INSERT INTO contract_document VALUES (md5('1')::uuid,256);
INSERT INTO employment_period_document VALUES (md5('1')::uuid,512);
INSERT INTO payable_supplier_invoice VALUES (md5('1')::uuid,1024);
GRANT SELECT ON ALL TABLES IN SCHEMA public TO leitor;
'@ amostra
    $actual = @(Invoke-IsolatedSql $report amostra leitor | ForEach-Object { ($_ -split '\|',2)[1] })
    $expected = @(Invoke-IsolatedSql @'
SELECT md5(n::text)::uuid, resultado FROM (VALUES
(1,'14|2|2147485695|2048.00'), (2,'1|0|1048576|1.00'), (3,'0|0|0|0.00'), (4,'1|1|0|0.00')
) AS dados(n,resultado) ORDER BY n;
'@ amostra)
    if ($actual.Count -ne 4 -or (Compare-Object $expected $actual) -or $actual[0] -ne $expected[0]) {
        throw "Totais incorretos ou exposição inesperada de dados: $actual"
    }
    Write-Output 'OK: quatro empresas, 14 fontes, totais e isolamento com papel de leitura.'
} finally {
    docker stop -t 3 $name | Out-Null
    if ($LASTEXITCODE) { throw "Verificar encerramento de $name" }
}
