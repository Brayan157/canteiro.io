package com.renovar.canteiro.io.governance.application;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class DeniedActionDescriptionTest {

    private static final String ID = "2d4dc685-c93e-4a7f-b50e-94b00139ac2c";

    @ParameterizedTest
    @CsvSource({
            "POST, change-requests/ID/approve, aprovar uma solicitação, Solicitações",
            "POST, audit-events/ID/undo, desfazer uma alteração, Auditoria",
            "GET, audit-events, ver a auditoria, Auditoria",
            "GET, employees, ver funcionários, Funcionários",
            "GET, employees/ID, ver um funcionário, Funcionários",
            "GET, access/employees, ver usuários, Usuários",
            "POST, customers, incluir um cliente, Clientes",
            "DELETE, customers/ID/contacts/ID, remover um contato de cliente, Contatos de clientes",
            "PUT, employees/ID/addresses/ID/primary, alterar um endereço de funcionário, Endereços de funcionários",
            "POST, payables/ID/settlements, incluir um pagamento, Pagamentos",
            "POST, receivables/ID/settlements/ID/reversal, estornar um recebimento, Recebimentos",
            "POST, contracts/ID/discount/reversal, reverter um desconto, Descontos",
            "PUT, contracts/ID/services/ID/status, mudar a situação de um serviço de contrato, Serviços de contratos",
            "GET, billing-control/contracts/ID/report/pdf, baixar um faturamento, Faturamentos",
            "POST, works/ID/diary/2026-12-22/close, fechar um diário de obra, Diários de obra",
            "PUT, access/roles/ID/permissions, alterar permissões, Permissões",
            "PUT, notices/preferences/HEALTH, alterar a escolha de avisos, Escolha de avisos",
            "PUT, access/users/ID/roles, alterar os papéis de um usuário, Papéis de usuários",
            "GET, works/ID/diary/2026-12-22/revisions, ver diários de obra, Diários de obra",
            "POST, employees/import/confirm, importar funcionários, Funcionários",
            "POST, notices/ID/read, ler um aviso, Avisos",
            "POST, subscription/price-adjustments/ID/acknowledgement, fazer uma ação na assinatura, Assinatura",
            "POST, payables/ID/novidade, fazer uma ação em contas a pagar, Contas a pagar",
            "POST, ppe/warehouses, incluir um almoxarifado, Almoxarifados",
            "POST, ppe/warehouses/ID/counts, incluir uma contagem de estoque, Contagens de estoque",
            "PUT, ppe/items/ID, alterar um EPI, EPIs",
            "PUT, ppe/items/ID/minimum-stock, alterar o estoque mínimo de um EPI, Estoque mínimo de EPI",
            "GET, ppe/stock, ver estoque de EPI, Estoque de EPI",
            "GET, ppe/works, ver estoque de EPI, Estoque de EPI",
            "POST, ppe/purchases/ID/payment, incluir o pagamento de uma compra de EPI, Pagamentos de compras de EPI",
            "POST, ppe/purchases/ID/cancel, cancelar uma compra de EPI, Compras de EPI",
            "POST, ppe/handovers, incluir uma entrega de EPI, Entregas de EPI",
            "POST, ppe/handovers/ID/cancel, cancelar uma entrega de EPI, Entregas de EPI",
            "POST, ppe/handovers/ID/signature, incluir a assinatura de uma entrega de EPI, Assinaturas de entregas de EPI",
            "POST, ppe/returns/ID/resolve, conferir uma devolução de EPI, Devoluções de EPI",
            "GET, ppe/people/EMPLOYEE/ID/sheet/pdf, baixar uma ficha de EPI, Fichas de EPI",
            "GET, ppe/works/ID/sheets/pdf, baixar uma ficha de EPI, Fichas de EPI",
            "PUT, ppe/items/ID/photo, alterar uma foto de EPI, Fotos de EPI",
            "PUT, measurements/ID/items/ID, alterar um item de medição, Itens de medições",
            "POST, novidade/ID, fazer uma ação, Acesso ao sistema"
    })
    void describesTheDeniedRequestInPlainWords(String method, String path, String action, String area) {
        DeniedActionDescription description = DeniedActionDescription.of(method, "/api/v1/company/" + path.replace("ID", ID));

        assertThat(description).isEqualTo(new DeniedActionDescription(action, area));
    }
}
