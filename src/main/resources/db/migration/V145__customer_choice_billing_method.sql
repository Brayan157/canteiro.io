-- O pagador passa a escolher Pix, boleto ou cartão na página do gateway. As cobranças existentes não mudam.
ALTER TABLE platform_charge DROP CONSTRAINT ck_platform_charge_billing_method;
ALTER TABLE platform_charge ADD CONSTRAINT ck_platform_charge_billing_method CHECK (
    billing_method IN ('CREDIT_CARD', 'PIX', 'BANK_SLIP', 'CUSTOMER_CHOICE')
);
