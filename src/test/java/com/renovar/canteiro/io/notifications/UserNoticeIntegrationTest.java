package com.renovar.canteiro.io.notifications;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.notifications.application.NoticeDigestService;
import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.subscription.application.CompanySubscriptionAccessService;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@TestPropertySource(properties = {"notifications.user-notices.companies=*", "notifications.delivery.enabled=false"})
class UserNoticeIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final LocalDate TUESDAY = LocalDate.of(2026, 12, 22);
    private static final String NOTICES = "/api/v1/company/notices";

    @Autowired JdbcTemplate jdbc;
    @Autowired NoticeDigestService digest;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean NotificationPort mail;
    @MockitoSpyBean BusinessCalendar calendar;
    @MockitoSpyBean CompanySubscriptionAccessService access;

    private UUID company;

    @BeforeEach
    void company() {
        jdbc.update("UPDATE company SET active = FALSE");
        company = UUID.randomUUID();
        jdbc.update("INSERT INTO company (id, corporate_name, document, email) VALUES (?, 'Fixture', ?, ?)",
                company, company.toString().substring(0, 12), company + "@example.test");
        today(TUESDAY);
    }

    @ParameterizedTest
    @CsvSource({
            "EMPLOYEES,VIEW_EMPLOYMENT_TERMS,PROBATION_END",
            "VACATIONS,READ,VACATION_START",
            "EMPLOYEES,VIEW_OCCUPATIONAL_HEALTH,ASO_EXPIRY",
            "EMPLOYEES,VIEW_TRAINING_RECORDS,TRAINING_EXPIRY",
            "PAYABLES,READ,PAYABLE_DUE",
            "RECEIVABLES,READ,RECEIVABLE_OVERDUE",
    })
    void eachPersonReceivesOnlyTheTopicOfTheirPermission(String module, String action, String kind) throws Exception {
        everyDeadline();
        UUID person = user();
        grant(person, module, action);
        UUID outsider = user();
        grant(outsider, "WORKS", "READ");

        digest.run();

        assertThat(kinds(person)).containsExactly(kind);
        assertThat(emails(person)).hasSize(1);
        assertThat(kinds(outsider)).isEmpty();
        assertThat(emails(outsider)).isEmpty();
    }

    @Test
    void ownerReceivesEveryTopicWithoutAnyStoredPermission() throws Exception {
        everyDeadline();
        UUID owner = owner();

        digest.run();

        assertThat(kinds(owner)).containsExactlyInAnyOrder("PROBATION_END", "VACATION_START", "ASO_EXPIRY",
                "TRAINING_EXPIRY", "PAYABLE_DUE", "RECEIVABLE_OVERDUE");
        assertThat(emails(owner).getFirst().subject()).isEqualTo("Canteiro.io - 6 avisos para hoje");
        assertThat(emails(owner).getFirst().content()).doesNotContain("1234", "ASO");
    }

    @Test
    void losingThePermissionHidesTheNoticeAndStopsTheQueuedEmail() throws Exception {
        everyDeadline();
        UUID person = user();
        grant(person, "PAYABLES", "READ");
        doThrow(new IllegalStateException("smtp")).when(mail).send(argThat(message -> to(message, person)));
        assertThat(digest.run().failed()).isEqualTo(1);
        assertThat(kinds(person)).containsExactly("PAYABLE_DUE");

        jdbc.update("UPDATE user_role SET active = FALSE WHERE user_id = ?", person);
        doNothing().when(mail).send(any());
        org.mockito.Mockito.clearInvocations(mail);
        digest.run();

        assertThat(kinds(person)).isEmpty();
        assertThat(emails(person)).isEmpty();
    }

    @Test
    void aFailedEmailIsRetriedOnceAndRepeatedRunsNeverDuplicate() throws Exception {
        everyDeadline();
        UUID person = user();
        grant(person, "PAYABLES", "READ");
        doThrow(new IllegalStateException("smtp")).when(mail).send(argThat(message -> to(message, person)));
        digest.run();
        doNothing().when(mail).send(any());
        org.mockito.Mockito.clearInvocations(mail);

        digest.run();
        digest.run();
        today(TUESDAY.plusDays(1));
        digest.run();

        assertThat(emails(person)).hasSize(1);
        assertThat(kinds(person)).hasSize(1);
    }

    @Test
    void theEmployeeNeverReceivesTheManagementNoticeAboutThemselves() throws Exception {
        UUID boss = user();
        UUID colleague = user();
        for (UUID person : List.of(boss, colleague)) {
            grant(person, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS");
        }
        UUID employee = employee("Chefe de RH", boss);
        term(employment(employee), 1, "PROBATION", TUESDAY.plusDays(7));

        digest.run();

        assertThat(kinds(boss)).isEmpty();
        assertThat(emails(boss)).isEmpty();
        assertThat(kinds(colleague)).containsExactly("PROBATION_END");
    }

    @Test
    void mutedTopicStaysInTheBellAndOutOfTheEmail() throws Exception {
        everyDeadline();
        UUID person = user();
        grant(person, "PAYABLES", "READ");
        String preferences = NOTICES + "/preferences";
        mvc.perform(get(preferences).with(as(person))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].topic").value("PAYABLE"))
                .andExpect(jsonPath("$[0].emailEnabled").value(true));
        mvc.perform(put(preferences + "/HEALTH").with(as(person)).contentType("application/json")
                .content("{\"emailEnabled\":true}")).andExpect(status().isForbidden());
        mvc.perform(put(preferences + "/PAYABLE").with(as(person)).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(preferences + "/PAYABLE").with(as(person)).contentType("application/json")
                .content("{\"emailEnabled\":false}")).andExpect(status().isOk());

        digest.run();

        assertThat(kinds(person)).containsExactly("PAYABLE_DUE");
        assertThat(emails(person)).isEmpty();
    }

    @Test
    void readingIsPersonalAndResolvedDeadlinesLeaveTheBell() throws Exception {
        everyDeadline();
        UUID first = user();
        UUID second = user();
        for (UUID person : List.of(first, second)) {
            grant(person, "PAYABLES", "READ");
        }
        digest.run();
        String id = inbox(first).at("/items/0/id").asText();

        mvc.perform(post(NOTICES + "/" + id + "/read").with(as(second))).andExpect(status().isNotFound());
        mvc.perform(post(NOTICES + "/" + id + "/read").with(as(first))).andExpect(status().isNoContent());
        mvc.perform(post(NOTICES + "/" + id + "/read").with(as(first))).andExpect(status().isNoContent());
        assertThat(inbox(first).get("unreadCount").asInt()).isZero();
        assertThat(inbox(first).get("total").asInt()).isEqualTo(1);
        assertThat(inbox(second).get("unreadCount").asInt()).isEqualTo(1);
        mvc.perform(post(NOTICES + "/read").with(as(second))).andExpect(status().isNoContent());
        assertThat(inbox(second).get("unreadCount").asInt()).isZero();

        jdbc.update("UPDATE payable SET status = 'CANCELLED' WHERE company_id = ?", company);
        assertThat(inbox(first).get("total").asInt()).isZero();
    }

    @Test
    void aCloserMilestoneBecomesUnreadAgainWithoutRepeatingTheItem() throws Exception {
        UUID person = user();
        grant(person, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS");
        UUID job = employment(employee("Ana", null));
        term(job, 1, "PROBATION", TUESDAY.plusDays(8));
        digest.run();
        mvc.perform(post(NOTICES + "/read").with(as(person))).andExpect(status().isNoContent());

        today(TUESDAY.plusDays(1));
        digest.run();
        assertThat(inbox(person).get("total").asInt()).isEqualTo(1);
        assertThat(inbox(person).get("unreadCount").asInt()).isEqualTo(1);

        term(job, 2, "INDEFINITE", null);
        assertThat(kinds(person)).isEmpty();
    }

    @Test
    void newerDocumentsReplaceTheOldOnesAndDismissedEmployeesAreSkipped() throws Exception {
        UUID person = user();
        grant(person, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "VIEW_TRAINING_RECORDS");
        UUID renewed = employee("Renovado", null);
        document(renewed, "ASO", null, TUESDAY.minusYears(1), TUESDAY.plusDays(5));
        document(renewed, "ASO", null, TUESDAY.minusDays(2), TUESDAY.plusYears(1));
        document(renewed, "EXAM", "Audiometria", TUESDAY.minusYears(1), TUESDAY.plusDays(5));
        document(renewed, "EXAM", " audiometria ", TUESDAY.minusDays(2), null);
        document(renewed, "TRAINING", "NR 35", TUESDAY.minusYears(2), null);
        UUID dismissed = employee("Desligado", null);
        UUID job = employment(dismissed);
        document(dismissed, "ASO", null, TUESDAY.minusYears(1), TUESDAY.plusDays(5));
        jdbc.update("UPDATE employee_employment SET ended_on = ? WHERE id = ?", TUESDAY, job);
        UUID inactive = employee("Inativo", null);
        document(inactive, "TRAINING", "NR 10", TUESDAY.minusYears(1), TUESDAY.plusDays(5));
        jdbc.update("UPDATE employee SET active = FALSE WHERE id = ?", inactive);

        digest.run();

        assertThat(kinds(person)).isEmpty();
    }

    @Test
    void announcesTheVacationReturnTheDayBefore() throws Exception {
        UUID person = user();
        grant(person, "VACATIONS", "READ");
        vacation(employee("Bia", null), TUESDAY.minusDays(10), TUESDAY);

        digest.run();

        assertThat(kinds(person)).containsExactly("VACATION_RETURN");
        assertThat(emails(person).getFirst().content()).contains("Bia: volta das férias em 23/12/2026 (amanhã)");
    }

    @Test
    void weekendBlockedAndInactiveRecipientsStaySilent() throws Exception {
        everyDeadline();
        UUID person = user();
        grant(person, "PAYABLES", "READ");
        UUID inactive = user();
        grant(inactive, "PAYABLES", "READ");
        jdbc.update("UPDATE app_user SET status = 'INACTIVE' WHERE id = ?", inactive);

        today(TUESDAY.plusDays(4));
        digest.run();
        today(TUESDAY);
        for (var level : List.of(SubscriptionAccessLevel.BLOCKED, SubscriptionAccessLevel.ENDED_READ_ONLY)) {
            doReturn(level).when(access).resolveAccessLevel(company);
            digest.run();
        }
        assertThat(emails(person)).isEmpty();

        doReturn(SubscriptionAccessLevel.READ_ONLY).when(access).resolveAccessLevel(company);
        digest.run();
        assertThat(emails(person)).hasSize(1);
        assertThat(emails(inactive)).isEmpty();
    }

    @Test
    void anotherCompanyNeverSharesNotices() throws Exception {
        UUID outsider = user();
        grant(outsider, "PAYABLES", "READ");
        UUID first = company;
        company();
        jdbc.update("UPDATE company SET active = TRUE WHERE id = ?", first);
        everyDeadline();

        digest.run();

        assertThat(kinds(outsider)).isEmpty();
        assertThat(emails(outsider)).isEmpty();
    }

    private void today(LocalDate date) {
        doReturn(date).when(calendar).today(any());
    }

    /** Um prazo de cada assunto que já deve ser avisado na terça. */
    private void everyDeadline() {
        UUID employee = employee("Maria", null);
        UUID job = term(employment(employee), 1, "PROBATION", TUESDAY.plusDays(15));
        assertThat(job).isNotNull();
        vacation(employee, TUESDAY.plusDays(7), TUESDAY.plusDays(27));
        document(employee, "ASO", null, TUESDAY.minusYears(1), TUESDAY.plusDays(30));
        document(employee, "TRAINING", "NR 35", TUESDAY.minusYears(1), TUESDAY);
        payable(TUESDAY.plusDays(3));
        receivable(TUESDAY.minusDays(1));
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_user (id, email, user_type, status, password_hash, password_changed_at)
                VALUES (?, ?, 'COMPANY', 'ACTIVE', 'synthetic-test-fixture', CURRENT_TIMESTAMP)
                """, id, id + "@example.test");
        jdbc.update("INSERT INTO company_user (id, company_id, user_id) VALUES (?, ?, ?)", UUID.randomUUID(), company, id);
        return id;
    }

    private UUID owner() {
        UUID id = user();
        jdbc.update("UPDATE company_user SET company_owner = TRUE WHERE user_id = ?", id);
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO access_role (id, company_id, name, system_protected) VALUES (?, ?, 'Dono', TRUE)", role, company);
        jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)", UUID.randomUUID(), id, role, company);
        return id;
    }

    private void grant(UUID user, String module, String... actions) {
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO access_role (id, company_id, name) VALUES (?, ?, ?)", role, company, role.toString());
        jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)", UUID.randomUUID(), user, role, company);
        for (String action : actions) {
            assertThat(jdbc.update("""
                    INSERT INTO role_permission (id, role_id, permission_id)
                    SELECT ?, ?, id FROM permission WHERE module = ? AND action = ?
                    """, UUID.randomUUID(), role, module, action)).isEqualTo(1);
        }
    }

    private UUID employee(String name, UUID user) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO employee (id, company_id, full_name, user_id) VALUES (?, ?, ?, ?)", id, company, name, user);
        return id;
    }

    private UUID recorder() {
        return jdbc.queryForObject("SELECT user_id FROM company_user WHERE company_id = ? ORDER BY user_id LIMIT 1", UUID.class,
                company);
    }

    private void ensureRecorder() {
        if (jdbc.queryForObject("SELECT count(*) FROM company_user WHERE company_id = ?", Long.class, company) == 0) {
            user();
        }
    }

    private UUID employment(UUID employee) {
        ensureRecorder();
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO employee_employment (id, company_id, employee_id, started_on, recorded_by_user_id, recorded_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, id, company, employee, TUESDAY.minusDays(60), recorder());
        return id;
    }

    private UUID term(UUID employment, int version, String type, LocalDate end) {
        jdbc.update("""
                INSERT INTO employee_employment_term (company_id, employee_id, employment_id, employment_version, operation,
                    contract_type, planned_end_on, recorded_by_user_id, recorded_at)
                SELECT company_id, employee_id, id, ?, ?, ?, ?, recorded_by_user_id, CURRENT_TIMESTAMP
                FROM employee_employment WHERE id = ?
                """, version, "INDEFINITE".equals(type) ? "MAKE_INDEFINITE" : "RECORD", type, end, employment);
        return employment;
    }

    private void vacation(UUID employee, LocalDate start, LocalDate end) {
        var open = jdbc.queryForList("SELECT id FROM employee_employment WHERE employee_id = ?", UUID.class, employee);
        UUID job = open.isEmpty() ? employment(employee) : open.getFirst();
        jdbc.update("""
                INSERT INTO employee_employment_period_revision (company_id, employee_id, employment_id, kind, period_id,
                    version, operation, started_on, planned_end_on, reason, recorded_by_user_id, recorded_at)
                VALUES (?, ?, ?, 'VACATION', ?, 1, 'CREATE', ?, ?, NULL, ?, CURRENT_TIMESTAMP)
                """, company, employee, job, UUID.randomUUID(), start, end, recorder());
    }

    private void document(UUID employee, String category, String title, LocalDate recordedOn, LocalDate validUntil) {
        jdbc.update("""
                INSERT INTO employee_compliance_record (id, company_id, employee_id, category, title, exam_type, recorded_on, valid_until)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), company, employee, category, title, "ASO".equals(category) ? "PERIODIC" : null,
                recordedOn, validUntil);
    }

    private void payable(LocalDate dueOn) {
        UUID group = UUID.randomUUID();
        jdbc.update("INSERT INTO payable_financial_group (id, company_id) VALUES (?, ?)", group, company);
        jdbc.update("""
                INSERT INTO payable (id, company_id, financial_scope, financial_group_id, currency, description, reference,
                    issued_on, due_on, original_amount, status)
                VALUES (?, ?, 'COMPANY', ?, 'BRL', 'Aluguel de andaime', 'CP-1', ?, ?, 1234.00, 'OPEN')
                """, UUID.randomUUID(), company, group, dueOn.minusDays(5), dueOn);
    }

    private void receivable(LocalDate dueOn) {
        UUID customer = UUID.randomUUID();
        UUID work = UUID.randomUUID();
        UUID contract = UUID.randomUUID();
        UUID installment = UUID.randomUUID();
        jdbc.update("INSERT INTO final_customer (id, company_id, customer_type, name, document) VALUES (?, ?, 'LEGAL', 'Cliente', '12345678000190')",
                customer, company);
        jdbc.update("""
                INSERT INTO obra (id, company_id, final_customer_id, name, execution_location_type, status)
                VALUES (?, ?, ?, 'Obra', 'FINAL_CUSTOMER_LOCATION', 'ACTIVE')
                """, work, company, customer);
        jdbc.update("INSERT INTO contract (id, company_id, work_id, name, status) VALUES (?, ?, ?, 'Contrato', 'ACTIVE')",
                contract, company, work);
        jdbc.update("""
                INSERT INTO billing_installment (id, company_id, contract_id, reference, due_on, status)
                VALUES (?, ?, ?, 'P-1', ?, 'OPEN')
                """, installment, company, contract, dueOn);
        jdbc.update("""
                INSERT INTO receivable (id, company_id, contract_id, billing_installment_id, financial_group_id, reference,
                    issued_on, due_on, original_amount, status)
                VALUES (?, ?, ?, ?, ?, 'P-1', ?, ?, 1234.00, 'OPEN')
                """, UUID.randomUUID(), company, contract, installment, UUID.randomUUID(), dueOn.minusDays(30), dueOn);
    }

    private RequestPostProcessor as(UUID user) {
        return jwt().jwt(token -> token.subject(user.toString()));
    }

    private JsonNode inbox(UUID user) throws Exception {
        return json.readTree(mvc.perform(get(NOTICES).with(as(user))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private List<String> kinds(UUID user) throws Exception {
        List<String> kinds = new ArrayList<>();
        inbox(user).get("items").forEach(item -> kinds.add(item.get("kind").asText()));
        return kinds;
    }

    private static boolean to(EmailNotification message, UUID user) {
        return message != null && message.recipient().equals(user + "@example.test");
    }

    private List<EmailNotification> emails(UUID user) {
        var captor = ArgumentCaptor.forClass(EmailNotification.class);
        verify(mail, atLeast(0)).send(captor.capture());
        return captor.getAllValues().stream().filter(message -> to(message, user)).toList();
    }
}
