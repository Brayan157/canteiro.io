#requires -Version 7.2
$ErrorActionPreference = 'Stop'
$script = (Get-Content -Raw "$PSScriptRoot/document-generation.sh").Replace("`r","")
$checks = @'
set -eu
cd /tmp
mkdir -p input/tenant
for area in aso contracts certificates exams attachments; do
    head -c 2048 /dev/urandom > "input/tenant/$area file"
done
sh generation.sh backup input safe
sh generation.sh restore safe new
diff -r input new/objects
reject() {
    if sh generation.sh "$@"; then exit 1; fi
    [ ! -e "$3/COMPLETE" ] || exit 1
}
if sh generation.sh restore safe new; then exit 1; fi
touch safe/objects/unexpected
reject restore safe extra
rm safe/objects/unexpected
echo bad > "safe/objects/tenant/aso file"
reject restore safe corrupt
rm "safe/objects/tenant/aso file"
reject restore safe missing
ln -s /etc/hosts input/link
reject backup input linked
echo "5 documents restored, overwrite/extra/corrupt/missing/symlink rejected"
'@
"cat > /tmp/generation.sh <<'END_SCRIPT'`n$script`nEND_SCRIPT`n$checks" | docker run --rm --network none --pull never -i alpine:latest sh -ec 'tr -d "\r" > /tmp/test.sh; sh /tmp/test.sh'
if ($LASTEXITCODE) { throw 'Document recovery check failed' }
