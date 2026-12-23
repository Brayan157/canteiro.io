package com.renovar.canteiro.io.governance.application;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Traduz o pedido recusado por permissão (método e endereço) para uma frase que qualquer pessoa entende.
 * O que não for reconhecido vira um texto geral: o endereço técnico nunca aparece na auditoria.
 */
record DeniedActionDescription(String action, String area) {

    private static final DeniedActionDescription UNKNOWN = new DeniedActionDescription("fazer uma ação", "Acesso ao sistema");
    private static final Pattern IDENTIFIER = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9][0-9-]*");

    private record Subject(String one, String many) { }

    /** A chave "pai/filho" vale antes da chave simples. */
    private static final Map<String, Subject> SUBJECTS = new HashMap<>();
    private static final Map<String, String> VERBS = new HashMap<>();

    static {
        subject("um cliente", "clientes", "customers");
        subject("um contato de cliente", "contatos de clientes", "contacts");
        subject("um endereço de cliente", "endereços de clientes", "customers/addresses");
        subject("uma obra", "obras", "works");
        subject("um diário de obra", "diários de obra", "diary", "diary/services", "diary/employees", "diary/plan",
                "diary/revisions");
        subject("uma foto do diário de obra", "fotos do diário de obra", "diary/photos");
        subject("o resultado da obra", "resultados das obras", "managerial-result");
        subject("um contrato", "contratos", "contracts");
        subject("um serviço de contrato", "serviços de contratos", "contracts/services", "contract-service", "service-templates");
        subject("um desconto", "descontos", "discount");
        subject("uma empresa autorizada a receber NF", "empresas autorizadas a receber NF", "authorized-tomadores");
        subject("uma medição", "medições", "measurements", "revisions");
        subject("um item de medição", "itens de medições", "items");
        subject("um serviço de medição", "serviços de medições", "measurements/services", "items/service", "contract-compositions");
        subject("um faturamento", "faturamentos", "billing-control", "billing-control/contracts", "billing-control/works",
                "net-capacity", "net-capacity/services");
        subject("uma cobrança", "cobranças", "billing-installments");
        subject("uma nota fiscal", "notas fiscais", "invoices", "invoices/contracts", "invoice-coverage");
        subject("um XML de nota fiscal", "XMLs de notas fiscais", "xml");
        subject("um imposto de nota fiscal", "impostos de notas fiscais", "tax-obligations");
        subject("um anexo", "anexos", "attachments", "attachment", "document", "documents");
        subject("uma conta a receber", "contas a receber", "receivables");
        subject("um recebimento", "recebimentos", "receivables/settlements", "invoice-settlements",
                "invoice-settlement-options", "settlement-documents");
        subject("uma renegociação", "renegociações", "renegotiations");
        subject("um crédito", "créditos", "credits");
        subject("uma cobrança por e-mail", "cobranças por e-mail", "receivables/notices");
        subject("a inadimplência", "contas em atraso", "delinquency");
        subject("uma conta bancária", "contas bancárias", "bank-accounts");
        subject("uma conta a pagar", "contas a pagar", "payables", "groups");
        subject("um pagamento", "pagamentos", "payables/settlements");
        subject("uma nota de fornecedor", "notas de fornecedores", "supplier-invoice");
        subject("dados para pagamento", "dados para pagamento", "payment-instructions");
        subject("um boleto", "boletos", "boleto");
        subject("um fornecedor", "fornecedores", "suppliers");
        subject("uma categoria financeira", "categorias financeiras", "financial-categories");
        subject("um relatório de caixa", "relatórios de caixa", "cash-flow", "cash-flow/works");
        subject("um funcionário", "funcionários", "employees");
        subject("um endereço de funcionário", "endereços de funcionários", "employees/addresses");
        subject("dados de pagamento de funcionário", "dados de pagamento de funcionários", "payment-accounts");
        subject("uma foto de funcionário", "fotos de funcionários", "photo");
        subject("um convite de acesso", "convites de acesso", "access-invitations");
        subject("um curso de funcionário", "cursos de funcionários", "training-records", "certificate");
        subject("um exame de funcionário", "exames de funcionários", "aso-records", "occupational-exams");
        subject("um vínculo de trabalho", "vínculos de trabalho", "employments", "contract-terms");
        subject("férias ou aviso prévio", "férias e avisos prévios", "periods", "employment-dates", "periods/revisions");
        subject("uma lotação em obra", "lotações em obras", "assignments");
        subject("um acesso ao diário", "acessos ao diário", "grants");
        subject("um usuário", "usuários", "users", "access/employees");
        subject("um papel", "papéis", "roles");
        subject("os papéis de um usuário", "papéis de usuários", "users/roles", "employees/roles");
        subject("permissões", "permissões", "permissions", "change-authorizations");
        subject("uma solicitação", "solicitações", "change-requests");
        subject("a auditoria", "a auditoria", "audit-events");
        subject("um aviso", "avisos", "notices");
        subject("a escolha de avisos", "a escolha de avisos", "preferences");
        subject("a assinatura", "a assinatura", "subscription", "licenses");
        subject("um pedido de mudança da assinatura", "pedidos de mudança da assinatura", "subscription/requests");
        subject("uma cobrança da assinatura", "cobranças da assinatura", "subscription/charges");
        subject("uma moeda", "moedas", "currencies");
        subject("a logo da empresa", "a logo da empresa", "logo");
        subject("o fuso horário", "o fuso horário", "time-zone");
        subject("o estoque de EPI", "estoque de EPI", "ppe", "ppe/stock", "ppe/works", "ppe/suppliers", "stock/movements", "stock/below-minimum");
        subject("um almoxarifado", "almoxarifados", "warehouses");
        subject("uma contagem de estoque", "contagens de estoque", "warehouses/initial-counts", "warehouses/counts");
        subject("um EPI", "EPIs", "ppe/items");
        subject("o estoque mínimo de um EPI", "estoque mínimo de EPI", "items/minimum-stock");
        subject("uma compra de EPI", "compras de EPI", "ppe/purchases");
        subject("o pagamento de uma compra de EPI", "pagamentos de compras de EPI", "purchases/payment");
        subject("uma entrega de EPI", "entregas de EPI", "ppe/handovers", "people/handovers");
        subject("a assinatura de uma entrega de EPI", "assinaturas de entregas de EPI", "handovers/signature");
        subject("quem recebe EPI", "quem recebe EPI", "ppe/people", "ppe/external-people");
        subject("uma devolução de EPI", "devoluções de EPI", "ppe/returns");
        subject("uma ficha de EPI", "fichas de EPI", "people/sheet", "works/sheets");
        subject("uma foto de EPI", "fotos de EPI", "items/photo");
        SUBJECTS.put("access", new Subject("um acesso", "acessos"));
        SUBJECTS.put("workforce", new Subject("dados da equipe", "dados da equipe"));

        verb("aprovar", "approve");
        verb("recusar", "reject");
        verb("cancelar", "cancel", "cancellation");
        verb("reverter", "reversal", "reversals");
        verb("desativar", "deactivate", "deactivation", "inactivate");
        verb("reativar", "reactivate");
        verb("encerrar", "end");
        verb("retirar", "revoke", "withdraw");
        verb("fechar", "close");
        verb("reabrir", "reopen");
        verb("renovar", "renew");
        verb("importar", "import");
        verb("conferir", "preview", "verification", "resolve");
        verb("mudar a situação de", "status", "workflow");
        verb("ler", "read");
        verb("corrigir", "corrective-revision");
        verb("incluir", "insert", "batch", "net", "calculated");
        verb("ver", "reveal");
        verb("baixar", "pdf", "spreadsheet", "report", "download", "receipt");
    }

    static DeniedActionDescription of(String method, String path) {
        String parent = null;
        Subject subject = null;
        String verb = null;
        boolean single = false;
        boolean unknownStep = false;
        for (String step : path.replaceFirst("^/api/v1/(company/)?", "").split("[/?]")) {
            Subject found = SUBJECTS.getOrDefault(parent + "/" + step, SUBJECTS.get(step));
            if ("undo".equals(step)) {
                return new DeniedActionDescription("desfazer uma alteração", "Auditoria");
            }
            if (IDENTIFIER.matcher(step).matches()) {
                single = true;
            } else if (found != null) {
                subject = found;
                parent = step;
                verb = null;
                single = false;
                unknownStep = false;
            } else if (VERBS.containsKey(step)) {
                verb = verb == null ? VERBS.get(step) : verb;
            } else {
                unknownStep = true;
            }
        }
        if (subject == null) return UNKNOWN;
        String area = subject.many().replaceFirst("^(a|o) ", "");
        area = Character.toUpperCase(area.charAt(0)) + area.substring(1);
        if (verb != null) {
            if ("reverter".equals(verb) && parent.endsWith("settlements")) verb = "estornar";
            return new DeniedActionDescription(verb + " " + ("importar".equals(verb) ? subject.many() : subject.one()), area);
        }
        return new DeniedActionDescription(switch (method) {
            case "GET", "HEAD" -> "ver " + (single ? subject.one() : subject.many());
            case "POST" -> unknownStep ? ("fazer uma ação em " + subject.many()).replace(" em a ", " na ").replace(" em o ", " no ") : "incluir " + subject.one();
            case "DELETE" -> "remover " + subject.one();
            default -> "alterar " + subject.one();
        }, area);
    }

    private static void subject(String one, String many, String... steps) {
        for (String step : steps) SUBJECTS.put(step, new Subject(one, many));
    }

    private static void verb(String verb, String... steps) {
        for (String step : steps) VERBS.put(step, verb);
    }
}
