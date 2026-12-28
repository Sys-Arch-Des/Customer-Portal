-- Only in the disposable router_test database. No Kafka principals are created.
BEGIN;
DO $guard$
BEGIN
    IF current_database() <> 'router_test' THEN
        RAISE EXCEPTION 'Expected router_test';
    END IF;
END
$guard$;
INSERT INTO platform_registry VALUES
    ('fixture-pp','fixture','PP',true), ('fixture-cp','fixture','CP',true);
INSERT INTO partner_grant
SELECT 'platform-14','fixture-pp','pms.' || op
FROM unnest(ARRAY['rooms.search','booking.create','booking.lookup',
                  'booking.outcome.changed','payment.operation','payment.operation.result']) op;
COMMIT;
