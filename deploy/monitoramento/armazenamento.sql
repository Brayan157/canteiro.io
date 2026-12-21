-- Uso interno transversal. Referências persistidas, inclusive históricas.
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '60s';
SET LOCAL lock_timeout = '3s';

WITH arquivos AS (
    SELECT company_id, content_size AS bytes FROM public.measurement_document
    UNION ALL SELECT company_id, content_size FROM public.invoice_attachment
    UNION ALL SELECT company_id, pdf_size FROM public.payable_payment_instruction WHERE pdf_storage_key IS NOT NULL
    UNION ALL SELECT company_id, size_bytes FROM public.work_diary_photo
    UNION ALL SELECT company_id, size_bytes FROM public.employee_aso_attachment
    UNION ALL SELECT company_id, size_bytes FROM public.employee_training_certificate
    UNION ALL SELECT company_id, size_bytes FROM public.employee_occupational_exam_attachment
    UNION ALL SELECT company_id, size_bytes FROM public.contract_document
    UNION ALL SELECT company_id, size_bytes FROM public.employment_period_document
    UNION ALL SELECT company_id, size_bytes FROM public.payable_supplier_invoice
    UNION ALL SELECT company_id, content_size FROM public.receivable_settlement_attachment
    UNION ALL SELECT company_id, proof_size FROM public.platform_charge_manual_payment WHERE proof_storage_key IS NOT NULL
    UNION ALL SELECT company_id, NULL::bigint FROM public.employee WHERE photo_storage_key IS NOT NULL
    UNION ALL SELECT id, NULL::bigint FROM public.company WHERE logo IS NOT NULL
), uso AS (
    SELECT company_id, count(*) AS referencias, count(*) - count(bytes) AS sem_tamanho,
           sum(bytes) AS bytes_conhecidos
    FROM arquivos
    GROUP BY company_id
)
SELECT statement_timestamp() AT TIME ZONE 'UTC' AS coleta_utc,
       c.id AS company_id,
       coalesce(u.referencias, 0) AS referencias,
       coalesce(u.sem_tamanho, 0) AS sem_tamanho,
       coalesce(u.bytes_conhecidos, 0) AS bytes_conhecidos,
       round(coalesce(u.bytes_conhecidos, 0) / 1048576, 2) AS mib_conhecidos
FROM public.company c
LEFT JOIN uso u ON u.company_id = c.id
ORDER BY bytes_conhecidos DESC, c.id;
COMMIT;
