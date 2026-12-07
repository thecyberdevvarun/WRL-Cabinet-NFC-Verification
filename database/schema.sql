-- Run this in the database named in backend/.env (DB_DATABASE).
-- Example: USE CabinetValidation;  (create the database first if needed)

CREATE TABLE dbo.cabinet_nfc_verification (
    id BIGINT IDENTITY(1,1) PRIMARY KEY,

    -- Scanned only in FREEZER_POST. Blank (NULL) in FREEZER_PRE.
    foaming_barcode VARCHAR(15) NULL,
    inner_ncf VARCHAR(255) NOT NULL,
    outer_nfc VARCHAR(255) NOT NULL,

    -- Card hardware IDs (UID), e.g. 04:A1:B2:C3:D4:E5:F6
    inner_nfc_mac VARCHAR(50) NULL,
    outer_nfc_mac VARCHAR(50) NULL,

    area VARCHAR(20) NOT NULL,

    validation_status VARCHAR(20) NOT NULL
        DEFAULT ('MATCHED'),

    created_at DATETIME2(0) NOT NULL
        DEFAULT (SYSDATETIME()),

    -- Only two permitted areas
    CONSTRAINT CK_cabinet_area
        CHECK (area IN ('FREEZER_PRE', 'FREEZER_POST')),

    -- Barcode is required in FREEZER_POST and blank in FREEZER_PRE
    CONSTRAINT CK_cabinet_barcode_by_area
        CHECK (
            (area = 'FREEZER_POST' AND foaming_barcode IS NOT NULL)
            OR (area = 'FREEZER_PRE' AND foaming_barcode IS NULL)
        ),

    -- Only successfully matched records can be saved
    CONSTRAINT CK_cabinet_status
        CHECK (validation_status = 'MATCHED')
);
GO

-- One verification per barcode in each area (rows without a barcode are not limited)
CREATE UNIQUE INDEX UQ_cabinet_barcode_area
ON dbo.cabinet_nfc_verification (foaming_barcode, area)
WHERE foaming_barcode IS NOT NULL;
GO

-- Index for date-wise verification reports
CREATE INDEX IX_cabinet_nfc_created_at
ON dbo.cabinet_nfc_verification (created_at);
GO

-- Every physical NFC card has a unique UID and is never reused.
-- One row per card per verification; the unique key lets each card be verified once in each area
-- (so the same cabinet can pass Freezer Pre and then Freezer Post, but never repeat an area).
-- It also covers both columns at once: an Outer card can never reappear as an Inner card, and vice versa.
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
GO

CREATE INDEX IX_cabinet_nfc_card_verification
ON dbo.cabinet_nfc_card (verification_id);
GO