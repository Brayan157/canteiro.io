ALTER TABLE platform_charge_notice DROP CONSTRAINT ck_platform_charge_notice_type;
ALTER TABLE platform_charge_notice ADD CONSTRAINT ck_platform_charge_notice_type CHECK (
    notice_type IN ('FIVE_DAYS_BEFORE', 'TOMORROW', 'DUE_DATE', 'READ_ONLY', 'DELINQUENT',
                    'BLOCK_TOMORROW', 'BLOCKED', 'PAYMENT_CONFIRMED')
);
