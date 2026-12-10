package com.renovar.canteiro.io.reporting.api;

import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase;
import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase.Detail;
import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase.EstimateCoverage;
import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase.Labor;
import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase.TimeCoverage;
import com.renovar.canteiro.io.reporting.application.ReadWorkManagerialResultUseCase.View;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class WorkManagerialResultController {
    private final ReadWorkManagerialResultUseCase results;

    @GetMapping("/api/v1/company/works/{workId}/diary/managerial-result")
    @Operation(operationId = "getWorkManagerialResult",
            summary = "Read recorded result, cash and diary labor by work, contract and service in one currency")
    public WorkManagerialResultResponse read(
            @PathVariable UUID workId,
            @RequestParam(required = false) UUID contractId,
            @RequestParam(required = false) UUID serviceId,
            @RequestParam CurrencyCode currency,
            @Parameter(description = "Defaults to the earliest authorized fact of this work and currency through to")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @Parameter(description = "Optional simulated cost per person-hour in the selected currency",
                    schema = @Schema(pattern = "[0-9]{1,13}(?:[.][0-9]{1,2})?"))
            @RequestParam(required = false) String referenceHourlyRate) {
        var result = results.read(workId, contractId, serviceId, currency, from, to, referenceHourlyRate);
        var detail = result.detail();
        return new WorkManagerialResultResponse(result.workId(), result.contractId(), result.serviceId(), result.currency(),
                result.from(), result.to(), result.calculatedAt(), ResultViewResponse.from(detail.projected()),
                ResultViewResponse.from(detail.recordedCash()), LaborCostCoverage.NO_RECONCILED_SOURCE,
                LaborResponse.from(detail.labor()), detail.children().stream().map(ResultDetailResponse::from).toList());
    }

    public record WorkManagerialResultResponse(UUID workId, UUID contractId, UUID serviceId, CurrencyCode currency,
                                               LocalDate from, LocalDate to, Instant calculatedAt,
                                               ResultViewResponse projected, ResultViewResponse recordedCash,
                                               LaborCostCoverage effectiveLaborCostCoverage, LaborResponse labor,
                                               List<ResultDetailResponse> children) { }

    public enum LaborCostCoverage { NO_RECONCILED_SOURCE }

    public record ResultDetailResponse(UUID contractId, @Schema(types = {"string", "null"}, format = "uuid") UUID serviceId,
                                       ResultViewResponse projected, ResultViewResponse recordedCash, LaborResponse labor,
                                       @ArraySchema(schema = @Schema(ref = "#/components/schemas/ResultDetailResponse"))
                                       List<ResultDetailResponse> children) {
        static ResultDetailResponse from(Detail detail) {
            return new ResultDetailResponse(detail.contractId(), detail.serviceId(), ResultViewResponse.from(detail.projected()),
                    ResultViewResponse.from(detail.recordedCash()), LaborResponse.from(detail.labor()),
                    detail.children().stream().map(ResultDetailResponse::from).toList());
        }
    }

    public record LaborResponse(TimeCoverage timeCoverage,
                                @Schema(types = {"integer", "null"}, format = "int64") Long personMinutes,
                                @Schema(types = {"integer", "null"}, format = "int64") Long directPersonMinutes,
                                EstimateCoverage estimateCoverage,
                                @Schema(types = {"string", "null"}, example = "60.00") String referenceHourlyRate,
                                @Schema(types = {"string", "null"}, example = "210.00") String estimatedCost,
                                @Schema(types = {"string", "null"}, example = "60.00") String directEstimatedCost) {
        static LaborResponse from(Labor labor) {
            return new LaborResponse(labor.timeCoverage(), labor.personMinutes(), labor.directPersonMinutes(),
                    labor.estimateCoverage(), money(labor.referenceHourlyRate()), money(labor.estimatedCost()),
                    money(labor.directEstimatedCost()));
        }
    }

    public record ResultViewResponse(ReadWorkManagerialResultUseCase.Coverage coverage,
                                     List<ReadWorkManagerialResultUseCase.CoverageReason> reasons,
                                     @Schema(types = {"boolean", "null"}, description = "Whether the permitted scope and date range have result facts")
                                     Boolean hasFacts,
                                     @Schema(types = {"string", "null"}) String withheldTax,
                                     @Schema(types = {"string", "null"}) String informationalTax,
                                     String income, String expense, String tax, String attributedResult,
                                     String result, String margin, String directIncome, String directExpense, String directTax) {
        static ResultViewResponse from(View view) {
            return new ResultViewResponse(view.coverage(), view.reasons(), view.hasFacts(),
                    money(view.withheldTax()), money(view.informationalTax()), money(view.income()), money(view.expense()),
                    money(view.tax()), money(view.attributedResult()), money(view.result()), money(view.margin()),
                    money(view.directIncome()), money(view.directExpense()), money(view.directTax()));
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }
}
