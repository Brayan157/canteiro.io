package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.access.domain.Permission;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class AccessAuthorizationService {

    private final TenantContextHolder tenantContextHolder;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final PermissionRepository permissionRepository;
    private final OwnerCatalogPermissions ownerCatalogPermissions;

    @Transactional(readOnly = true)
    public void requirePermission(AccessModule module, AccessAction action) {
        if (!activeActionsForCurrentTenant(module).contains(action)) {
            throw new AccessDeniedException("Você não tem permissão para esta ação.");
        }
    }

    @Transactional(readOnly = true)
    public ChangeAuthorizationMode requireChangeAuthorization(AccessModule module, ChangeOperation operation) {
        return changeAuthorizationIfAllowed(module, operation)
                .orElseThrow(() -> new AccessDeniedException("Você não tem permissão para esta ação."));
    }

    @Transactional(readOnly = true)
    public java.util.Optional<ChangeAuthorizationMode> changeAuthorizationIfAllowed(AccessModule module, ChangeOperation operation) {
        Set<AccessAction> grantedActions = activeActionsForCurrentTenant(module);
        AccessAction directAction = directActionFor(operation);
        AccessAction requestAction = requestActionFor(operation);
        if (grantedActions.contains(directAction)
                || grantedActions.contains(requestAction) && grantedActions.contains(AccessAction.APPROVE)) {
            return java.util.Optional.of(ChangeAuthorizationMode.DIRECT);
        }
        if (grantedActions.contains(requestAction)) {
            return java.util.Optional.of(ChangeAuthorizationMode.REQUEST_APPROVAL);
        }
        return java.util.Optional.empty();
    }

    @Transactional(readOnly = true)
    public boolean hasPermission(AccessModule module, AccessAction action) {
        return activeActionsForCurrentTenant(module).contains(action);
    }

    /** Mesma regra da sessão, para rotinas sem usuário conectado (ex.: envio de avisos). */
    @Transactional(readOnly = true)
    public boolean userHasPermission(UUID companyId, UUID userId, AccessModule module, AccessAction action) {
        return activeActions(new TenantContext(userId, companyId), module).contains(action);
    }

    private Set<AccessAction> activeActionsForCurrentTenant(AccessModule module) {
        return activeActions(tenantContextHolder.requireCurrentTenant(), module);
    }

    /** Ações que os papéis ativos de outro usuário da mesma empresa concedem no módulo. */
    @Transactional(readOnly = true)
    public Set<AccessAction> actionsForTenantUser(java.util.UUID userId, AccessModule module) {
        TenantContext current = tenantContextHolder.requireCurrentTenant();
        return activeActions(new TenantContext(userId, current.companyId()), module);
    }

    @Transactional(readOnly = true)
    public boolean canRequestForTenantUser(AccessModule module, ChangeOperation operation, java.util.UUID userId) {
        TenantContext current = tenantContextHolder.requireCurrentTenant();
        return activeActions(new TenantContext(userId, current.companyId()), module).contains(requestActionFor(operation));
    }

    /** Permissões que os papéis comuns do usuário atual concedem; o papel de dono fica fora, porque o dono não tem limite. */
    @Transactional(readOnly = true)
    public Set<java.util.UUID> currentPermissionIds() {
        TenantContext tenant = tenantContextHolder.requireCurrentTenant();
        return userRoleRepository.findByUserIdAndCompanyId(tenant.userId(), tenant.companyId()).stream()
                .filter(UserRole::isActive)
                .map(userRole -> roleRepository.findByIdAndCompanyId(userRole.getRoleId(), tenant.companyId()))
                .flatMap(java.util.Optional::stream)
                .filter(role -> role.isActive() && !role.isSystemProtected())
                .flatMap(role -> storedPermissions(role.getId()))
                .map(Permission::getId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private Set<AccessAction> activeActions(TenantContext tenant, AccessModule module) {
        return userRoleRepository.findByUserIdAndCompanyId(tenant.userId(), tenant.companyId()).stream()
                .filter(UserRole::isActive)
                .map(UserRole::getRoleId)
                .map(roleId -> roleRepository.findByIdAndCompanyId(roleId, tenant.companyId()))
                .flatMap(java.util.Optional::stream)
                .filter(role -> role.isActive())
                .flatMap(role -> role.isSystemProtected()
                        ? ownerCatalogPermissions.forUser(role, tenant.userId(), module)
                        : storedPermissions(role.getId()))
                .filter(permission -> permission.getModule() == module)
                .map(Permission::getAction)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private Stream<Permission> storedPermissions(java.util.UUID roleId) {
        return rolePermissionRepository.findByRoleId(roleId).stream()
                .filter(RolePermission::isActive)
                .map(RolePermission::getPermissionId)
                .map(permissionRepository::findById)
                .flatMap(java.util.Optional::stream)
                .filter(Permission::isActive);
    }

    private AccessAction directActionFor(ChangeOperation operation) {
        return switch (operation) {
            case CREATE -> AccessAction.CREATE_DIRECT;
            case UPDATE -> AccessAction.UPDATE_DIRECT;
            case CANCEL -> AccessAction.CANCEL_DIRECT;
        };
    }

    private AccessAction requestActionFor(ChangeOperation operation) {
        return switch (operation) {
            case CREATE -> AccessAction.REQUEST_CREATE;
            case UPDATE -> AccessAction.REQUEST_UPDATE;
            case CANCEL -> AccessAction.REQUEST_CANCEL;
        };
    }
}
