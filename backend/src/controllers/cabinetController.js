
import { saveCabinetScan } from "../services/cabinetService.js";
import { normalizeNfc, normalizeCardId } from "../utils/nfc.js";

const ALLOWED_AREAS = ["FREEZER_PRE", "FREEZER_POST"];
const MAX_NFC_LENGTH = 255;

export async function createCabinetScan(req, res, next) {
  try {
    const {
      foamingBarcode,
      innerNfc,
      outerNfc,
      innerNfcMac,
      outerNfcMac,
      area,
    } = req.body;

    // Validate area
    if (!ALLOWED_AREAS.includes(area)) {
      return res.status(400).json({
        success: false,
        message: "Invalid area. Select Freezer Pre or Freezer Post.",
      });
    }

    // Foaming Barcode is scanned only in Freezer Post.
    // Freezer Pre stores it as NULL.
    let barcode = null;

    if (area === "FREEZER_POST") {
      barcode = String(foamingBarcode ?? "")
        .trim()
        .toUpperCase();

      if (!/^F4\d{13}$/.test(barcode)) {
        return res.status(400).json({
          success: false,
          message:
            "Invalid Foaming Barcode. Expected F4 followed by 13 digits.",
        });
      }
    }

    // Normalize NFC values
    const inner = normalizeNfc(innerNfc);
    const outer = normalizeNfc(outerNfc);

    if (!inner || !outer) {
      return res.status(400).json({
        success: false,
        message: "Both NFC values are required.",
      });
    }

    // Columns are VARCHAR(255); longer input would fail in SQL with a 500.
    if (inner.length > MAX_NFC_LENGTH) {
      return res.status(400).json({
        success: false,
        message: "NFC value is too long.",
      });
    }

    // Check Inner and Outer NFC matching
    if (inner !== outer) {
      return res.status(400).json({
        success: false,
        message: "Inner NFC and Outer NFC do not match.",
      });
    }

    // Normalize NFC card IDs
    const innerMac = normalizeCardId(innerNfcMac);
    const outerMac = normalizeCardId(outerNfcMac);

    if (innerMac === null || outerMac === null) {
      return res.status(400).json({
        success: false,
        message: "Invalid NFC card ID format.",
      });
    }

    // Every card has a unique UID, used to block a card being verified twice in an area.
    if (!innerMac || !outerMac) {
      return res.status(400).json({
        success: false,
        message: `${!innerMac ? "Inner" : "Outer"} NFC card ID (UID) is missing. Tap the card with the NFC reader.`,
      });
    }

    if (innerMac === outerMac) {
      return res.status(400).json({
        success: false,
        message: "Inner and Outer are the same physical card. Tap the Outer NFC card.",
      });
    }

    // Save cabinet directly without MaterialBarcode lookup
    const saved = await saveCabinetScan({
      foamingBarcode: barcode,
      innerNfc: inner,
      outerNfc: outer,
      innerMac,
      outerMac,
      area,
    });

    return res.status(201).json({
      success: true,
      message: "Cabinet saved successfully.",
      data: saved,
    });

  } catch (error) {
    next(error);
  }
}
