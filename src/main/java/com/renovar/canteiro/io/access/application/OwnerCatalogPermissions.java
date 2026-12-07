package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.Permission;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.stream.Stream;

@Component
@RequiredArgsConstructor
public class OwnerCatalogPermissions {
    private final PermissionRepository permissionRepository;
    private final CompanyUserRepository companyUserRepository;

    public Stream<Permission> forUser(Role role, UUID userId) {
        return hasOwnerRole(role, userId) ? forRole(role) : Stream.empty();
    }

    public Stream<Permission> forUser(Role role, UUID userId, AccessModule module) {
        return hasOwnerRole(role, userId) ? permissionRepository.findActiveByModule(module).stream() : Stream.empty();
    }

    public Stream<Permission> forRole(Role role) {
        return isProtectedOwnerRole(role)
                ? permissionRepository.findAll(Pageable.unpaged()).stream().filter(Permission::isActive)
                : Stream.empty();
    }

    private boolean hasOwnerRole(Role role, UUID userId) {
        return isProtectedOwnerRole(role) && companyUserRepository.findByUserIdAndCompanyId(userId, role.getCompanyId())
                .map(CompanyUser::isCompanyOwner).orElse(false);
    }

    private boolean isProtectedOwnerRole(Role role) {
        return role.isActive() && role.isSystemProtected();
    }

}
