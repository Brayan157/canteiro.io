ALTER TABLE employee_compliance_record
    ADD COLUMN renews_record_id UUID,
    ADD CONSTRAINT uk_training_renewal_source UNIQUE (renews_record_id),
    ADD CONSTRAINT fk_training_renewal_source
        FOREIGN KEY (renews_record_id, company_id, employee_id, category)
        REFERENCES employee_compliance_record (id, company_id, employee_id, category),
    ADD CONSTRAINT ck_training_renewal_source
        CHECK (renews_record_id IS NULL OR (category = 'TRAINING' AND renews_record_id <> id));
