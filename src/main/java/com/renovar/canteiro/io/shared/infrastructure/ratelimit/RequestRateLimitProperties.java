package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Tetos de requisições por minuto. O teto por origem é alto porque um escritório inteiro sai pelo mesmo IP.
 *
 * @param originPerMinute todas as requisições de uma origem, antes de qualquer consulta ao banco
 * @param publicWritesPer10Minutes cadastro, convite e troca de senha por origem: são públicos e disparam e-mail
 * @param userPerMinute todas as requisições de um usuário logado
 * @param userWritesPerMinute gravações de um usuário logado
 * @param userHeavyPerMinute PDF, planilha e importação de um usuário logado
 */
@Validated
@ConfigurationProperties("security.rate-limit")
public record RequestRateLimitProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("1200") @Min(1) int originPerMinute,
        @DefaultValue("20") @Min(1) int publicWritesPer10Minutes,
        @DefaultValue("600") @Min(1) int userPerMinute,
        @DefaultValue("240") @Min(1) int userWritesPerMinute,
        @DefaultValue("30") @Min(1) int userHeavyPerMinute) {
}
