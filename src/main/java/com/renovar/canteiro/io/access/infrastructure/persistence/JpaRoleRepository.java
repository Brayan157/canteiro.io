package com.renovar.canteiro.io.access.infrastructure.persistence;

import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.RoleNameAlreadyExistsException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JpaRoleRepository implements RoleRepository {

    private final RoleJpaRepository roleJpaRepository;
    private final RolePersistenceMapper rolePersistenceMapper;

    @Override
    public boolean existsNameInCompany(UUID companyId, String name, UUID excludingRoleId) {
        return roleJpaRepository.existsNameInCompany(companyId, name, excludingRoleId);
    }

    @Override
    public Role save(Role role) {
        try {
            return saveRole(role);
        } catch (org.springframework.dao.DataIntegrityViolationException duplicated) {
            // Corrida entre duas gravações com o mesmo nome: uk_access_role_company_name_normalized.
            throw new RoleNameAlreadyExistsException();
        }
    }

    private Role saveRole(Role role) {
        if (role.getId() == null) {
            return rolePersistenceMapper.toDomain(roleJpaRepository.saveAndFlush(rolePersistenceMapper.toJpaEntity(role)));
        }
        RoleJpaEntity entity = roleJpaRepository.findById(role.getId())
                .orElseThrow(() -> new IllegalStateException("Role must exist before it can be updated"));
        rolePersistenceMapper.updateJpaEntity(entity, role);
        return rolePersistenceMapper.toDomain(roleJpaRepository.saveAndFlush(entity));
    }

    @Override
    public Optional<Role> findByIdAndCompanyId(UUID roleId, UUID companyId) {
        return roleJpaRepository.findByIdAndCompanyId(roleId, companyId).map(rolePersistenceMapper::toDomain);
    }

    @Override
    public Page<Role> findByCompanyId(UUID companyId, Pageable pageable) {
        return roleJpaRepository.findByCompanyId(companyId, pageable).map(rolePersistenceMapper::toDomain);
    }
}
