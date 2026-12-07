import { getPool, sql } from "../config/db.js";

const AREA_LABELS = {
  FREEZER_PRE: "Freezer Pre",
  FREEZER_POST: "Freezer Post",
};
const POSITION_LABELS = { INNER: "Inner", OUTER: "Outer" };

const httpError = (statusCode, message, extra = {}) =>
  Object.assign(new Error(message), { statusCode, ...extra });

const isUniqueViolation = (error) =>
  error?.number === 2627 || error?.number === 2601;

const MATERIAL_CHECK_TIMEOUT_MS = 5000;

// The other application writes "<card UID>/<20-digit serial>" into MaterialBarcode.Serial2 for each
// body after Freezer Post. A new cabinet's cards are never there yet, so a hit means the card is
// already on another body. The literal "Serial2 IS NOT NULL AND Serial2 <> N''" predicates must stay:
// they let SQL Server use the filtered index IX_MaterialBarcode_Serial2. OPTION (RECOMPILE) makes it
// seek with the actual UID (~6 page reads); a cached plan for an unknown LIKE pattern scans the index.
// Parameters are NVARCHAR to match the nvarchar(100) column (a type mismatch would force a scan).
async function assertCardsNotInMaterialBarcode(pool, data) {
  const request = pool
    .request()
    .input("innerPrefix", sql.NVarChar(100), `${data.innerMac}/%`)
    .input("outerPrefix", sql.NVarChar(100), `${data.outerMac}/%`);

  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    request.cancel();
  }, MATERIAL_CHECK_TIMEOUT_MS);

  let result;
  try {
    result = await request.query(`
      SELECT TOP 1 Serial, Serial2
      FROM dbo.MaterialBarcode
      WHERE Serial2 IS NOT NULL AND Serial2 <> N''
        AND (Serial2 LIKE @innerPrefix OR Serial2 LIKE @outerPrefix)
      OPTION (RECOMPILE);
    `);
  } catch (error) {
    if (timedOut) {
      throw httpError(
        503,
        "Could not check the card in MaterialBarcode in time. Press Retry save.",
        { expose: true }
      );
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }

  const hit = result.recordset[0];
  if (hit) {
    const isInner = hit.Serial2.toUpperCase().startsWith(`${data.innerMac}/`);
    const uid = isInner ? data.innerMac : data.outerMac;
    throw httpError(
      409,
      `${isInner ? "Inner" : "Outer"} card ${uid} is already used on body ${hit.Serial} (MaterialBarcode). Cabinet not saved.`,
      { code: "DUPLICATE_CARD" }
    );
  }
}

// Saves the verification and its two cards in one transaction.
// dbo.cabinet_nfc_card has UNIQUE (uid, area), so a card can be verified once per area,
// even when two devices save at the same moment.
export async function saveCabinetScan(data) {
  const pool = await getPool();
  await assertCardsNotInMaterialBarcode(pool, data);
  const transaction = new sql.Transaction(pool);
  await transaction.begin();

  try {
    const inserted = await new sql.Request(transaction)
      .input("foamingBarcode", sql.VarChar(15), data.foamingBarcode)
      .input("innerNfc", sql.VarChar(255), data.innerNfc)
      .input("outerNfc", sql.VarChar(255), data.outerNfc)
      .input("innerMac", sql.VarChar(50), data.innerMac)
      .input("outerMac", sql.VarChar(50), data.outerMac)
      .input("area", sql.VarChar(20), data.area)
      .query(`
        INSERT INTO dbo.cabinet_nfc_verification
          (foaming_barcode, inner_ncf, outer_nfc, inner_nfc_mac, outer_nfc_mac, area)
        OUTPUT INSERTED.id, INSERTED.created_at
        VALUES (@foamingBarcode, @innerNfc, @outerNfc, @innerMac, @outerMac, @area);
      `);
    const record = inserted.recordset[0];

    await new sql.Request(transaction)
      .input("id", sql.BigInt, record.id)
      .input("area", sql.VarChar(20), data.area)
      .input("innerMac", sql.VarChar(50), data.innerMac)
      .input("outerMac", sql.VarChar(50), data.outerMac)
      .query(`
        INSERT INTO dbo.cabinet_nfc_card (verification_id, area, card_position, uid)
        VALUES (@id, @area, 'INNER', @innerMac), (@id, @area, 'OUTER', @outerMac);
      `);

    await transaction.commit();
    return record;
  } catch (error) {
    await transaction.rollback().catch(() => {});
    if (isUniqueViolation(error)) throw await duplicateError(pool, data);
    throw error;
  }
}

// Builds the 409 shown to the operator: which card (or barcode) was already verified, where and when.
async function duplicateError(pool, data) {
  const area = AREA_LABELS[data.area] || data.area;

  const cards = await pool
    .request()
    .input("area", sql.VarChar(20), data.area)
    .input("innerMac", sql.VarChar(50), data.innerMac)
    .input("outerMac", sql.VarChar(50), data.outerMac)
    .query(`
      SELECT TOP 1 c.uid, c.card_position,
             CONVERT(VARCHAR(16), v.created_at, 120) AS verified_at,
             v.foaming_barcode
      FROM dbo.cabinet_nfc_card c
      JOIN dbo.cabinet_nfc_verification v ON v.id = c.verification_id
      WHERE c.area = @area AND c.uid IN (@innerMac, @outerMac)
      ORDER BY v.created_at;
    `);

  const hit = cards.recordset[0];
  if (hit) {
    const scannedAs = hit.uid === data.innerMac ? "Inner" : "Outer";
    const before = POSITION_LABELS[hit.card_position] || hit.card_position;
    const barcode = hit.foaming_barcode ? `, barcode ${hit.foaming_barcode}` : "";
    return httpError(
      409,
      `${scannedAs} card ${hit.uid} was already verified in ${area} on ${hit.verified_at} (as the ${before} card${barcode}). Cabinet not saved.`,
      { code: "DUPLICATE_CARD" }
    );
  }

  return httpError(
    409,
    `This Foaming Barcode has already been verified in ${area}. Cabinet not saved.`,
    { code: "DUPLICATE_BARCODE" }
  );
}
