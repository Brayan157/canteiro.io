-- Segunda etapa dos avisos: aprovação pendente, prazo da obra, medição a cobrar e cobrança sem nota.
ALTER TABLE user_notice
    DROP CONSTRAINT user_notice_kind_check,
    ADD CONSTRAINT user_notice_kind_check CHECK (kind IN ('PROBATION_END', 'FIXED_TERM_END', 'VACATION_START',
        'VACATION_RETURN', 'ASO_EXPIRY', 'EXAM_EXPIRY', 'TRAINING_EXPIRY', 'PAYABLE_DUE', 'RECEIVABLE_OVERDUE',
        'APPROVAL_PENDING', 'WORK_COMPLETION', 'MEASUREMENT_UNBILLED', 'INVOICE_MISSING'));

ALTER TABLE user_notice_preference
    DROP CONSTRAINT user_notice_preference_topic_check,
    ADD CONSTRAINT user_notice_preference_topic_check CHECK (topic IN ('CONTRACT_END', 'VACATION', 'HEALTH', 'TRAINING',
        'PAYABLE', 'RECEIVABLE', 'APPROVAL', 'WORK', 'MEASUREMENT_BILLING', 'INVOICE'));
