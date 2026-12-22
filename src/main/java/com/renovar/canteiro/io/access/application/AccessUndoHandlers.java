package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Desfazer de papéis, permissões e papéis de cada usuário. Os limites de quem administra acessos ficam no serviço. */
final class AccessUndoHandlers {
    private AccessUndoHandlers() {
    }

    static Map<String, Object> state(Role role) {
        Map<String, Object> state = new HashMap<>();
        state.put("name", role.getName());
        state.put("description", role.getDescription());
        state.put("active", role.isActive());
        return state;
    }

    private static List<String> sorted(Stream<UUID> ids) {
        return ids.map(UUID::toString).sorted().toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> ids(Map<String, Object> state, String key) {
        return (List<String>) state.get(key);
    }

    private static Set<UUID> uuids(Map<String, Object> state, String key) {
        return ids(state, key).stream().map(UUID::fromString).collect(Collectors.toSet());
    }

    private abstract static class AccessRecord implements UndoHandler {
        private final AccessAuthorizationService authorization;
        private final AccessModule module;
        private final AccessAction manage;

        AccessRecord(AccessAuthorizationService authorization, AccessModule module, AccessAction manage) {
            this.authorization = authorization;
            this.module = module;
            this.manage = manage;
        }

        @Override
        public boolean permitted() {
            return authorization.hasPermission(module, AccessAction.READ) && authorization.hasPermission(module, manage);
        }

        @Override
        public Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target) {
            return permitted() ? Optional.of(ChangeAuthorizationMode.DIRECT) : Optional.empty();
        }
    }

    @Component
    static class RoleData extends AccessRecord {
        private final RoleRepository roles;
        private final CompanyAccessManagementService service;

        RoleData(AccessAuthorizationService authorization, RoleRepository roles, CompanyAccessManagementService service) {
            super(authorization, AccessModule.ROLES, AccessAction.MANAGE_ROLES);
            this.roles = roles;
            this.service = service;
        }

        @Override
        public String entityType() {
            return "Role";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            return roles.findByIdAndCompanyId(entityId, companyId).map(AccessUndoHandlers::state)
                    .orElseThrow(() -> new TenantResourceNotFoundException("Role"));
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            return new UndoFields(current, target).text("name", "Nome do papel").text("description", "Descrição").active("active").list();
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            if (current.get("active").equals(target.get("active"))) {
                service.updateRole(entityId, new UpdateRoleCommand((String) target.get("name"), (String) target.get("description")));
            } else if (Boolean.TRUE.equals(target.get("active"))) {
                service.reactivateRole(entityId);
            } else {
                service.deactivateRole(entityId);
            }
            return null;
        }
    }

    @Component
    static class Permissions extends AccessRecord {
        private static final String KEY = "permissionIds";
        private final RoleRepository roles;
        private final RolePermissionRepository rolePermissions;
        private final PermissionRepository permissions;
        private final CompanyAccessManagementService service;

        Permissions(AccessAuthorizationService authorization, RoleRepository roles, RolePermissionRepository rolePermissions,
                    PermissionRepository permissions, CompanyAccessManagementService service) {
            super(authorization, AccessModule.ROLES, AccessAction.MANAGE_ROLES);
            this.roles = roles;
            this.rolePermissions = rolePermissions;
            this.permissions = permissions;
            this.service = service;
        }

        @Override
        public String entityType() {
            return "RolePermissions";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            roles.findByIdAndCompanyId(entityId, companyId).orElseThrow(() -> new TenantResourceNotFoundException("Role"));
            return Map.of(KEY, sorted(rolePermissions.findByRoleId(entityId).stream().filter(RolePermission::isActive)
                    .map(RolePermission::getPermissionId)));
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            Set<String> changed = new HashSet<>(ids(current, KEY));
            changed.addAll(ids(target, KEY));
            changed.removeIf(id -> ids(current, KEY).contains(id) && ids(target, KEY).contains(id));
            return changed.stream().map(id -> {
                String code = permissions.findById(UUID.fromString(id))
                        .map(permission -> permission.getModule().name() + "." + permission.getAction().name()).orElse(id);
                return new Field(code, value(current, id), value(target, id), code);
            }).sorted(java.util.Comparator.comparing(Field::label)).toList();
        }

        private static String value(Map<String, Object> state, String id) {
            return ids(state, KEY).contains(id) ? "Permitido" : "Sem permissão";
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            service.replaceRolePermissions(entityId, new ReplaceRolePermissionsCommand(uuids(target, KEY)));
            return null;
        }
    }

    @Component
    static class UserRoles extends AccessRecord {
        private static final String KEY = "roleIds";
        private final UserRoleRepository userRoles;
        private final RoleRepository roles;
        private final CompanyAccessManagementService service;

        UserRoles(AccessAuthorizationService authorization, UserRoleRepository userRoles, RoleRepository roles,
                  CompanyAccessManagementService service) {
            super(authorization, AccessModule.USERS, AccessAction.MANAGE_USERS);
            this.userRoles = userRoles;
            this.roles = roles;
            this.service = service;
        }

        @Override
        public String entityType() {
            return "UserRoles";
        }

        @Override
        public Map<String, Object> currentState(UUID companyId, UUID entityId) {
            return Map.of(KEY, sorted(userRoles.findByUserIdAndCompanyId(entityId, companyId).stream().filter(UserRole::isActive)
                    .map(UserRole::getRoleId)));
        }

        @Override
        public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
            return current.equals(target) ? List.of()
                    : List.of(new Field("Papéis", names(companyId, current), names(companyId, target), null));
        }

        private String names(UUID companyId, Map<String, Object> state) {
            return ids(state, KEY).isEmpty() ? null : ids(state, KEY).stream()
                    .map(id -> roles.findByIdAndCompanyId(UUID.fromString(id), companyId).map(Role::getName).orElse("Papel indisponível"))
                    .sorted().collect(Collectors.joining(", "));
        }

        @Override
        public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
            service.replaceEmployeeRoles(entityId, new ReplaceUserRolesCommand(uuids(target, KEY)));
            return null;
        }
    }
}
