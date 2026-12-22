package com.renovar.canteiro.io.notifications.api;

import com.renovar.canteiro.io.notifications.application.UserNoticeService;
import com.renovar.canteiro.io.notifications.application.UserNoticeService.Preference;
import com.renovar.canteiro.io.notifications.application.UserNoticeService.VisibleNotice;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/notices")
public class UserNoticeController {
    private final UserNoticeService service;

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists the authenticated person's own open notices",
            description = "Permissions and the official source are checked on every read. enabled is false while the company "
                    + "has the notices turned off. unreadCount and total cover all visible notices, not only this page.")
    @ApiResponse(responseCode = "200", description = "Own visible notices, newest first")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<UserNoticesResponse> listNotices(@RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var inbox = service.inbox(offset, limit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new UserNoticesResponse(inbox.enabled(),
                inbox.asOf(), inbox.unread(), inbox.total(), offset, limit,
                inbox.items().stream().map(UserNoticeResponse::from).toList()));
    }

    @PostMapping("/{noticeId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Marks one own notice as read", description = "Idempotent. Reading never resolves the source.")
    @ApiResponse(responseCode = "204", description = "Notice is read")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public void markNoticeRead(@PathVariable UUID noticeId) {
        service.markRead(noticeId);
    }

    @PostMapping("/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Marks every own visible notice as read")
    @ApiResponse(responseCode = "204", description = "Notices are read")
    public void markAllNoticesRead() {
        service.markAllRead();
    }

    @GetMapping(value = "/preferences", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists own e-mail choices for the topics the person may receive")
    @ApiResponse(responseCode = "200", description = "E-mail choice by permitted topic")
    public ResponseEntity<List<NoticePreferenceResponse>> listNoticePreferences() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preferences().stream().map(NoticePreferenceResponse::from).toList());
    }

    @PutMapping(value = "/preferences/{topic}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Turns the e-mail of one permitted topic on or off",
            description = "Only affects the person's own e-mail summary. It never grants access to a topic.")
    @ApiResponse(responseCode = "200", description = "Saved choice")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    public NoticePreferenceResponse saveNoticePreference(@PathVariable NoticeTopic topic,
            @Valid @RequestBody NoticePreferenceUpdateRequest request) {
        return NoticePreferenceResponse.from(service.savePreference(topic, request.emailEnabled()));
    }

    public record UserNoticesResponse(boolean enabled, LocalDate asOf, int unreadCount, int total, int offset, int limit,
            List<UserNoticeResponse> items) { }

    public record UserNoticeResponse(UUID id, NoticeKind kind, NoticeTopic topic, LocalDate dueOn,
            @Schema(description = "Record behind the notice: employee, payable, receivable, change request, work, "
                    + "measurement or billing installment") UUID targetId,
            @Schema(types = {"string", "null"}, format = "uuid", description = "Contract of the billing installment. INVOICE_MISSING only")
            UUID contractId,
            @Schema(description = "Employee, supplier, customer, work, measurement or requester name") String subject,
            @Schema(types = {"string", "null"}, description = "Course or exam name, record reference, or the area of the change request") String detail,
            Instant createdAt, boolean read) {
        private static UserNoticeResponse from(VisibleNotice item) {
            var deadline = item.deadline();
            return new UserNoticeResponse(item.notice().id(), deadline.kind(), deadline.kind().topic(), deadline.dueOn(),
                    deadline.targetId(), deadline.contractId(), deadline.subject(), deadline.detail(), item.notice().createdAt(),
                    item.notice().readAt() != null);
        }
    }

    public record NoticePreferenceResponse(NoticeTopic topic, boolean emailEnabled) {
        private static NoticePreferenceResponse from(Preference preference) {
            return new NoticePreferenceResponse(preference.topic(), preference.emailEnabled());
        }
    }

    public record NoticePreferenceUpdateRequest(@NotNull Boolean emailEnabled) { }
}
