# Avisos da assinatura

A régua de assinatura considera uma única etapa por cobrança e data de avaliação. A geração do ciclo pode começar dez dias antes do vencimento. O relógio da plataforma seleciona D-5, D-1, D0, D+1 a D+4, D+5 a D+8, D+9 e D+10 em diante. As duas primeiras datas geram lembretes. D+9 avisa sobre o bloqueio previsto para o dia seguinte. Uma execução tardia não envia retrospectivamente os passos perdidos.

Pagamento confirmado de uma cobrança existente gera PAYMENT_CONFIRMED na mesma transação da mudança, inclusive quando a confirmação vem da conciliação. A restrição única de cobrança e tipo evita enfileiramento duplicado. Não há reenvio do histórico anterior à implantação. A entrega por SMTP permanece assíncrona e revalida empresa, estado da cobrança e etapa antes do envio. Se um aviso ficou obsoleto, passa para CANCELLED. Falhas válidas continuam seguindo a política de novas tentativas. O SMTP não oferece atomicidade entre envio e persistência.

A migração V137 amplia os valores de notice_type. A consulta de avisos expõe os novos tipos FIVE_DAYS_BEFORE, TOMORROW, BLOCK_TOMORROW e PAYMENT_CONFIRMED. Usar um cliente que reconheça esses códigos antes de ativar a entrega. Conservar as permissões e os horários de restrição do SDD 5.6.

Para regressão, executar no Gradle os filtros *Dunning*, *Notice* e *PaymentReconciliationIntegrationTest*. Verificar em SMTP de testes uma entrada tardia de 13 dias, uma cobrança já quitada com lembrete pendente e uma confirmação repetida.
