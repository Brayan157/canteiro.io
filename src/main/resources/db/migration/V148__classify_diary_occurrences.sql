-- Causa, responsabilidade e impacto são informados por quem preenche; não representam atraso oficial do cronograma.
ALTER TABLE work_diary_occurrence
    ADD COLUMN cause VARCHAR(20),
    ADD COLUMN responsibility VARCHAR(20),
    ADD COLUMN impact_days NUMERIC(4, 1),
    ADD CONSTRAINT ck_diary_occurrence_cause CHECK (cause IN ('RAIN', 'CLIENT_RELEASE', 'MATERIAL_SHORTAGE', 'DESIGN',
        'CREW_SHORTAGE', 'EQUIPMENT', 'OTHER')),
    ADD CONSTRAINT ck_diary_occurrence_responsibility CHECK (responsibility IN ('CLIENT', 'COMPANY', 'THIRD_PARTY', 'NONE',
        'UNDETERMINED')),
    ADD CONSTRAINT ck_diary_occurrence_impact CHECK (impact_days BETWEEN 0 AND 999 AND impact_days * 2 = trunc(impact_days * 2));

-- Horário informado pelo aparelho em registros feitos sem internet. A data oficial continua a do servidor.
ALTER TABLE work_diary_revision ADD COLUMN device_recorded_at TIMESTAMPTZ;
ALTER TABLE work_diary_photo ADD COLUMN device_captured_at TIMESTAMPTZ;
