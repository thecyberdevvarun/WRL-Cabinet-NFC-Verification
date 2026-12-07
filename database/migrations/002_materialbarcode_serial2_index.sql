-- Index for the NFC duplicate check against dbo.MaterialBarcode.Serial2 ("<card UID>/<serial>").
-- Without it every save scans IX_MaterialBarcode_Doc_Print_Status (~387 MB, ~1.4 s CPU per lookup).
-- With it each lookup is an index seek (a few page reads, < 1 ms).
--
-- Filtered index: only the ~215K rows that have a Serial2 value (about 15-25 MB), so the other
-- application's writes are almost unaffected.
--
-- Checked on 2026-12-07 (SQL Server 2019 Standard):
--   * no procedures/functions/triggers on MaterialBarcode with QUOTED_IDENTIFIER or ANSI_NULLS OFF
--   * no triggers on MaterialBarcode
--   * all connected applications use the SET options a filtered index requires
-- Step 1 below covers SQL Agent jobs, which were not connected during that check.
--
-- Standard Edition cannot build indexes ONLINE: the build blocks writes to MaterialBarcode for
-- its duration (expected: seconds). Run at a shift change or off-shift.

-- ---------------------------------------------------------------------------
-- Step 1: SQL Agent job steps that touch MaterialBarcode.
-- T-SQL job steps run with QUOTED_IDENTIFIER OFF by default; once a filtered index exists, their
-- INSERT/UPDATE/DELETE on MaterialBarcode would fail with error 1934.
-- If rows are returned, add "SET QUOTED_IDENTIFIER ON;" at the top of each listed step first.
-- ---------------------------------------------------------------------------
SELECT j.name AS job_name, s.step_id, s.step_name, s.subsystem, s.database_name, j.enabled
FROM msdb.dbo.sysjobsteps s
JOIN msdb.dbo.sysjobs j ON j.job_id = s.job_id
WHERE s.command LIKE '%MaterialBarcode%';
GO

-- ---------------------------------------------------------------------------
-- Step 2: create the index. LOCK_TIMEOUT stops it from queuing behind (and blocking) production
-- writes if the table is busy: on error 1222, simply run it again a moment later.
-- QUOTED_IDENTIFIER / ANSI_NULLS must be ON to create a filtered index (SSMS default; use sqlcmd -I).
-- ---------------------------------------------------------------------------
SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
SET LOCK_TIMEOUT 10000;

IF NOT EXISTS (SELECT 1 FROM sys.indexes
               WHERE object_id = OBJECT_ID('dbo.MaterialBarcode') AND name = 'IX_MaterialBarcode_Serial2')
    CREATE NONCLUSTERED INDEX IX_MaterialBarcode_Serial2
    ON dbo.MaterialBarcode (Serial2)
    INCLUDE (Serial)
    WHERE Serial2 IS NOT NULL AND Serial2 <> N'';
GO

-- ---------------------------------------------------------------------------
-- Step 3: let the cabinet app login read MaterialBarcode (only the columns it needs).
-- ---------------------------------------------------------------------------
-- GRANT SELECT ON dbo.MaterialBarcode (Serial, Serial2) TO cabinet_app;

-- ---------------------------------------------------------------------------
-- Step 4: verify. Expect "logical reads" in single digits (was 49,504) and ~0 ms.
-- This is the exact query the app runs. OPTION (RECOMPILE) is required: without it SQL Server
-- may reuse a plan that scans the whole filtered index (tested: 6 reads with it, a full index read without).
-- Replace the UID with a real one from MaterialBarcode.
-- ---------------------------------------------------------------------------
SET STATISTICS IO, TIME ON;
EXEC sp_executesql
    N'SELECT TOP 1 Serial, Serial2 FROM dbo.MaterialBarcode
      WHERE Serial2 IS NOT NULL AND Serial2 <> N''''
        AND (Serial2 LIKE @innerPrefix OR Serial2 LIKE @outerPrefix)
      OPTION (RECOMPILE);',
    N'@innerPrefix nvarchar(100), @outerPrefix nvarchar(100)',
    @innerPrefix = N'04:DB:46:FA:A6:20:90/%',
    @outerPrefix = N'04:00:00:00:00:00:00/%';
SET STATISTICS IO, TIME OFF;
GO

-- Rollback (if ever needed):
-- DROP INDEX IX_MaterialBarcode_Serial2 ON dbo.MaterialBarcode;
