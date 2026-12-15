# F08-05 • Central de monitoramento da plataforma

Acesse **Visão da plataforma** em `/plataforma/visao-geral` como PLATFORM_OWNER. A tela consulta `GET /api/v1/platform/monitoring` ao abrir, ao atualizar e a cada minuto em primeiro plano. Não exige configuração adicional nem cria tabelas.

## Contrato

A autenticação e o contexto de operador da plataforma são obrigatórios. A consulta verifica o papel antes de obter agregados globais, sem aceitar empresa-alvo. Sem autenticação retorna 401. Funcionários e suporte recebem 403. O sucesso usa 200 e Cache-Control no-store. A resposta não contém dados cadastrais, identificadores individuais, caminhos, tokens, destinatários ou exceções.

- `observedAt` marca a leitura em UTC. `api=UP` comprova que a rota respondeu. `database` reflete SELECT 1. Se o banco impedir a autenticação, a rota pode falhar antes da sondagem. O painel informa falha de consulta e descarta a exibição dos números anteriores.
- `traffic` acumula requisições síncronas de /api/ nesta instância desde `since`, exceto o próprio monitoramento. Erros incluem 5xx e exceções propagadas. A latência média em ms inteiros mede tempo do filtro até a resposta e fica nula sem amostras. Reiniciar a JVM zera os contadores. Não há série histórica nem agregação de réplicas.
- `business` contém contagens de empresas cadastradas e ativas, cobranças da plataforma PENDING e OVERDUE, avisos de cobrança PENDING_DELIVERY e DELIVERY_FAILED, sessões distintas com refresh vigente e não revogado e anexos ASO em quarentena. Uma sessão vigente não comprova presença online. As consultas usam somente agregados, sem leitura de conteúdo de anexos. Falha de consulta deixa o bloco indisponível.
- `databaseBytes` mede o tamanho do banco PostgreSQL em bytes. A tela apresenta MiB. O espaço livre e a disponibilidade do armazenamento de arquivos, do antivírus e do último backup não têm sondagem integrada. `storage`, `antivirus` e `backup` retornam UNAVAILABLE. A fila de avisos não mede conectividade SMTP.

## Alertas locais e triagem

O filtro registra WARN com event=platform_alert e code=RECENT_SERVER_ERROR ao detectar falha. O painel mostra o alerta por cinco minutos após o último erro. Verifique os logs internos por horário. Ao consultar o painel, DATABASE_DOWN sinaliza falha na sondagem, METRICS_UNAVAILABLE indica leitura parcial e EMAIL_FAILURE indica avisos com erro. Verifique respectivamente conectividade do PostgreSQL, permissões e esquema de leitura ou a fila de avisos de cobrança. A consulta não reenvia mensagens.

Sem processo externo de vigilância, envio a terceiros ou teste destrutivo. Uma queda total da aplicação só pode ser percebida pelo navegador já aberto ou por monitor externo. Não há garantia de alerta com painel fechado para banco ou e-mail.

## Validação local

Os testes MonitoringIntegrationTest e MonitoringFailureTest usam MockMvc, PostgreSQL descartável do Testcontainers e falhas simuladas. Execute com Java 21 e Docker disponíveis.

~~~powershell
./gradlew.bat -PbuildOutputDir=build/pre2 --project-cache-dir .gradle/pre2 --max-workers=2 test --tests '*platform.monitoring.*'
~~~

No repositório canteiro-front, execute `npm test -- src/features/platform-monitoring`. O painel usa o cliente autenticado, TanStack Query e validação de resposta em tempo de execução. A integração não depende de dados de demonstração.

### Evidência de 14/12/2026

- Gradle offline com saída build/pre2 concluiu em 3 min 14 s. Os dois testes passaram. O teste de integração verificou acesso anônimo, duas empresas, suporte, proprietário, tráfego de rota comum, ausência de dados cadastrais, cabeçalho de cache e publicação da operação e do schema no OpenAPI do contexto de teste.
- O teste de falhas simulou HTTP 503 e perda de conexão JDBC, conferiu omissão da mensagem interna e expiração do alerta após cinco minutos.
- Quatro testes Vitest passaram. TypeScript da aplicação, Oxlint do recorte e build Vite em output/pre2-web passaram. A origem do build foi https://api.monitoring.test, fictícia e exclusiva do ensaio. O cliente usa schema Zod local, sem regeneração dos tipos compartilhados.
- Chromium com recursos locais interceptados e API sintética mostrou largura de conteúdo de 360 e 1440 px nos respectivos viewports, sem excesso horizontal. Após 503 na atualização, o aviso apareceu e a latência antiga saiu da tela. Capturas locais em output/pre2-360.png e output/pre2-1440.png no frontend. O ensaio de navegador não conectou a um backend real.
- Não houve alteração de serviço existente, migração persistente, publicação nem envio externo. O ensaio cobre o recorte de monitoramento e não atesta a suíte completa da plataforma.
