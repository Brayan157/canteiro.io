package com.renovar.canteiro.io.access;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InitialPermissionCatalogIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void seedsControlledPermissionsForEachInitialAccessCategory() {
        assertEquals(208, permissionCount());
        assertPermission(AccessModule.CUSTOMERS, AccessAction.READ);
        assertPermission(AccessModule.CONTRACTS, AccessAction.CREATE_DIRECT);
        assertPermission(AccessModule.CONTRACTS, AccessAction.CANCEL_DIRECT);
        assertPermission(AccessModule.BILLING, AccessAction.REQUEST_UPDATE);
        assertPermission(AccessModule.PAYABLES, AccessAction.APPROVE);
        assertPermission(AccessModule.MEASUREMENTS, AccessAction.REJECT);
        assertPermission(AccessModule.REPORTING, AccessAction.EXPORT);
        assertPermission(AccessModule.REPORTING, AccessAction.SEND_REPORT);
        assertPermission(AccessModule.USERS, AccessAction.MANAGE_USERS);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.APPROVE);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS);
        assertPermission(AccessModule.VACATIONS, AccessAction.READ);
        assertPermission(AccessModule.VACATIONS, AccessAction.REQUEST_UPDATE);
        assertPermission(AccessModule.NOTICE_PERIODS, AccessAction.READ);
        assertPermission(AccessModule.NOTICE_PERIODS, AccessAction.REQUEST_CANCEL);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.MANAGE_EMPLOYMENT_TERMS);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_TRAINING_RECORDS);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.MANAGE_TRAINING_RECORDS);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_OCCUPATIONAL_HEALTH);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.MANAGE_OCCUPATIONAL_HEALTH);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_ASO_ATTACHMENT);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_TRAINING_CERTIFICATE);
        assertPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_OCCUPATIONAL_EXAM_ATTACHMENT);
        assertPermission(AccessModule.ROLES, AccessAction.MANAGE_ROLES);
        assertPermission(AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        assertPermission(AccessModule.WORKFORCE, AccessAction.MANAGE_ROLES);
        assertPermission(AccessModule.WORK_DIARY, AccessAction.REQUEST_CREATE);
        assertPermission(AccessModule.WORK_DIARY, AccessAction.APPROVE);
        assertPermission(AccessModule.WORK_DIARY, AccessAction.EXPORT);
        assertPermission(AccessModule.PPE, AccessAction.DELIVER_PPE);
        assertPermission(AccessModule.PPE, AccessAction.EXPORT);
    }

    @Test
    void doesNotSeedActionsOutsideTheirControlledModuleScope() {
        assertTrue(permissionRepository.findByModuleAndAction(
                AccessModule.AUDIT,
                AccessAction.UPDATE_DIRECT
        ).isEmpty());
        assertTrue(permissionRepository.findByModuleAndAction(
                AccessModule.REPORTING,
                AccessAction.APPROVE
        ).isEmpty());
        assertTrue(permissionRepository.findByModuleAndAction(
                AccessModule.CONTRACTS,
                AccessAction.MANAGE_ROLES
        ).isEmpty());
        assertTrue(permissionRepository.findByModuleAndAction(
                AccessModule.WORK_DIARY,
                AccessAction.MANAGE_ROLES
        ).isEmpty());
        assertTrue(permissionRepository.findByModuleAndAction(
                AccessModule.WORKFORCE,
                AccessAction.VIEW_EMPLOYMENT_TERMS
        ).isEmpty());
    }

    private void assertPermission(AccessModule module, AccessAction action) {
        assertTrue(permissionRepository.findByModuleAndAction(module, action).isPresent());
    }

    private Integer permissionCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM permission", Integer.class);
    }
}
