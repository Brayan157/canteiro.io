-- Executar explicitamente após Flyway. Processar como transação única.
BEGIN;
LOCK TABLE plan, plan_price IN SHARE ROW EXCLUSIVE MODE;
CREATE TEMP TABLE ofertas(code text, name text, seats integer, monthly numeric(19,2)) ON COMMIT DROP;
INSERT INTO ofertas VALUES
 ('INICIAL','Inicial',2,99.90),
 ('ESSENCIAL','Essencial',5,179.90),
 ('PROFISSIONAL','Profissional',10,299.90),
 ('EMPRESARIAL','Empresarial',20,449.90),
 ('ILIMITADO','Ilimitado',NULL,599.90);
-- Nunca modificar planos que o proprietário tenha cadastrado ou reajustado.
WITH novos AS (
 INSERT INTO plan(id,code,name,user_limit)
 SELECT gen_random_uuid(),code,name,seats FROM ofertas
 ON CONFLICT (code) DO NOTHING RETURNING id,code
)
INSERT INTO plan_price(id,plan_id,amount,annual_amount,valid_from)
 SELECT gen_random_uuid(),n.id,o.monthly,o.monthly*10,(now() AT TIME ZONE 'America/Sao_Paulo')::date
 FROM novos n JOIN ofertas o USING(code);
DO $$
BEGIN
 IF EXISTS (
    SELECT FROM ofertas o JOIN plan p USING(code)
    WHERE NOT p.active OR p.name<>o.name OR p.user_limit IS DISTINCT FROM o.seats
       OR NOT EXISTS (SELECT FROM plan_price pp WHERE pp.plan_id=p.id AND pp.amount=o.monthly
         AND pp.annual_amount=o.monthly*10 AND pp.valid_from<=(now() AT TIME ZONE 'America/Sao_Paulo')::date
         AND pp.valid_until IS NULL)
 ) THEN RAISE EXCEPTION 'Oferta existente divergente. Revise o catálogo antes de prosseguir.';
 END IF;
END $$;
COMMIT;
