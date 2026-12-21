package com.renovar.canteiro.io.employees.domain;

import java.time.LocalDate;

/**
 * Idade mínima: 18 anos, ou 14 para jovem aprendiz (CLT, arts. 403 e 428). A conta usa a data de início do vínculo ou
 * hoje, a que vier depois, para não barrar quem já é adulto e foi admitido mais novo. O limite de 24 anos do aprendiz
 * não é travado porque não vale para pessoa com deficiência, e esse dado não existe no cadastro.
 */
public final class EmployeeMinimumAge {

    private EmployeeMinimumAge() {
    }

    public static void require(LocalDate birthDate, EmployeeEmploymentType type, LocalDate employmentStart, LocalDate today) {
        if (birthDate == null) {
            return;
        }
        boolean apprentice = type == EmployeeEmploymentType.APPRENTICE;
        LocalDate reference = employmentStart != null && employmentStart.isAfter(today) ? employmentStart : today;
        if (birthDate.plusYears(apprentice ? 14 : 18).isAfter(reference)) {
            throw new IllegalArgumentException(apprentice
                    ? "O jovem aprendiz precisa ter pelo menos 14 anos."
                    : "O funcionário precisa ter pelo menos 18 anos. A partir dos 14, só como jovem aprendiz.");
        }
    }
}
