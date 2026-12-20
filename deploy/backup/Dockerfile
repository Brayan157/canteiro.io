# Ferramenta de backup do banco: pg_dump/pg_restore 17, openssl para cifrar e aws-cli para o bucket.
# A versão do PostgreSQL daqui precisa ser igual ou maior que a do banco gerenciado.
FROM postgres:17-alpine
RUN apk add --no-cache openssl aws-cli
COPY backup.sh restaurar.sh verificar-recencia.sh comum.sh /usr/local/bin/
RUN chmod 755 /usr/local/bin/verificar-recencia.sh /usr/local/bin/backup.sh /usr/local/bin/restaurar.sh
ENTRYPOINT ["/usr/local/bin/backup.sh"]
