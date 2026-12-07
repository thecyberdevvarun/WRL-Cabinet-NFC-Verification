
package com.factory.cabinetvalidation;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.os.Bundle;
import android.text.InputType;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String PREFS = "cabinet_prefs";
    private static final String APP_HOST = "appassets.local";
    private static final String START_URL =
            "https://" + APP_HOST + "/index.html";

    private static final Pattern SERIAL = Pattern.compile("\\d{20}");
    private static final Pattern BARCODE = Pattern.compile("^F4\\d{13}$");

    private static final Pattern CARD_ID =
            Pattern.compile("^[0-9A-F]{2}(?::[0-9A-F]{2})*$");

    private static final Pattern NFC_PAYLOAD =
            Pattern.compile("^(?:[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2})*;)?(\\d{20})$");

    private final ExecutorService executor =
            Executors.newSingleThreadExecutor();

    private WebView webView;
    private NfcAdapter nfcAdapter;
    private boolean resumed; // touched only on the UI thread
    private volatile boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        );

        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();

        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setBuiltInZoomControls(false);
        settings.setSupportZoom(false);

        webView.addJavascriptInterface(
                new Bridge(),
                "AndroidNfc"
        );

        webView.setWebViewClient(new WebViewClient() {

            @Override
            public WebResourceResponse shouldInterceptRequest(
                    WebView view,
                    WebResourceRequest request
            ) {

                Uri uri = request.getUrl();

                if (!APP_HOST.equals(uri.getHost())) {
                    return null;
                }

                String path = uri.getPath();

                if (path == null || path.isEmpty() || path.equals("/")) {
                    path = "/index.html";
                }

                try {

                    InputStream in =
                            getAssets().open("www" + path);

                    return new WebResourceResponse(
                            mimeFor(path),
                            "UTF-8",
                            in
                    );

                } catch (IOException e) {

                    return new WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            404,
                            "Not Found",
                            Collections.<String, String>emptyMap(),
                            new ByteArrayInputStream(new byte[0])
                    );
                }
            }
        });

        nfcAdapter = NfcAdapter.getDefaultAdapter(this);

        webView.loadUrl(START_URL);

        if (!isConfigured()) {
            showSettings();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        enableReader();
    }

    // Must run on the UI thread while resumed. Safe to call again (e.g. after NFC is switched on
    // from the quick settings panel, which does not pause the activity).
    private void enableReader() {

        if (!resumed || nfcAdapter == null || !nfcAdapter.isEnabled()) {
            return;
        }

        try {
            nfcAdapter.enableReaderMode(
                    this,
                    this::onTag,
                    NfcAdapter.FLAG_READER_NFC_A
                            | NfcAdapter.FLAG_READER_NFC_B
                            | NfcAdapter.FLAG_READER_NFC_F
                            | NfcAdapter.FLAG_READER_NFC_V,
                    null
            );
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;

        if (nfcAdapter != null) {
            try {
                nfcAdapter.disableReaderMode(this);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;

        executor.shutdown();

        if (webView != null) {
            webView.destroy();
        }

        super.onDestroy();
    }

    // Background threads call this; results that arrive after the activity is gone are dropped.
    private void runJs(final String js) {

        runOnUiThread(() -> {
            if (!destroyed && webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private static String mimeFor(String path) {

        String p = path.toLowerCase();

        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".woff2")) return "font/woff2";
        if (p.endsWith(".woff")) return "font/woff";

        return "application/octet-stream";
    }

    // ---------- NFC ----------

    private void onTag(Tag tag) {

        String uid = toHex(tag.getId());

        String serial = null;

        Ndef ndef = Ndef.get(tag);

        if (ndef != null) {

            serial = findSerial(ndef.getCachedNdefMessage());

            if (serial == null) {

                try {
                    ndef.connect();
                    serial = findSerial(ndef.getNdefMessage());

                } catch (Exception ignored) {

                } finally {

                    try {
                        ndef.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        try {

            JSONObject json = new JSONObject();

            json.put("uid", uid);
            json.put(
                    "serial",
                    serial == null ? JSONObject.NULL : serial
            );

            final String js =
                    "window.__onNativeNfcTag && window.__onNativeNfcTag("
                            + json + ")";

            runJs(js);

        } catch (Exception ignored) {
        }
    }

    // Find the 20-digit number in the NDEF text record.
    private static String findSerial(NdefMessage message) {

        if (message == null) {
            return null;
        }

        for (NdefRecord record : message.getRecords()) {

            byte[] payload = record.getPayload();

            if (payload == null) {
                continue;
            }

            Matcher m = SERIAL.matcher(
                    new String(
                            payload,
                            StandardCharsets.ISO_8859_1
                    )
            );

            if (m.find()) {
                return m.group();
            }
        }

        return null;
    }

    private static String toHex(byte[] bytes) {

        StringBuilder sb = new StringBuilder();

        for (int i = 0; i < bytes.length; i++) {

            if (i > 0) {
                sb.append(':');
            }

            sb.append(String.format("%02X", bytes[i]));
        }

        return sb.toString();
    }

    // ---------- Database settings ----------

    private SharedPreferences prefs() {

        return getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
        );
    }

    private boolean isConfigured() {

        return !prefs().getString("db_host", "").isEmpty()
                && !prefs().getString("db_user", "").isEmpty();
    }

    private EditText addField(
            LinearLayout parent,
            String hint,
            String value,
            int inputType
    ) {

        EditText edit = new EditText(this);

        edit.setHint(hint);
        edit.setText(value);
        edit.setInputType(inputType);
        edit.setSingleLine(true);

        parent.addView(edit);

        return edit;
    }

    private void showSettings() {

        LinearLayout layout = new LinearLayout(this);

        layout.setOrientation(LinearLayout.VERTICAL);

        int pad = (int) (
                20 * getResources().getDisplayMetrics().density
        );

        layout.setPadding(pad, pad / 2, pad, 0);

        final EditText host = addField(
                layout,
                "SQL Server address (e.g. 192.168.1.50 or PC\\SQLEXPRESS)",
                prefs().getString("db_host", ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
        );

        final EditText port = addField(
                layout,
                "Port (default 1433)",
                prefs().getString("db_port", "1433"),
                InputType.TYPE_CLASS_NUMBER
        );

        final EditText name = addField(
                layout,
                "Database name",
                prefs().getString("db_name", "CabinetValidation"),
                InputType.TYPE_CLASS_TEXT
        );

        final EditText user = addField(
                layout,
                "SQL login user",
                prefs().getString("db_user", ""),
                InputType.TYPE_CLASS_TEXT
        );

        final EditText pass = addField(
                layout,
                "SQL login password",
                prefs().getString("db_pass", ""),
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD
        );

        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);

        new AlertDialog.Builder(this)
                .setTitle("Database settings")
                .setView(scroll)
                .setPositiveButton("Save & test", (dialog, which) -> {

                    prefs().edit()
                            .putString("db_host", host.getText().toString().trim())
                            .putString("db_port", port.getText().toString().trim())
                            .putString("db_name", name.getText().toString().trim())
                            .putString("db_user", user.getText().toString().trim())
                            .putString("db_pass", pass.getText().toString())
                            .apply();

                    toast("Testing database connection...");

                    executor.execute(() -> {

                        String message;

                        try (Connection ignored = openConnection()) {

                            message = "Database connected.";

                        } catch (Exception e) {

                            message = "Connection failed: "
                                    + shorten(e.getMessage());
                        }

                        toast(message);
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toast(final String message) {

        runOnUiThread(() ->
                Toast.makeText(
                        MainActivity.this,
                        message,
                        Toast.LENGTH_LONG
                ).show()
        );
    }

    private static String shorten(String text) {

        if (text == null) {
            return "unknown error";
        }

        return text.length() > 160
                ? text.substring(0, 160) + "..."
                : text;
    }

    // ---------- Database ----------

    private String jdbcUrl() {

        String host = prefs().getString("db_host", "");
        String port = prefs().getString("db_port", "1433");
        String name = prefs().getString("db_name", "CabinetValidation");

        String instance = "";

        int slash = host.indexOf('\\');

        if (slash >= 0) {

            instance = host.substring(slash + 1);
            host = host.substring(0, slash);
        }

        StringBuilder url = new StringBuilder(
                "jdbc:jtds:sqlserver://"
        ).append(host);

        if (instance.isEmpty()) {
            url.append(':').append(
                    port.isEmpty() ? "1433" : port
            );
        }

        url.append('/').append(name);

        if (!instance.isEmpty()) {
            url.append(";instance=").append(instance);
        }

        url.append(";loginTimeout=10;socketTimeout=20");

        return url.toString();
    }

    private Connection openConnection() throws Exception {

        Class.forName("net.sourceforge.jtds.jdbc.Driver");

        return DriverManager.getConnection(
                jdbcUrl(),
                prefs().getString("db_user", ""),
                prefs().getString("db_pass", "")
        );
    }

    private static String normalizeNfc(String value) {

        String text = value == null ? "" : value.trim();

        Matcher m = NFC_PAYLOAD.matcher(text);

        return m.matches() ? m.group(1) : text;
    }

    private static JSONObject result(
            boolean success,
            int status,
            String message
    ) {

        JSONObject json = new JSONObject();

        try {

            json.put("success", success);
            json.put("status", status);
            json.put("message", message);

        } catch (Exception ignored) {
        }

        return json;
    }

    // ---------- Save Cabinet ----------
    // Every physical card has a unique UID and is never reused. dbo.cabinet_nfc_card has
    // UNIQUE (uid, area), so each card can be verified once per area. The verification and
    // its two card rows are written in one transaction: all saved, or nothing.

    private static JSONObject result(
            boolean success,
            int status,
            String code,
            String message
    ) {

        JSONObject json = result(success, status, message);

        try {
            json.put("code", code);
        } catch (Exception ignored) {
        }

        return json;
    }

    private static String areaLabel(String area) {
        return area.equals("FREEZER_POST") ? "Freezer Post" : "Freezer Pre";
    }

    private static boolean isValidCardId(String id) {
        // All-zero IDs (e.g. 00:00:00:00) come from a failed read, not a real card.
        return id.length() <= 50 && CARD_ID.matcher(id).matches() && !id.matches("^00(?::00)*$");
    }

    private JSONObject doSave(String payloadJson) {

        try {

            JSONObject in = new JSONObject(payloadJson);

            String area = in.optString("area", "");

            if (!area.equals("FREEZER_PRE")
                    && !area.equals("FREEZER_POST")) {

                return result(false, 400,
                        "Invalid area. Select Freezer Pre or Freezer Post.");
            }

            String barcode = in.optString("foamingBarcode", "").trim().toUpperCase();
            String inner = normalizeNfc(in.optString("innerNfc", ""));
            String outer = normalizeNfc(in.optString("outerNfc", ""));
            String innerMac = in.optString("innerNfcMac", "").trim().toUpperCase();
            String outerMac = in.optString("outerNfcMac", "").trim().toUpperCase();

            // Barcode is scanned only in Freezer Post; Freezer Pre stores NULL.
            if (area.equals("FREEZER_POST")
                    && !BARCODE.matcher(barcode).matches()) {

                return result(false, 400,
                        "Invalid Foaming Barcode. Expected F4 followed by 13 digits.");
            }

            if (inner.isEmpty() || outer.isEmpty()) {
                return result(false, 400, "Both NFC values are required.");
            }

            if (inner.length() > 255) {
                return result(false, 400, "NFC value is too long.");
            }

            if (!inner.equals(outer)) {
                return result(false, 400, "Inner NFC and Outer NFC do not match.");
            }

            if (innerMac.isEmpty() || outerMac.isEmpty()) {

                return result(false, 400,
                        (innerMac.isEmpty() ? "Inner" : "Outer")
                                + " NFC card ID (UID) is missing. Tap the card with the NFC reader.");
            }

            if (!isValidCardId(innerMac) || !isValidCardId(outerMac)) {
                return result(false, 400, "Invalid NFC card ID format.");
            }

            if (innerMac.equals(outerMac)) {

                return result(false, 400,
                        "Inner and Outer are the same physical card. Tap the Outer NFC card.");
            }

            if (!isConfigured()) {

                return result(false, 500,
                        "Database is not set up. Tap \"Database settings\" on the first screen.");
            }

            try (Connection connection = openConnection()) {

                JSONObject used = checkMaterialBarcode(connection, innerMac, outerMac);

                if (used != null) {
                    return used;
                }

                connection.setAutoCommit(false);

                try {

                    long id;

                    try (PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO dbo.cabinet_nfc_verification "
                                    + "(foaming_barcode, inner_ncf, outer_nfc, "
                                    + "inner_nfc_mac, outer_nfc_mac, area) "
                                    + "VALUES (?, ?, ?, ?, ?, ?)",
                            Statement.RETURN_GENERATED_KEYS)) {

                        if (area.equals("FREEZER_POST")) {
                            statement.setString(1, barcode);
                        } else {
                            statement.setNull(1, Types.VARCHAR);
                        }

                        statement.setString(2, inner);
                        statement.setString(3, outer);
                        statement.setString(4, innerMac);
                        statement.setString(5, outerMac);
                        statement.setString(6, area);
                        statement.executeUpdate();

                        try (ResultSet keys = statement.getGeneratedKeys()) {

                            if (!keys.next()) {
                                throw new SQLException("No id returned for the new record.");
                            }

                            id = keys.getLong(1);
                        }
                    }

                    try (PreparedStatement cards = connection.prepareStatement(
                            "INSERT INTO dbo.cabinet_nfc_card "
                                    + "(verification_id, area, card_position, uid) "
                                    + "VALUES (?, ?, 'INNER', ?), (?, ?, 'OUTER', ?)")) {

                        cards.setLong(1, id);
                        cards.setString(2, area);
                        cards.setString(3, innerMac);
                        cards.setLong(4, id);
                        cards.setString(5, area);
                        cards.setString(6, outerMac);
                        cards.executeUpdate();
                    }

                    connection.commit();

                } catch (SQLException e) {

                    try {
                        connection.rollback();
                    } catch (SQLException ignored) {
                    }

                    // 2627 / 2601 = unique key violation (card UID + area, or barcode + area)
                    if (e.getErrorCode() == 2627 || e.getErrorCode() == 2601) {
                        connection.setAutoCommit(true);
                        return duplicateResult(connection, area, innerMac, outerMac);
                    }

                    throw e;
                }
            }

            return result(true, 201, "Cabinet saved successfully.");

        } catch (SQLException e) {

            return result(false, 500, "Database error: " + shorten(e.getMessage()));

        } catch (Exception e) {

            return result(false, 500,
                    "Cannot reach the database. Check Wi-Fi and Database settings. ("
                            + shorten(e.getMessage()) + ")");
        }
    }

    // The other application writes "<card UID>/<20-digit serial>" into MaterialBarcode.Serial2 for each
    // body after Freezer Post, so a new cabinet's cards are never there yet: a hit means the card is
    // already on another body. Keep the literal "Serial2 IS NOT NULL AND Serial2 <> N''" predicates:
    // they let SQL Server use the filtered index IX_MaterialBarcode_Serial2, and OPTION (RECOMPILE)
    // makes it seek with the actual UID (~6 page reads) instead of scanning. jTDS sends strings as
    // NVARCHAR, matching the nvarchar(100) column. Returns null when neither card is found.
    private static JSONObject checkMaterialBarcode(
            Connection connection,
            String innerMac,
            String outerMac
    ) {

        try (PreparedStatement query = connection.prepareStatement(
                "SELECT TOP 1 Serial, Serial2 FROM dbo.MaterialBarcode "
                        + "WHERE Serial2 IS NOT NULL AND Serial2 <> N'' "
                        + "AND (Serial2 LIKE ? OR Serial2 LIKE ?) "
                        + "OPTION (RECOMPILE)")) {

            query.setQueryTimeout(5);
            query.setString(1, innerMac + "/%");
            query.setString(2, outerMac + "/%");

            try (ResultSet rs = query.executeQuery()) {

                if (!rs.next()) {
                    return null;
                }

                boolean isInner = rs.getString("Serial2").toUpperCase().startsWith(innerMac + "/");

                return result(false, 409, "DUPLICATE_CARD",
                        (isInner ? "Inner" : "Outer") + " card "
                                + (isInner ? innerMac : outerMac)
                                + " is already used on body " + rs.getString("Serial")
                                + " (MaterialBarcode). Cabinet not saved.");
            }

        } catch (SQLException e) {

            return result(false, 503,
                    "Could not check the card in MaterialBarcode. Press Retry save. ("
                            + shorten(e.getMessage()) + ")");
        }
    }

    // Tells the operator which card (or barcode) was already verified, where and when.
    private static JSONObject duplicateResult(
            Connection connection,
            String area,
            String innerMac,
            String outerMac
    ) throws SQLException {

        try (PreparedStatement query = connection.prepareStatement(
                "SELECT TOP 1 c.uid, c.card_position, "
                        + "CONVERT(VARCHAR(16), v.created_at, 120) AS verified_at, "
                        + "v.foaming_barcode "
                        + "FROM dbo.cabinet_nfc_card c "
                        + "JOIN dbo.cabinet_nfc_verification v ON v.id = c.verification_id "
                        + "WHERE c.area = ? AND c.uid IN (?, ?) "
                        + "ORDER BY v.created_at")) {

            query.setString(1, area);
            query.setString(2, innerMac);
            query.setString(3, outerMac);

            try (ResultSet rs = query.executeQuery()) {

                if (rs.next()) {

                    String uid = rs.getString("uid");
                    String scannedAs = uid.equals(innerMac) ? "Inner" : "Outer";
                    String before = "INNER".equals(rs.getString("card_position")) ? "Inner" : "Outer";
                    String barcode = rs.getString("foaming_barcode");

                    return result(false, 409, "DUPLICATE_CARD",
                            scannedAs + " card " + uid + " was already verified in "
                                    + areaLabel(area) + " on " + rs.getString("verified_at")
                                    + " (as the " + before + " card"
                                    + (barcode != null ? ", barcode " + barcode : "")
                                    + "). Cabinet not saved.");
                }
            }
        }

        return result(false, 409, "DUPLICATE_BARCODE",
                "This Foaming Barcode has already been verified in "
                        + areaLabel(area) + ". Cabinet not saved.");
    }

    private void handleSave(
            final String requestId,
            final String payloadJson
    ) {

        executor.execute(() -> {

            JSONObject res = doSave(payloadJson);

            final String js =
                    "window.__onNativeSaveResult && window.__onNativeSaveResult("
                            + JSONObject.quote(requestId)
                            + ","
                            + res
                            + ")";

            runJs(js);
        });
    }

    // ---------- JavaScript bridge ----------

    private class Bridge {

        @JavascriptInterface
        public boolean isAvailable() {
            return nfcAdapter != null;
        }

        @JavascriptInterface
        public boolean isEnabled() {
            boolean enabled = nfcAdapter != null && nfcAdapter.isEnabled();
            if (enabled) {
                // NFC may have been switched on after onResume; make sure reader mode is active.
                runOnUiThread(MainActivity.this::enableReader);
            }
            return enabled;
        }

        @JavascriptInterface
        public void changeServer() {
            runOnUiThread(() -> showSettings());
        }

        @JavascriptInterface
        public void saveCabinet(
                String requestId,
                String payloadJson
        ) {
            handleSave(requestId, payloadJson);
        }
    }
}
