package com.renovar.canteiro.io.employees.domain;

public interface AsoAttachmentScanner {
    Verdict scan(byte[] content);

    enum Verdict {
        CLEAN, DETECTED, INCONCLUSIVE
    }
}
