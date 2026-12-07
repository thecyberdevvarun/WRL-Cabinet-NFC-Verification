-- Migration for databases created before dbo.cabinet_nfc_card existed.
-- Run once in the application database (the one in backend/.env DB_DATABASE). Safe to re-run.
--
-- 1. Creates dbo.cabinet_nfc_card (each card UID can be verified once per area).
-- 2. Backfills it from existing records: for each (UID, area) the FIRST verification keeps the card.
-- 3. Lists existing duplicates (the later records) so they can be reviewed. They are not deleted.

IF OBJECT_ID('dbo.cabinet_nfc_card', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.cabinet_nfc_card (
        id BIGINT IDENTITY(1,1) PRIMARY KEY,
        verification_id BIGINT NOT NULL
            CONSTRAINT FK_cabinet_nfc_card_verification
            REFERENCES dbo.cabinet_nfc_verification (id),
        area VARCHAR(20) NOT NULL,
        card_position VARCHAR(5) NOT NULL,
        uid VARCHAR(50) NOT NULL,

        CONSTRAINT CK_cabinet_nfc_card_position
            CHECK (card_position IN ('INNER', 'OUTER')),
        CONSTRAINT UQ_cabinet_nfc_card_uid_area
            UNIQUE (uid, area)
    );

    CREATE INDEX IX_cabinet_nfc_card_verification
    ON dbo.cabinet_nfc_card (verification_id);
END
GO

-- All UIDs already stored, one row per card use.
WITH used AS (
    SELECT id AS verification_id, area, 'INNER' AS card_position, UPPER(LTRIM(RTRIM(inner_nfc_mac))) AS uid
    FROM dbo.cabinet_nfc_verification
    WHERE NULLIF(LTRIM(RTRIM(inner_nfc_mac)), '') IS NOT NULL
    UNION ALL
    SELECT id, area, 'OUTER', UPPER(LTRIM(RTRIM(outer_nfc_mac)))
    FROM dbo.cabinet_nfc_verification
    WHERE NULLIF(LTRIM(RTRIM(outer_nfc_mac)), '') IS NOT NULL
),
ranked AS (
    SELECT *, ROW_NUMBER() OVER (PARTITION BY uid, area ORDER BY verification_id) AS rn
    FROM used
)
INSERT INTO dbo.cabinet_nfc_card (verification_id, area, card_position, uid)
SELECT r.verification_id, r.area, r.card_position, r.uid
FROM ranked r
WHERE r.rn = 1
  AND NOT EXISTS (SELECT 1 FROM dbo.cabinet_nfc_card c WHERE c.uid = r.uid AND c.area = r.area);
GO

-- Review: records whose card was already verified earlier in the same area.
WITH used AS (
    SELECT id AS verification_id, area, 'INNER' AS card_position, UPPER(LTRIM(RTRIM(inner_nfc_mac))) AS uid, created_at
    FROM dbo.cabinet_nfc_verification
    WHERE NULLIF(LTRIM(RTRIM(inner_nfc_mac)), '') IS NOT NULL
    UNION ALL
    SELECT id, area, 'OUTER', UPPER(LTRIM(RTRIM(outer_nfc_mac))), created_at
    FROM dbo.cabinet_nfc_verification
    WHERE NULLIF(LTRIM(RTRIM(outer_nfc_mac)), '') IS NOT NULL
)
SELECT u.uid, u.area, u.card_position, u.verification_id, u.created_at,
       c.verification_id AS first_verification_id
FROM used u
JOIN dbo.cabinet_nfc_card c ON c.uid = u.uid AND c.area = u.area
WHERE c.verification_id <> u.verification_id
ORDER BY u.uid, u.created_at;
GO

-- The tablet / API login needs SELECT and INSERT on both tables
-- (SELECT is required for OUTPUT INSERTED.id and for the duplicate details shown to the operator).
-- GRANT SELECT, INSERT ON dbo.cabinet_nfc_verification TO cabinet_app;
-- GRANT SELECT, INSERT ON dbo.cabinet_nfc_card TO cabinet_app;
