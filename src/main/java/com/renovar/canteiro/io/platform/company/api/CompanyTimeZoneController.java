package com.renovar.canteiro.io.platform.company.api;

import com.renovar.canteiro.io.platform.company.application.CompanyTimeZoneService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/time-zone")
@Tag(name = "Company")
public class CompanyTimeZoneController {

    private final CompanyTimeZoneService companyTimeZoneService;

    public record TimeZoneRequest(String timeZone) { }

    public record TimeZoneResponse(String timeZone, LocalDate today) {
        static TimeZoneResponse of(CompanyTimeZoneService.CompanyTimeZone value) {
            return new TimeZoneResponse(value.timeZone(), value.today());
        }
    }

    @GetMapping
    @Operation(summary = "Fuso horário da empresa e a data de hoje nesse fuso")
    public TimeZoneResponse current() {
        return TimeZoneResponse.of(companyTimeZoneService.current());
    }

    @PutMapping
    @Operation(summary = "Altera o fuso horário da empresa (exige COMPANY.UPDATE_DIRECT)")
    public TimeZoneResponse change(@RequestBody TimeZoneRequest request) {
        return TimeZoneResponse.of(companyTimeZoneService.change(request == null ? null : request.timeZone()));
    }
}
