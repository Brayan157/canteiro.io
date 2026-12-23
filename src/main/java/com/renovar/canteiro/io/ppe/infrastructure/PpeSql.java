package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpeScope;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.ZoneOffset;

final class PpeSql {
    private PpeSql() { }

    /** Obras liberadas para a pessoa, pela mesma liberação de consulta usada no Diário. */
    static final String GRANTED_WORKS = """
            (SELECT g.work_id FROM work_access_grant g JOIN app_user u ON u.id = g.user_id AND u.status = 'ACTIVE'
             WHERE g.company_id = :company AND g.user_id = :user AND g.operation = 'READ' AND g.revoked_at IS NULL
               AND g.starts_at <= :at AND (g.ends_at IS NULL OR g.ends_at > :at))
            """;
    static final String WAREHOUSE_IN_SCOPE = "(:all OR w.work_id IN " + GRANTED_WORKS + ")";

    static JdbcClient.StatementSpec scoped(JdbcClient jdbc, String sql, PpeScope scope) {
        return jdbc.sql(sql).param("company", scope.companyId()).param("user", scope.userId())
                .param("all", scope.allWarehouses()).param("at", scope.at().atOffset(ZoneOffset.UTC));
    }

    static String like(String search) {
        return search == null || search.isBlank() ? null
                : "%" + search.strip().toLowerCase(java.util.Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
