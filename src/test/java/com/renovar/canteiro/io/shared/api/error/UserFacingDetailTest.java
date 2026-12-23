package com.renovar.canteiro.io.shared.api.error;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UserFacingDetailTest {
    @Test
    void replacesOnlyTechnicalEnglishMessages() {
        String portuguese = "Só a última versão aceita pode ter revisão corretiva. Não há o que mudar no contrato.";
        assertEquals(portuguese, UserFacingDetail.of(HttpStatus.CONFLICT, portuguese));
        assertEquals("Registro não encontrado.", UserFacingDetail.of(HttpStatus.NOT_FOUND, "Work was not found"));
        assertEquals("Confira os dados informados e tente de novo.",
                UserFacingDetail.of(HttpStatus.BAD_REQUEST, "Measurement discount type is required"));
    }
}
