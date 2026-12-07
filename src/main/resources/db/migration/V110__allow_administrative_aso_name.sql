ALTER TABLE employee_compliance_record
    DROP CONSTRAINT ck_employee_compliance_category_fields,
    ADD CONSTRAINT ck_employee_compliance_category_fields CHECK (
        (category = 'TRAINING' AND title IS NOT NULL AND exam_type IS NULL)
        OR (category = 'ASO' AND (title IS NULL OR char_length(btrim(title)) BETWEEN 1 AND 120)
            AND issuer IS NULL AND exam_type IS NOT NULL)
        OR (category = 'EXAM' AND title IS NOT NULL AND char_length(btrim(title)) BETWEEN 1 AND 120
            AND issuer IS NULL AND exam_type IS NULL)
    );
