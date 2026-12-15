# Confirmação do preço na contratação

O site envia o total revisado no campo numérico opcional `expectedAmount` de POST /api/v1/onboarding/companies. O servidor usa a cotação vigente para os planos selecionados. Compara os valores decimais antes de persistir a empresa, a assinatura e o convite. Diferenças de escala como 149.9 e 149.90 são equivalentes.

Em caso de divergência, a API devolve HTTP 409 com `code` igual a `ONBOARDING_PRICE_CHANGED`. Consulte o catálogo de novo e permita nova confirmação explícita. Um conflito por documento ou e-mail usa outro código. A omissão do campo mantém o comportamento de clientes anteriores. A confirmação de preço não prova aceite de termos nem quitação.

O teste CompanyOnboardingApiIntegrationTest confere a recusa do preço anterior, ausência do proprietário e nova tentativa com os mesmos dados e o preço correto. CompanyOnboardingServiceTest mantém a cobertura do fluxo sem o campo.
