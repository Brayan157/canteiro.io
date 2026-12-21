package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Limites de quem administra acessos sem ser o dono: ninguém muda o próprio acesso, e ninguém dá nem tira de um colega
 * uma permissão que não tem. O dono da empresa não passa por esses limites.
 */
@Component
@RequiredArgsConstructor
public class AccessDelegationGuard {

    private final TenantContextHolder tenantContextHolder;
    private final CompanyUserRepository companyUsers;
    private final UserRoleRepository userRoles;
    private final RolePermissionRepository rolePermissions;
    private final AccessAuthorizationService authorization;

    public void requireNotOwnAccess(UUID targetUserId) {
        if (current().userId().equals(targetUserId) && !isOwner()) {
            throw denied("Você não pode mudar o próprio acesso. Peça ao dono da empresa.", "OWN_ACCESS_CHANGE");
        }
    }

    public void requireRoleNotHeld(Role role) {
        if (!isOwner() && activeRoleIds(current().userId()).contains(role.getId())) {
            throw denied("Você não pode mudar um papel que você mesmo usa. Peça ao dono da empresa.", "OWN_ACCESS_CHANGE");
        }
    }

    public void requireCanDelegate(Collection<UUID> permissionIds) {
        if (permissionIds.isEmpty() || isOwner()) {
            return;
        }
        if (!authorization.currentPermissionIds().containsAll(permissionIds)) {
            throw denied("Você só pode dar ou tirar permissões que você também tem. Peça ao dono da empresa.",
                    "ACCESS_ABOVE_OWN");
        }
    }

    public void requireCanDelegateRoles(Collection<UUID> roleIds) {
        Set<UUID> permissions = new HashSet<>();
        for (UUID roleId : roleIds) {
            rolePermissions.findByRoleId(roleId).stream().filter(RolePermission::isActive)
                    .map(RolePermission::getPermissionId).forEach(permissions::add);
        }
        requireCanDelegate(permissions);
    }

    /** Desativar ou reativar alguém também tira ou devolve todo o acesso dessa pessoa. */
    public void requireCanManageUser(UUID userId) {
        requireNotOwnAccess(userId);
        requireCanDelegateRoles(activeRoleIds(userId));
    }

    private Set<UUID> activeRoleIds(UUID userId) {
        return userRoles.findByUserIdAndCompanyId(userId, current().companyId()).stream()
                .filter(UserRole::isActive).map(UserRole::getRoleId).collect(java.util.stream.Collectors.toSet());
    }

    private boolean isOwner() {
        TenantContext tenant = current();
        return companyUsers.findByUserIdAndCompanyId(tenant.userId(), tenant.companyId())
                .map(CompanyUser::isCompanyOwner).orElse(false);
    }

    private TenantContext current() {
        return tenantContextHolder.requireCurrentTenant();
    }

    private static ApiException denied(String detail, String reason) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, detail, List.of(), reason);
    }
}
