#!/bin/sh
# Gera os segredos de produção NO SERVIDOR, uma única vez. Não rode de novo depois que houver dados:
# trocar uma chave torna ilegíveis os arquivos e dados já cifrados com ela.
# Uso, a partir desta pasta:  sh gerar-segredos.sh
set -eu
cd "$(dirname "$0")"

if [ -e secrets ]; then
	echo "A pasta secrets/ já existe. Nada foi alterado." >&2
	exit 1
fi

umask 022
mkdir secrets
# Chaves em arquivo: 32 bytes em base64 (anexos de ASO, certificados, exames e PDFs de contrato).
for name in aso certificates exams contract-documents; do
	openssl rand -base64 32 | tr -d '\n' > "secrets/$name.key"
done
# Chave que cifra os backups do banco. Sem ela, nenhum backup pode ser restaurado.
openssl rand -base64 48 | tr -d '\n' > secrets/backup.key
# Os arquivos precisam ser legíveis pelo usuário da API dentro do container. Proteja a pasta deploy/
# no servidor (chmod 700 no diretório pai) para que outros usuários da máquina não cheguem até eles.
chmod 755 secrets
chmod 644 secrets/*.key

echo "Chaves em arquivo criadas em deploy/secrets/."
echo
echo "Cole estes valores no .env.prod (cada um é diferente):"
echo "JWT_SECRET=$(openssl rand -base64 48 | tr -d '\n')"
echo "EMPLOYEE_PAYMENT_ENCRYPTION_KEY=$(openssl rand -base64 48 | tr -d '\n')"
echo "PAYABLE_PAYMENT_DATA_ENCRYPTION_KEY=$(openssl rand -base64 48 | tr -d '\n')"
echo "MFA_ENCRYPTION_KEY=$(openssl rand -base64 32 | tr -d '\n')"
echo
echo "Guarde uma cópia de deploy/secrets/ e desses valores num cofre de senhas, fora do servidor."
echo "Sem eles, os arquivos e dados cifrados não podem ser recuperados."
