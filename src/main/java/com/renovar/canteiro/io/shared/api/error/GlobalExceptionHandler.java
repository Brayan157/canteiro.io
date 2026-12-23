package com.renovar.canteiro.io.shared.api.error;

import com.renovar.canteiro.io.identity.application.LoginRateLimitException;
import com.renovar.canteiro.io.shared.infrastructure.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookAuthenticationException;

import java.net.URI;
import java.util.List;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // Opcional: testes de fatia web podem subir o handler sem a camada de auditoria.
    private final org.springframework.beans.factory.ObjectProvider<com.renovar.canteiro.io.governance.application.SecurityAuditRecorder> securityAudit;

    public GlobalExceptionHandler(org.springframework.beans.factory.ObjectProvider<com.renovar.canteiro.io.governance.application.SecurityAuditRecorder> securityAudit) {
        this.securityAudit = securityAudit;
    }

    private void auditDenied(HttpServletRequest request) {
        securityAudit.ifAvailable(recorder -> recorder.recordAccessDenied(request.getMethod(), request.getRequestURI()));
    }

    @ExceptionHandler(LoginRateLimitException.class)
    ResponseEntity<ProblemDetail> handleLoginRateLimit(LoginRateLimitException exception, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()))
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(problem(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.LOGIN_RATE_LIMITED, exception.getMessage(), request));
    }

    @ExceptionHandler(ApiException.class)
    ProblemDetail handleApiException(ApiException exception, HttpServletRequest request) {
        if (exception.getStatus() == HttpStatus.FORBIDDEN) auditDenied(request);
        ProblemDetail result = problem(exception.getStatus(), exception.getErrorCode(), exception.getMessage(), request);
        if (!exception.getViolations().isEmpty()) result.setProperty("violations", exception.getViolations());
        if (exception.getReason() != null) result.setProperty("reason", exception.getReason());
        return result;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException exception, HttpServletRequest request) {
        List<FieldViolation> violations = exception.getBindingResult().getFieldErrors().stream()
                .map(this::toViolation)
                .toList();
        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED,
                "Um ou mais campos são inválidos.",
                request
        );
        problem.setProperty("violations", violations);
        return problem;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail handleInvalidParameterType(MethodArgumentTypeMismatchException exception, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "Um ou mais parâmetros da requisição têm tipo inválido.", request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail handleConstraintViolation(ConstraintViolationException exception, HttpServletRequest request) {
        List<FieldViolation> violations = exception.getConstraintViolations().stream()
                .map(violation -> new FieldViolation(violation.getPropertyPath().toString(), violation.getMessage()))
                .toList();
        ProblemDetail problem = problem(
                HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED,
                "Um ou mais parâmetros são inválidos.",
                request
        );
        problem.setProperty("violations", violations);
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableMessage(HttpMessageNotReadableException exception, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST, "O conteúdo da requisição é inválido.", request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail handleAccessDenied(AccessDeniedException exception, HttpServletRequest request) {
        auditDenied(request);
        return problem(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Acesso negado.", request);
    }

    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    ProblemDetail handleMissingParameter(org.springframework.web.bind.MissingServletRequestParameterException exception, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST, "Falta um parâmetro obrigatório na requisição.", request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail handleIllegalArgument(IllegalArgumentException exception, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, exception.getMessage(), request);
    }

    @ExceptionHandler(com.renovar.canteiro.io.payables.domain.PayableCatalogConflictException.class)
    ProblemDetail handlePayableCatalogConflict(com.renovar.canteiro.io.payables.domain.PayableCatalogConflictException exception, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, exception.getMessage(), request);
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail handleIllegalState(IllegalStateException exception, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, exception.getMessage(), request);
    }

    @ExceptionHandler(com.renovar.canteiro.io.receivables.domain.InvoiceServiceCoverageViolation.class)
    ProblemDetail handleInvoiceCoverage(com.renovar.canteiro.io.receivables.domain.InvoiceServiceCoverageViolation exception,HttpServletRequest request){
        ProblemDetail value=problem(HttpStatus.CONFLICT,ErrorCode.BUSINESS_RULE_VIOLATION,exception.getMessage(),request);
        value.setProperty("reason",exception.reason());return value;
    }

    @ExceptionHandler(com.renovar.canteiro.io.receivables.domain.InvoiceFiscalIdentityConflict.class)
    ProblemDetail handleInvoiceIdentity(com.renovar.canteiro.io.receivables.domain.InvoiceFiscalIdentityConflict exception,HttpServletRequest request){
        ProblemDetail value=problem(HttpStatus.CONFLICT,ErrorCode.BUSINESS_RULE_VIOLATION,exception.getMessage(),request);
        value.setProperty("reason","INVOICE_FISCAL_IDENTITY_ALREADY_REGISTERED");return value;
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    ProblemDetail handleUploadLimit(org.springframework.web.multipart.MaxUploadSizeExceededException exception,HttpServletRequest request){
        return problem(HttpStatus.valueOf(413),ErrorCode.VALIDATION_FAILED,"O arquivo enviado excede o tamanho máximo permitido.",request);
    }

    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    ProblemDetail handleMissingUpload(org.springframework.web.multipart.support.MissingServletRequestPartException exception,HttpServletRequest request){
        return problem(HttpStatus.BAD_REQUEST,ErrorCode.MALFORMED_REQUEST,"Falta um campo obrigatório no envio do arquivo.",request);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail handleOptimisticLockingFailure(OptimisticLockingFailureException exception, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "O saldo de faturamento do contrato mudou durante a operação. Tente novamente.", request);
    }

    @ExceptionHandler(PaymentGatewayWebhookAuthenticationException.class)
    ProblemDetail handleWebhookAuthentication(
            PaymentGatewayWebhookAuthenticationException exception, HttpServletRequest request
    ) {
        return problem(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHENTICATED, "Falha na autenticação do webhook.", request);
    }

    // Client mistakes raised by Spring MVC itself must not be reported (and logged) as server failures.
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    ProblemDetail handleNoResource(org.springframework.web.servlet.resource.NoResourceFoundException exception, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "O recurso solicitado não existe.", request);
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMethodNotSupported(
            org.springframework.web.HttpRequestMethodNotSupportedException exception, HttpServletRequest request
    ) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (exception.getSupportedHttpMethods() != null && !exception.getSupportedHttpMethods().isEmpty()) {
            response.allow(exception.getSupportedHttpMethods().toArray(org.springframework.http.HttpMethod[]::new));
        }
        return response.body(problem(HttpStatus.METHOD_NOT_ALLOWED, ErrorCode.MALFORMED_REQUEST,
                "O método HTTP não é aceito para este recurso.", request));
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    ProblemDetail handleMediaTypeNotSupported(org.springframework.web.HttpMediaTypeNotSupportedException exception, HttpServletRequest request) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorCode.MALFORMED_REQUEST,
                "O tipo de conteúdo da requisição não é aceito.", request);
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException.class)
    ProblemDetail handleMediaTypeNotAcceptable(org.springframework.web.HttpMediaTypeNotAcceptableException exception, HttpServletRequest request) {
        return problem(HttpStatus.NOT_ACCEPTABLE, ErrorCode.MALFORMED_REQUEST,
                "O formato de resposta solicitado não está disponível.", request);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception exception, HttpServletRequest request) {
        Throwable root = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(exception);
        if (root instanceof java.sql.SQLException sql && "23514".equals(sql.getSQLState())
                && sql.getMessage().contains("company_user_license_limit")) {
            return handleApiException(new ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    ErrorCode.BUSINESS_RULE_VIOLATION, "Limite de usuários atingido. Desative um acesso ou altere o plano.",
                    java.util.List.of(), "USER_LIMIT_REACHED"), request);
        }
        // Do not place exception details in the response. The log has the full causal chain
        // and the correlation id required to investigate it without disclosing internals.
        LOGGER.error("Unhandled API exception [correlationId={}, method={}, path={}]",
                CorrelationIdFilter.getCorrelationId(request), request.getMethod(), request.getRequestURI(), exception);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                ErrorCode.INTERNAL_ERROR,
                "Ocorreu um erro inesperado.",
                request
        );
    }

    private FieldViolation toViolation(FieldError error) {
        return new FieldViolation(error.getField(), error.getDefaultMessage());
    }

    private ProblemDetail problem(HttpStatus status, ErrorCode errorCode, String detail, HttpServletRequest request) {
        String shown = UserFacingDetail.of(status, detail);
        if (!shown.equals(detail)) {
            LOGGER.info("Technical message replaced [correlationId={}]: {}", CorrelationIdFilter.getCorrelationId(request), detail);
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, shown);
        problem.setType(URI.create("urn:canteiro:problem:" + errorCode.name().toLowerCase()));
        problem.setTitle(errorCode.name());
        problem.setProperty("code", errorCode.name());
        problem.setProperty("correlationId", CorrelationIdFilter.getCorrelationId(request));
        return problem;
    }
}
