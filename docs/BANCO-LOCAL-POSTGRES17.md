# PostgreSQL 17 local

O Compose aceita POSTGRES_IMAGE, POSTGRES_DATA_VOLUME e POSTGRES_VOLUME_EXTERNAL no .env ignorado pelo Git. Se omitidos, o Compose conserva a configuração anterior do projeto para evitar trocar os binários de um banco já existente.

Para novos ambientes compatíveis com a base restaurada, usar PostgreSQL 17 Debian trixie, UTF8 e en_US.utf8. Na máquina de desenvolvimento a imagem foi fixada pelo digest de postgres:17 em PostgreSQL 17.10 com glibc 2.41. O volume restaurado é externo e precisa existir antes do compose up. Os segredos ficam fora do repositório.

## Atualizações

- Antes de mudar imagem, conferir a versão do servidor, locale, extensões, volume montado e a versão da biblioteca de ordenação. Conferir também as credenciais de restauração e as chaves dos anexos.
- Para mudar de distribuição, fazer pg_dump, restaurar em um volume novo e validar os dados e índices antes de redirecionar o serviço. Preservar a origem para retorno. Nunca ligar dois servidores simultâneos ao mesmo volume.
- Conferir datcollversion e pg_database_collation_actual_version no banco de destino. Em ambiente gerenciado, usar a configuração de locale suportada pelo provedor e validar com restauração lógica. Não transportar o diretório de dados da máquina local para o servidor.
- A imagem do utilitário de backup é cliente PostgreSQL 17. Ela não determina a collation do servidor.
- Se precisar retornar, parar a API e reconciliar gravações posteriores antes de usar a configuração e o volume de origem. Não usar down -v. Após a troca, validar pg_amcheck, esquema do Flyway, catálogo, acesso e anexos.
