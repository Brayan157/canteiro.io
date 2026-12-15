package com.renovar.canteiro.io.platform.monitoring;

import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.Alert;
import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.State;
import com.renovar.canteiro.io.platform.monitoring.application.ApiTraffic;
import com.renovar.canteiro.io.platform.monitoring.application.MonitoringService;
import com.renovar.canteiro.io.platform.monitoring.infrastructure.ApiTrafficFilter;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.platform.support.domain.PlatformOperatorContext;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MonitoringFailureTest {
    @Test
    void reportsOutageAndExpiresServerAlertWithoutExposingDiagnostics() throws Exception {
        var clock = Clock.systemUTC();
        var traffic = new ApiTraffic(clock);
        var response = new MockHttpServletResponse();
        new ApiTrafficFilter(traffic).doFilter(new MockHttpServletRequest("GET", "/api/v1/example"),
                response, (request, result) -> response.setStatus(503));
        var operators = mock(PlatformOperatorContextHolder.class);
        when(operators.currentOperator()).thenReturn(Optional.of(new PlatformOperatorContext(
                UUID.randomUUID(), UUID.randomUUID(), PlatformUserRole.PLATFORM_OWNER)));
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("select 1", Integer.class))
                .thenThrow(new CannotGetJdbcConnectionException("synthetic-internal-diagnostic"));
        var snapshot = new MonitoringService(operators, traffic, jdbc, clock).read();
        assertThat(snapshot.database()).isEqualTo(State.DOWN);
        assertThat(snapshot.business()).isNull();
        assertThat(snapshot.traffic().serverErrors()).isOne();
        assertThat(snapshot.alerts()).containsExactly(Alert.DATABASE_DOWN, Alert.RECENT_SERVER_ERROR);
        assertThat(snapshot.toString()).doesNotContain("synthetic-internal-diagnostic");
        var later = Clock.offset(clock, Duration.ofMinutes(6));
        assertThat(new MonitoringService(operators, traffic, jdbc, later).read().alerts())
                .containsExactly(Alert.DATABASE_DOWN);
    }
}
