BEGIN;

ALTER TABLE registrations
    DROP CONSTRAINT IF EXISTS registrations_status_check;

ALTER TABLE registrations
    ADD CONSTRAINT registrations_status_check
    CHECK (status IN (
        'DRAFT',
        'PENDING_DEAN',
        'APPROVED',
        'PENDING_REGISTRAR',
        'COMPLETED'
    ));

COMMIT;
