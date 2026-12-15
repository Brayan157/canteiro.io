package com.renovar.canteiro.io.platform.monitoring.application;

import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.Alert;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.BusinessResponse;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.State;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MonitoringService {
    private static final Logger LOG = LoggerFactory.getLogger(MonitoringService.class);
    private final PlatformOperatorContextHolder operators;
    private final ApiTraffic traffic;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public MonitoringResponse read() {
        operators.currentOperator().filter(operator -> operator.globalRole() == PlatformUserRole.PLATFORM_OWNER)
                .orElseThrow(() -> new AccessDeniedException("Acesso restrito ao dono da plataforma."));
        var alerts = new ArrayList<Alert>();
        State database = State.DOWN;
        BusinessResponse business = null;
        Long bytes = null;
        try {
            jdbc.queryForObject("select 1", Integer.class);
            database = State.UP;
            business = jdbc.queryForObject("""
                    select (select count(*) from company),
                           (select count(*) from company where active),
                           (select count(*) from platform_charge where status = 'PENDING'),
                           (select count(*) from platform_charge where status = 'OVERDUE'),
                           (select count(*) from platform_charge_notice where status = 'PENDING_DELIVERY'),
                           (select count(*) from platform_charge_notice where status = 'DELIVERY_FAILED'),
                           (select count(distinct session_id) from refresh_token
                             where revoked_at is null and expires_at > current_timestamp),
                           (select count(*) from employee_aso_attachment where status = 'QUARANTINED')
                    """, (row, index) -> new BusinessResponse(row.getLong(1), row.getLong(2),
                    row.getLong(3), row.getLong(4), row.getLong(5), row.getLong(6), row.getLong(7), row.getLong(8)));
            bytes = jdbc.queryForObject("select pg_database_size(current_database())", Long.class);
        } catch (DataAccessException unavailable) {
            alerts.add(database == State.DOWN ? Alert.DATABASE_DOWN : Alert.METRICS_UNAVAILABLE);
        }
        if (business != null && business.failedEmails() > 0) {
            alerts.add(Alert.EMAIL_FAILURE);
        }
        alerts.forEach(alert -> LOG.warn("event=platform_alert code={}", alert));
        var snapshot = traffic.snapshot();
        var now = clock.instant();
        if (snapshot.lastServerErrorAt() != null && snapshot.lastServerErrorAt().isAfter(now.minusSeconds(300))) {
            alerts.add(Alert.RECENT_SERVER_ERROR);
        }
        return new MonitoringResponse(now, State.UP, database, snapshot, business, bytes,
                State.UNAVAILABLE, State.UNAVAILABLE, State.UNAVAILABLE, List.copyOf(alerts));
    }
}
