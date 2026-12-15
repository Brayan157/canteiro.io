package com.renovar.canteiro.io.identity.api.response;

import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.identity.domain.UserStatus;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record AuthenticatedUserResponse(
        UUID id,
        String email,
        UserType userType,
        UserStatus status,
        AuthenticationContextType contextType,
        CompanySummary company,
        PlatformUserRole platformRole,
        List<RoleSummary> roles,
        List<String> permissions,
        AccessStatus access
) {

    public record CompanySummary(UUID id, String corporateName, String tradeName, String logoUrl, boolean active,
                                 String timeZone, String today) {
    }

    public record RoleSummary(UUID id, String name) {
    }

    /** {@code dataDeletionOn}: só para assinatura encerrada, o primeiro dia sem acesso e com os dados aptos à exclusão. */
    public record AccessStatus(SubscriptionAccessLevel level, LocalDate dataDeletionOn) {
    }
}
