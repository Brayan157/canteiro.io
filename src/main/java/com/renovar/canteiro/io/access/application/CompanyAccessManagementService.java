package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.Permission;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender;
import com.renovar.canteiro.io.identity.application.AccountActivationProperties;
import com.renovar.canteiro.io.identity.application.ActivationTokenGenerator;
import com.renovar.canteiro.io.identity.application.ActivationTokenHasher;
import com.renovar.canteiro.io.identity.domain.AccountActivationToken;
import com.renovar.canteiro.io.identity.domain.AccountActivationTokenRepository;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CompanyAccessManagementService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final AuditEventRecorder auditEventRecorder;
    private final UserRepository userRepository;
    private final CompanyUserRepository companyUserRepository;
    private final AccountActivationTokenRepository accountActivationTokenRepository;
    private final ActivationTokenGenerator activationTokenGenerator;
    private final ActivationTokenHasher activationTokenHasher;
    private final AccountActivationEmailSender accountActivationEmailSender;
    private final AccountActivationProperties accountActivationProperties;
    private final RoleRepository roleRepository;
    private final PermissionRepository permissionRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserRoleRepository userRoleRepository;
    private final Clock clock;
    private final OwnerCatalogPermissions ownerCatalogPermissions;
    private final CompanyInvitationContext invitationContext;
    private final EmployeeRepository employeeRepository;
    private final com.renovar.canteiro.io.identity.domain.RefreshTokenRepository refreshTokenRepository;
    private final AccessDelegationGuard delegation;

    @Transactional
    public CompanyEmployee createEmployee(CreateCompanyEmployeeCommand command) {
        requireUsersManagement();
        UUID companyId = currentCompanyId();
        String email = command.email().trim();
        if (userRepository.findByEmail(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, "Este e-mail já está em uso");
        }

        User created = User.create(email, UserType.COMPANY);
        created.rename(command.name());
        User employee = userRepository.save(created);
        companyUserRepository.save(CompanyUser.create(employee.getId(), companyId));
        createActivationAndSendEmail(employee);
        auditEventRecorder.recordDirectAction(
                AuditModule.USERS,
                AuditAction.CREATE,
                "User",
                employee.getId(),
                null,
                employeeAuditData(employee),
                Map.of()
        );
        return new CompanyEmployee(employee, Set.of(), false, null);
    }

    @Transactional(readOnly = true)
    public Page<CompanyEmployee> findEmployees(Pageable pageable) {
        requireUsersRead();
        UUID companyId = currentCompanyId();
        return companyUserRepository.findByCompanyId(companyId, pageable).map(companyUser -> {
            User user = userRepository.findById(companyUser.getUserId())
                    .orElseThrow(() -> new IllegalStateException("O usuário da empresa não existe."));
            return toCompanyEmployee(companyUser, user);
        });
    }

    @Transactional(readOnly = true)
    public CompanyEmployee findEmployee(UUID userId) {
        requireUsersRead();
        CompanyUser companyUser = findCompanyUserMembership(userId);
        return toCompanyEmployee(companyUser, findUser(companyUser));
    }

    private CompanyEmployee toCompanyEmployee(CompanyUser membership, User user) {
        UUID companyId = membership.getCompanyId();
        String displayName = employeeRepository.findFullNameByUserIdAndCompanyId(user.getId(), companyId).orElse(user.getDisplayName());
        return new CompanyEmployee(user, activeRoleIds(user.getId(), companyId), membership.isCompanyOwner(), displayName);
    }

    /** Muda o nome de exibição: quem administra usuários pode mudar qualquer um; cada pessoa pode mudar o próprio. */
    @Transactional
    public CompanyEmployee renameUser(UUID userId, String name) {
        if (!userId.equals(tenantContextHolder.requireCurrentTenant().userId())) {
            requireUsersManagement();
        }
        CompanyUser membership = findCompanyUserMembership(userId);
        User user = findUser(membership);
        String before = user.getDisplayName();
        user.rename(name);
        User saved = userRepository.save(user);
        if (!java.util.Objects.equals(before, saved.getDisplayName())) {
            Map<String, Object> beforeData = new java.util.HashMap<>();
            beforeData.put("displayName", before);
            Map<String, Object> afterData = new java.util.HashMap<>();
            afterData.put("displayName", saved.getDisplayName());
            auditEventRecorder.recordDirectAction(AuditModule.USERS, AuditAction.UPDATE, "User", saved.getId(), beforeData, afterData,
                    Map.of("operation", "RENAME"));
        }
        return toCompanyEmployee(membership, saved);
    }

    @Transactional
    public void deactivateEmployee(UUID userId) {
        requireUsersManagement();
        CompanyUser companyUser = findCompanyUserMembership(userId);
        requireMutableCompanyOwner(companyUser);
        delegation.requireCanManageUser(userId);
        User employee = findUser(companyUser);
        Map<String, Object> beforeData = employeeAuditData(employee);
        employee.deactivate();
        userRepository.save(employee);
        auditEventRecorder.recordDirectAction(
                AuditModule.USERS,
                AuditAction.DEACTIVATE,
                "User",
                employee.getId(),
                beforeData,
                employeeAuditData(employee),
                Map.of()
        );
    }

    @Transactional
    public void reactivateEmployee(UUID userId) {
        requireUsersManagement();
        CompanyUser companyUser = findCompanyUserMembership(userId);
        delegation.requireCanManageUser(userId);
        User employee = findUser(companyUser);
        if (employee.getStatus() != com.renovar.canteiro.io.identity.domain.UserStatus.INACTIVE) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Somente usuários desativados podem ser reativados.", java.util.List.of(), "USER_NOT_INACTIVE");
        }
        Map<String, Object> beforeData = employeeAuditData(employee);
        employee.reactivate();
        // Sessões anteriores à desativação não voltam a valer: o usuário entra de novo com a senha.
        refreshTokenRepository.findByUserId(employee.getId()).forEach(token -> {
            token.revoke(clock.instant());
            refreshTokenRepository.save(token);
        });
        userRepository.save(employee);
        auditEventRecorder.recordDirectAction(AuditModule.USERS, AuditAction.REACTIVATE, "User", employee.getId(),
                beforeData, employeeAuditData(employee), Map.of("operation", "REACTIVATE"));
    }

    @Transactional
    public Role createRole(CreateRoleCommand command) {
        requireRolesManagement();
        Role candidate = Role.create(currentCompanyId(), command.name(), command.description());
        requireAvailableRoleName(candidate.getCompanyId(), candidate.getName(), null);
        Role role = roleRepository.save(candidate);
        auditEventRecorder.recordDirectAction(
                AuditModule.ROLES,
                AuditAction.CREATE,
                "Role",
                role.getId(),
                null,
                roleAuditData(role),
                Map.of()
        );
        return role;
    }

    @Transactional(readOnly = true)
    public Page<Role> findRoles(Pageable pageable) {
        requireRolesRead();
        return roleRepository.findByCompanyId(currentCompanyId(), pageable);
    }

    @Transactional(readOnly = true)
    public Role findRole(UUID roleId) {
        requireRolesRead();
        return findCurrentCompanyRole(roleId);
    }

    @Transactional
    public Role updateRole(UUID roleId, UpdateRoleCommand command) {
        requireRolesManagement();
        Role role = findCurrentCompanyRole(roleId);
        requireMutableSystemRole(role);
        Map<String, Object> beforeData = roleAuditData(role);
        Map<String, Object> undoBefore = AccessUndoHandlers.state(role);
        role.update(command.name(), command.description());
        requireAvailableRoleName(role.getCompanyId(), role.getName(), role.getId());
        Role updatedRole = roleRepository.save(role);
        auditEventRecorder.recordUndoableAction(
                AuditModule.ROLES,
                AuditAction.UPDATE,
                "Role",
                updatedRole.getId(),
                beforeData,
                roleAuditData(updatedRole),
                Map.of(),
                undoBefore,
                AccessUndoHandlers.state(updatedRole)
        );
        return updatedRole;
    }

    @Transactional
    public void deactivateRole(UUID roleId) {
        requireRolesManagement();
        Role role = findCurrentCompanyRole(roleId);
        requireMutableSystemRole(role);
        delegation.requireRoleNotHeld(role);
        delegation.requireCanDelegateRoles(Set.of(role.getId()));
        Map<String, Object> beforeData = roleAuditData(role);
        Map<String, Object> undoBefore = AccessUndoHandlers.state(role);
        role.deactivate();
        Role deactivatedRole = roleRepository.save(role);
        auditEventRecorder.recordUndoableAction(
                AuditModule.ROLES,
                AuditAction.DEACTIVATE,
                "Role",
                deactivatedRole.getId(),
                beforeData,
                roleAuditData(deactivatedRole),
                Map.of(),
                undoBefore,
                AccessUndoHandlers.state(deactivatedRole)
        );
    }

    /** Devolve o papel a quem o tinha; por isso valem os mesmos limites de quem o desativa. */
    @Transactional
    public void reactivateRole(UUID roleId) {
        requireRolesManagement();
        Role role = findCurrentCompanyRole(roleId);
        requireMutableSystemRole(role);
        delegation.requireRoleNotHeld(role);
        delegation.requireCanDelegateRoles(Set.of(role.getId()));
        Map<String, Object> beforeData = roleAuditData(role);
        Map<String, Object> undoBefore = AccessUndoHandlers.state(role);
        role.reactivate();
        Role saved = roleRepository.save(role);
        auditEventRecorder.recordUndoableAction(AuditModule.ROLES, AuditAction.REACTIVATE, "Role", saved.getId(),
                beforeData, roleAuditData(saved), Map.of(), undoBefore, AccessUndoHandlers.state(saved));
    }

    @Transactional
    public Set<UUID> replaceRolePermissions(UUID roleId, ReplaceRolePermissionsCommand command) {
        requireRolesManagement();
        Role role = findCurrentCompanyRole(roleId);
        requireMutableSystemRole(role);
        Set<UUID> permissionIds = new HashSet<>(command.permissionIds());
        Set<UUID> previousPermissionIds = activePermissionIds(role.getId());
        permissionIds.forEach(this::requireActivePermission);
        delegation.requireRoleNotHeld(role);
        delegation.requireCanDelegate(changed(previousPermissionIds, permissionIds));
        Map<UUID, RolePermission> existingByPermissionId = new HashMap<>();
        rolePermissionRepository.findByRoleId(role.getId())
                .forEach(rolePermission -> existingByPermissionId.put(rolePermission.getPermissionId(), rolePermission));

        existingByPermissionId.values().stream()
                .filter(rolePermission -> !permissionIds.contains(rolePermission.getPermissionId()))
                .filter(RolePermission::isActive)
                .forEach(rolePermission -> {
                    rolePermission.deactivate();
                    rolePermissionRepository.save(rolePermission);
                });
        permissionIds.forEach(permissionId -> activateRolePermission(role.getId(), permissionId, existingByPermissionId));
        Set<UUID> currentPermissionIds = activePermissionIds(role.getId());
        auditEventRecorder.recordUndoableAction(
                AuditModule.ROLES,
                AuditAction.UPDATE,
                "RolePermissions",
                role.getId(),
                relationshipAuditData("permissionIds", previousPermissionIds),
                relationshipAuditData("permissionIds", currentPermissionIds),
                Map.of(),
                relationshipAuditData("permissionIds", previousPermissionIds),
                relationshipAuditData("permissionIds", currentPermissionIds)
        );
        return currentPermissionIds;
    }

    @Transactional(readOnly = true)
    public Page<Permission> findPermissions(Pageable pageable) {
        requireRolesRead();
        return permissionRepository.findAll(pageable);
    }

    @Transactional
    public Set<UUID> replaceEmployeeRoles(UUID userId, ReplaceUserRolesCommand command) {
        requireUsersManagement();
        UUID companyId = currentCompanyId();
        CompanyUser companyUser = findCompanyUserMembership(userId);
        requireMutableCompanyOwner(companyUser);
        User employee = findUser(companyUser);
        Set<UUID> roleIds = new HashSet<>(command.roleIds());
        Set<UUID> previousRoleIds = activeRoleIds(employee.getId(), companyId);
        roleIds.forEach(this::requireActiveCurrentCompanyRole);
        delegation.requireNotOwnAccess(userId);
        delegation.requireCanDelegateRoles(changed(previousRoleIds, roleIds));
        Map<UUID, UserRole> existingByRoleId = new HashMap<>();
        userRoleRepository.findByUserIdAndCompanyId(employee.getId(), companyId)
                .forEach(userRole -> existingByRoleId.put(userRole.getRoleId(), userRole));

        existingByRoleId.values().stream()
                .filter(userRole -> !roleIds.contains(userRole.getRoleId()))
                .filter(UserRole::isActive)
                .forEach(userRole -> {
                    userRole.deactivate();
                    userRoleRepository.save(userRole);
                });
        roleIds.forEach(roleId -> activateUserRole(employee.getId(), roleId, companyId, existingByRoleId));
        Set<UUID> currentRoleIds = activeRoleIds(employee.getId(), companyId);
        auditEventRecorder.recordUndoableAction(
                AuditModule.USERS,
                AuditAction.UPDATE,
                "UserRoles",
                employee.getId(),
                relationshipAuditData("roleIds", previousRoleIds),
                relationshipAuditData("roleIds", currentRoleIds),
                Map.of(),
                relationshipAuditData("roleIds", previousRoleIds),
                relationshipAuditData("roleIds", currentRoleIds)
        );
        return currentRoleIds;
    }

    @Transactional(readOnly = true)
    public Set<UUID> findRolePermissionIds(UUID roleId) {
        requireRolesRead();
        Role role = findCurrentCompanyRole(roleId);
        return role.isSystemProtected()
                ? ownerCatalogPermissions.forRole(role).map(Permission::getId).collect(java.util.stream.Collectors.toUnmodifiableSet())
                : activePermissionIds(role.getId());
    }

    private void createActivationAndSendEmail(User employee) {
        String rawActivationToken = activationTokenGenerator.generate();
        Instant expiresAt = clock.instant().plus(accountActivationProperties.tokenTtl());
        accountActivationTokenRepository.save(AccountActivationToken.create(
                employee.getId(),
                activationTokenHasher.hash(rawActivationToken),
                expiresAt
        ));
        accountActivationEmailSender.send(employee.getEmail(), rawActivationToken, expiresAt, invitationContext.current());
    }

    private CompanyUser findCompanyUserMembership(UUID userId) {
        UUID companyId = currentCompanyId();
        return companyUserRepository.findByUserIdAndCompanyId(userId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employee"));
    }

    private User findUser(CompanyUser companyUser) {
        return userRepository.findById(companyUser.getUserId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Employee"));
    }

    private Role findCurrentCompanyRole(UUID roleId) {
        return roleRepository.findByIdAndCompanyId(roleId, currentCompanyId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Role"));
    }

    private void requireActiveCurrentCompanyRole(UUID roleId) {
        Role role = findCurrentCompanyRole(roleId);
        if (!role.isActive()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BUSINESS_RULE_VIOLATION, "O papel está inativo.");
        }
        if (role.isSystemProtected()) {
            throw protectedAccessManagementResource("O papel de dono da empresa não pode ser dado a outra pessoa.");
        }
    }

    private void requireActivePermission(UUID permissionId) {
        Permission permission = permissionRepository.findById(permissionId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Permission"));
        if (!permission.isActive()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BUSINESS_RULE_VIOLATION, "A permissão está inativa.");
        }
    }

    private void activateRolePermission(
            UUID roleId,
            UUID permissionId,
            Map<UUID, RolePermission> existingByPermissionId
    ) {
        RolePermission existingRolePermission = existingByPermissionId.get(permissionId);
        if (existingRolePermission == null) {
            rolePermissionRepository.save(RolePermission.create(roleId, permissionId));
        } else if (!existingRolePermission.isActive()) {
            existingRolePermission.activate();
            rolePermissionRepository.save(existingRolePermission);
        }
    }

    private void activateUserRole(UUID userId, UUID roleId, UUID companyId, Map<UUID, UserRole> existingByRoleId) {
        UserRole existingUserRole = existingByRoleId.get(roleId);
        if (existingUserRole == null) {
            userRoleRepository.save(UserRole.create(userId, roleId, companyId));
        } else if (!existingUserRole.isActive()) {
            existingUserRole.activate();
            userRoleRepository.save(existingUserRole);
        }
    }

    private Set<UUID> activePermissionIds(UUID roleId) {
        return rolePermissionRepository.findByRoleId(roleId).stream()
                .filter(RolePermission::isActive)
                .map(RolePermission::getPermissionId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private Set<UUID> activeRoleIds(UUID userId, UUID companyId) {
        return userRoleRepository.findByUserIdAndCompanyId(userId, companyId).stream()
                .filter(UserRole::isActive)
                .map(UserRole::getRoleId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** O que entra ou sai entre os dois conjuntos. */
    private static Set<UUID> changed(Set<UUID> before, Set<UUID> after) {
        Set<UUID> result = new HashSet<>(before);
        result.addAll(after);
        result.removeIf(id -> before.contains(id) && after.contains(id));
        return result;
    }

    private UUID currentCompanyId() {
        return tenantContextHolder.requireCurrentTenant().companyId();
    }

    private void requireMutableCompanyOwner(CompanyUser companyUser) {
        if (companyUser.isCompanyOwner()) {
            throw protectedAccessManagementResource(
                    "O dono da empresa não pode ser desativado nem ter o papel trocado."
            );
        }
    }

    private void requireMutableSystemRole(Role role) {
        if (role.isSystemProtected()) {
            throw protectedAccessManagementResource(
                    "O papel de dono da empresa não pode ser alterado nem desativado."
            );
        }
    }

    private void requireAvailableRoleName(UUID companyId, String name, UUID roleId) {
        if (roleRepository.existsNameInCompany(companyId, name, roleId)) {
            throw new com.renovar.canteiro.io.access.domain.RoleNameAlreadyExistsException();
        }
    }

    private ApiException protectedAccessManagementResource(String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, detail);
    }

    private void requireUsersRead() {
        accessAuthorizationService.requirePermission(AccessModule.USERS, AccessAction.READ);
    }

    private void requireUsersManagement() {
        accessAuthorizationService.requirePermission(AccessModule.USERS, AccessAction.MANAGE_USERS);
    }

    private void requireRolesRead() {
        accessAuthorizationService.requirePermission(AccessModule.ROLES, AccessAction.READ);
    }

    private void requireRolesManagement() {
        accessAuthorizationService.requirePermission(AccessModule.ROLES, AccessAction.MANAGE_ROLES);
    }

    private Map<String, Object> employeeAuditData(User employee) {
        return Map.of(
                "email", employee.getEmail(),
                "status", employee.getStatus().name(),
                "userType", employee.getUserType().name()
        );
    }

    private Map<String, Object> roleAuditData(Role role) {
        Map<String, Object> roleData = new HashMap<>();
        roleData.put("name", role.getName());
        roleData.put("description", role.getDescription());
        roleData.put("active", role.isActive());
        roleData.put("systemProtected", role.isSystemProtected());
        return roleData;
    }

    private Map<String, Object> relationshipAuditData(String key, Set<UUID> relationshipIds) {
        return Map.of(key, relationshipIds.stream().map(UUID::toString).sorted().toList());
    }
}
