# Armazenamento lógico por empresa

O [relatório](armazenamento.sql) acompanha o volume de arquivos referenciados pelo backend. Destina-se à operação interna com autorização transversal. Nunca disponibilize a consulta ou o resultado a usuários de empresa ou ao suporte comum. Não há cota, cobrança, bloqueio ou exclusão automática.

## Coleta manual

1. Confira o destino e a autorização. Prefira réplica de leitura atualizada e horário de baixa carga. Use conexão dedicada com credenciais protegidas pelo cliente PostgreSQL. O papel precisa de USAGE no schema public e SELECT apenas nas colunas usadas pelo SQL, com visibilidade das empresas autorizadas. Políticas de linha podem tornar o resultado parcial.
2. Na raiz do backend, com o serviço local do libpq previamente configurado para o destino autorizado, execute o comando abaixo. Substitua o nome de exemplo. Não informe senha na linha de comando.

   ```sh
   psql -X -v ON_ERROR_STOP=1 -d "service=canteiro_leitura" --csv -f deploy/monitoramento/armazenamento.sql
   ```

3. Aceite apenas execução com código zero. A transação é somente leitura, com espera de lock de até 3 s e limite de 60 s por comando. Em caso de erro confira versão do esquema, permissões, atraso da réplica e carga. Descarte saídas incompletas. Não remova fontes para obter sucesso.
4. Para acompanhar crescimento, compare coletas periódicas do mesmo ambiente por company_id e coleta_utc. Mantenha resultados em local interno restrito com retenção autorizada, fora do Git. Verifique variações de bytes e de referências sem tamanho separadamente. Investigue mudanças abruptas com a equipe responsável, conferindo alterações de cobertura e inventário agregado do storage antes de concluir que houve aumento ou perda física.

## Interpretação

Uma linha por UUID de empresa, inclusive inativas e vazias, em ordem decrescente de bytes conhecidos. A hora UTC é a do início da consulta. Cada referência persistida conta uma vez, sem deduplicação por conteúdo. Inclui histórico, retiradas, rejeições e quarentenas enquanto houver metadados.

- **referencias** inclui documentos de medição, anexos de NF, PDFs de boleto, fotos do diário, ASOs, certificados de treinamento, exames ocupacionais, documentos contratuais e de períodos de emprego, notas de fornecedor, anexos de recebimento, comprovantes de pagamento manual da plataforma, fotos de funcionários e logotipos. Instruções e pagamentos sem arquivo ficam de fora.
- **sem_tamanho** indica quantas dessas referências não têm tamanho registrado, incluindo fotos de funcionários e logotipos. Se positivo, mesmo zero bytes conhecidos pode representar arquivos existentes.
- **bytes_conhecidos** soma tamanhos lógicos registrados. **mib_conhecidos** divide por 1.048.576 e arredonda para duas casas. Compare os bytes para evitar perda de precisão.

O SQL não acessa objetos nem confirma sua existência. Cifragem, versões do provedor, referências obsoletas, objetos órfãos, temporários, backups e espaço do PostgreSQL podem explicar diferenças de ocupação. Revise a cobertura ao adicionar fontes de arquivos. Não use estes totais para faturamento.

## Teste local

Na raiz, com PowerShell 7, Docker local e imagem postgres:17-alpine já disponível, execute `./deploy/monitoramento/Test-Storage.ps1`. O script cria um contêiner sem rede externa, portas publicadas ou dados persistentes. Executa os scripts SQL locais em ordem numérica para verificar compatibilidade de leitura, sem iniciar a API ou o Flyway. Em outro banco do mesmo contêiner, compara o resultado com valores esperados para quatro empresas sintéticas usando um papel com SELECT. O bloco finally encerra o contêiner descartável.
