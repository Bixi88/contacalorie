package com.energino.calorie;

import android.Manifest;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;

// Codice a barre (Camera2 + ZXing) e foto pasto con Groq Qwen vision.
// La chiave Groq arriva dal Secret GitHub GROQ_API_KEY iniettato in build
// nell'asset generato groq.properties (mai nel repo), oppure da quella
// inserita a mano nell'app (diary.db), che ha la precedenza.
public class Features {
    static final int REQ_CAMERA_PERM = 78, REQ_PHOTO_CAMERA = 81, REQ_PHOTO_GALLERY = 82;
    static final String GROQ_URL = "https://api.groq.com/openai/v1/chat/completions";
    static final String GROQ_MODEL = "qwen/qwen3.8-27b";
    static final String PROMPT =
        "Guarda la foto di un pasto e elenca gli alimenti visibili, separando gli ingredienti composti: "
        + "ad esempio un panino al tonno va diviso in pane, tonno ed eventuali verdure o salsa; "
        + "pure' con nuggets va diviso in pure' di patate e nuggets di pollo. "
        + "Stima i grammi di ciascun alimento come servito nel piatto. "
        + "Rispondi SOLO con JSON valido, senza testo prima o dopo, in questo formato: "
        + "{\"alimenti\":[{\"nome\":\"...\",\"grammi\":123}]}. "
        + "Nomi in italiano, semplici e generici (es. \"petto di pollo\", \"riso\", \"pane\"). "
        + "Includi SEMPRE anche bevande e acqua, anche se 0 kcal: bottiglie, lattine, bicchieri, tazze. "
        + "Per le bevande stima i millilitri e mettili come grammi (es. bottiglia d'acqua da mezzo litro = nome \"acqua minerale naturale\", grammi 500). "
        + "Se non vedi alimenti ne bevande, rispondi {\"alimenti\":[]}.";

    // ---------- callback verso la pagina ----------
    static void js(MainActivity a, String fn, String argJson) {
        a.runOnUiThread(() -> {
            if (a.web != null)
                a.web.evaluateJavascript(fn + "(" + JSONObject.quote(argJson) + ")", null);
        });
    }
    static void jsObj(MainActivity a, String fn, JSONObject o) { js(a, fn, o.toString()); }
    static JSONObject errObj(String msg) {
        try { return new JSONObject().put("error", msg); }
        catch (Exception e) { return new JSONObject(); }
    }

    // ---------- chiave Groq ----------
    static String configKey = null;
    static String configKey(MainActivity a) {
        if (configKey != null) return configKey;
        configKey = "";
        try (InputStream in = a.getAssets().open("groq.properties")) {
            Properties p = new Properties(); p.load(in);
            String v = p.getProperty("GROQ_API_KEY", "");
            if (v != null) configKey = v.trim();
        } catch (Exception ignored) {}
        return configKey;
    }
    static String manualKey(MainActivity a) { return a.setting("groq_key", "").trim(); }
    static String resolveKey(MainActivity a) {
        String m = manualKey(a);
        return !m.isEmpty() ? m : configKey(a);
    }
    static String groqKeyStatus(MainActivity a) throws Exception {
        JSONObject o = new JSONObject();
        boolean manual = !manualKey(a).isEmpty(), config = !configKey(a).isEmpty();
        o.put("present", manual || config);
        o.put("manual", manual);
        o.put("source", manual ? "manuale" : config ? "app" : JSONObject.NULL);
        return o.toString();
    }
    static String saveGroqKey(MainActivity a, JSONObject d) throws Exception {
        a.putSetting("groq_key", d.optString("key", "").trim());
        return groqKeyStatus(a);
    }

    // ---------- lookup codice a barre ----------
    static String barcodeLookup(MainActivity a, String code) throws Exception {
        code = code == null ? "" : code.replaceAll("[^0-9]", "");
        List<String> variants = new ArrayList<>();
        variants.add(code);
        if (code.length() == 12) variants.add("0" + code);            // UPC-A -> EAN-13
        if (code.length() == 13 && code.startsWith("0")) variants.add(code.substring(1));
        String ph = String.join(",", java.util.Collections.nCopies(variants.size(), "?"));
        String[] args = variants.toArray(new String[0]);
        JSONObject food = null;
        Cursor p = a.diary.rawQuery("SELECT * FROM personal WHERE barcode IN (" + ph + ") LIMIT 1", args);
        if (p.moveToFirst()) { food = a.rowJson(p); food.put("source", "personal"); }
        p.close();
        if (food == null) {
            Cursor c = a.catalog.rawQuery(
                "SELECT * FROM foods WHERE barcode IN (" + ph + ") AND source<>'personal' "
                + "ORDER BY popularity DESC, quality DESC LIMIT 1", args);
            if (c.moveToFirst()) food = a.rowJson(c);
            c.close();
        }
        if (food == null) food = offLookup(a, code);
        JSONObject o = new JSONObject();
        o.put("barcode", code);
        o.put("found", food != null);
        if (food != null) o.put("food", food);
        return o.toString();
    }


    // Fallback generale: molti prodotti italiani su Open Food Facts non hanno
    // l'Italia tra i paesi di vendita, quindi mancano dal catalogo locale
    // (filtrata per paese). Se il codice non e' in locale, si chiede a OFF
    // e il risultato viene salvato tra gli alimenti personali: la volta
    // dopo e' offline. Nessun prodotto inserito a mano.
    static JSONObject offLookup(MainActivity a, String code) {
        try {
            URL u = new URL("https://world.openfoodfacts.org/api/v2/product/" + code
                + ".json?fields=product_name_it,product_name,brands,serving_quantity,nutriments");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(6000); c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", "EnerginoCalorie/1.0 (app personale)");
            if (c.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
            JSONObject root = new JSONObject(sb.toString());
            if (root.optInt("status", 0) != 1) return null;
            JSONObject pr = root.optJSONObject("product");
            if (pr == null) return null;
            String name = pr.optString("product_name_it", "").trim();
            if (name.isEmpty()) name = pr.optString("product_name", "").trim();
            JSONObject nu = pr.optJSONObject("nutriments");
            if (name.isEmpty() || nu == null) return null;
            double kcal = nu.optDouble("energy-kcal_100g", Double.NaN);
            if (Double.isNaN(kcal)) {
                double kj = nu.optDouble("energy_100g", Double.NaN);
                if (!Double.isNaN(kj)) kcal = kj / 4.184;
            }
            if (Double.isNaN(kcal)) return null;
            ContentValues v = new ContentValues();
            v.put("barcode", code);
            v.put("name", name);
            v.put("brand", pr.optString("brands", "").split(",")[0].trim());
            double serving = pr.optDouble("serving_quantity", 0);
            if (serving > 0 && serving <= 2000) v.put("serving_g", serving);
            v.put("kcal_100g", kcal);
            v.put("protein_100g", nu.optDouble("proteins_100g", 0));
            v.put("carbs_100g", nu.optDouble("carbohydrates_100g", 0));
            v.put("fat_100g", nu.optDouble("fat_100g", 0));
            v.put("sugars_100g", nu.optDouble("sugars_100g", 0));
            v.put("fiber_100g", nu.optDouble("fiber_100g", 0));
            v.put("salt_100g", nu.optDouble("salt_100g", 0));
            long id = a.diary.insert("personal", null, v);
            JSONObject food = new JSONObject();
            food.put("id", id); food.put("barcode", code); food.put("name", name);
            food.put("brand", v.getAsString("brand")); food.put("source", "personal");
            if (v.containsKey("serving_g")) food.put("serving_g", serving);
            food.put("kcal_100g", kcal);
            food.put("protein_100g", v.getAsDouble("protein_100g"));
            food.put("carbs_100g", v.getAsDouble("carbs_100g"));
            food.put("fat_100g", v.getAsDouble("fat_100g"));
            food.put("sugars_100g", v.getAsDouble("sugars_100g"));
            food.put("fiber_100g", v.getAsDouble("fiber_100g"));
            food.put("salt_100g", v.getAsDouble("salt_100g"));
            return food;
        } catch (Exception e) { return null; }
    }

    // ---------- scanner codice a barre ----------
    static FrameLayout scannerRoot;
    static TextureView texture;
    static TorchButton torchBtn;
    static EditText manualCode;
    static TextView scannerHint;
    static volatile boolean manualEditing = false;
    static int prevSoftInputMode = -1;
    static CameraDevice camera;
    static CameraCaptureSession session;
    static ImageReader reader;
    static HandlerThread bgThread;
    static Handler bg;
    static volatile boolean scannerOpen = false, decoded = false, pendingScan = false;
    static boolean torchOn = false, flashAvailable = false;
    static int sensorOrientation = 90;
    static Size previewSize = new Size(1280, 720);
    static long lastDecodeMs = 0;
    static CaptureRequest.Builder previewBuilder;
    static final MultiFormatReader zxing = new MultiFormatReader();
    static {
        Map<DecodeHintType,Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, new ArrayList<>(EnumSet.of(
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E)));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        zxing.setHints(hints);
    }

    static int dp(MainActivity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    // Icona torcia disegnata: spenta = bianca su cerchio scuro,
    // accesa = scura su cerchio verde con raggi. Niente scritta.
    static class TorchButton extends View {
        boolean on = false;
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        TorchButton(MainActivity a) {
            super(a);
            setContentDescription("Torcia spenta");
            setClickable(true); setFocusable(true);
        }
        void setOn(boolean v) {
            on = v;
            setContentDescription(v ? "Torcia accesa" : "Torcia spenta");
            invalidate();
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 2;
            bg.setColor(on ? 0xFF2EE66B : 0xAA1C1C1E);
            cv.drawCircle(cx, cy, r, bg);
            fg.setColor(on ? 0xFF10240F : Color.WHITE);
            fg.setStyle(Paint.Style.FILL);
            float u = r / 26f; // unita' di disegno
            // testa della torcia (trapezio) + corpo
            Path head = new Path();
            head.moveTo(cx - 9 * u, cy - 13 * u); head.lineTo(cx + 9 * u, cy - 13 * u);
            head.lineTo(cx + 5.5f * u, cy - 4 * u); head.lineTo(cx - 5.5f * u, cy - 4 * u);
            head.close(); cv.drawPath(head, fg);
            cv.drawRoundRect(new RectF(cx - 4.5f * u, cy - 3 * u, cx + 4.5f * u, cy + 14 * u),
                2.5f * u, 2.5f * u, fg);
            if (on) { // raggi di luce
                fg.setStrokeWidth(2.6f * u); fg.setStrokeCap(Paint.Cap.ROUND);
                cv.drawLine(cx, cy - 22 * u, cx, cy - 17 * u, fg);
                cv.drawLine(cx - 14 * u, cy - 19 * u, cx - 10.5f * u, cy - 15 * u, fg);
                cv.drawLine(cx + 14 * u, cy - 19 * u, cx + 10.5f * u, cy - 15 * u, fg);
            }
        }
    }

    // X di chiusura: stesso cerchio scuro, stessa dimensione e
    // stesso colore della torcia spenta, per coerenza estetica.
    static class CloseButton extends View {
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        CloseButton(MainActivity a) {
            super(a);
            setContentDescription("Chiudi scansione");
            setClickable(true); setFocusable(true);
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 2;
            bg.setColor(0xAA1C1C1E);
            cv.drawCircle(cx, cy, r, bg);
            fg.setColor(Color.WHITE);
            fg.setStyle(Paint.Style.STROKE);
            fg.setStrokeCap(Paint.Cap.ROUND);
            float u = r / 26f;
            fg.setStrokeWidth(3.2f * u);
            float d = 8.5f * u;
            cv.drawLine(cx - d, cy - d, cx + d, cy + d, fg);
            cv.drawLine(cx + d, cy - d, cx - d, cy + d, fg);
        }
    }

    static class FrameOverlay extends View {
        final Paint scrim = new Paint(), border = new Paint(Paint.ANTI_ALIAS_FLAG);
        FrameOverlay(MainActivity a) {
            super(a);
            scrim.setColor(0x99000000);
            border.setColor(0xFF2EE66B); border.setStyle(Paint.Style.STROKE); border.setStrokeWidth(5);
        }
        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            float fw = w * 0.84f, fh = h * 0.26f, l = (w - fw) / 2, t = (h - fh) / 2;
            cv.drawRect(0, 0, w, t, scrim); cv.drawRect(0, t + fh, w, h, scrim);
            cv.drawRect(0, t, l, t + fh, scrim); cv.drawRect(l + fw, t, w, t + fh, scrim);
            cv.drawRoundRect(new RectF(l, t, l + fw, t + fh), 28, 28, border);
            float y = t + fh / 2;
            cv.drawLine(l + 18, y, l + fw - 18, y, border);
        }
    }

    static View buildRoot(MainActivity a, View web) {
        FrameLayout root = new FrameLayout(a);
        root.setBackgroundColor(Color.BLACK);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        scannerRoot = new FrameLayout(a);
        scannerRoot.setBackgroundColor(Color.BLACK);
        scannerRoot.setVisibility(View.GONE);
        texture = new TextureView(a);
        scannerRoot.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        scannerRoot.addView(new FrameOverlay(a), new FrameLayout.LayoutParams(-1, -1));

        // Header scansione: X, titolo e torcia sulla stessa riga,
        // stessa altezza e stesso centro verticale. Il titolo ha
        // solo lo spazio tra i due pulsanti (ellissi se serve),
        // cosi' non finisce mai sotto il cerchio della torcia.
        LinearLayout scanHeader = new LinearLayout(a);
        scanHeader.setOrientation(LinearLayout.HORIZONTAL);
        scanHeader.setGravity(Gravity.CENTER_VERTICAL);
        scanHeader.setPadding(dp(a, 8), 0, dp(a, 8), 0);

        CloseButton close = new CloseButton(a);
        close.setOnClickListener(v -> closeScanner(a));
        scanHeader.addView(close, new LinearLayout.LayoutParams(dp(a, 52), dp(a, 52)));

        TextView title = new TextView(a);
        title.setText("Inquadra il codice a barre");
        title.setTextColor(Color.WHITE); title.setTextSize(19);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        title.setPadding(dp(a, 4), 0, dp(a, 8), 0);
        scanHeader.addView(title, new LinearLayout.LayoutParams(0, dp(a, 52), 1));

        torchBtn = new TorchButton(a);
        torchBtn.setOnClickListener(v -> toggleTorch(a));
        scanHeader.addView(torchBtn, new LinearLayout.LayoutParams(dp(a, 52), dp(a, 52)));

        FrameLayout.LayoutParams hp2 = new FrameLayout.LayoutParams(-1, dp(a, 64));
        hp2.gravity = Gravity.TOP;
        hp2.topMargin = dp(a, 28);
        scannerRoot.addView(scanHeader, hp2);

        scannerHint = new TextView(a);
        scannerHint.setText("Tieni il codice dentro la cornice verde");
        scannerHint.setTextColor(0xFFCCCCCC); scannerHint.setTextSize(15);
        scannerHint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-1, -2);
        hp.gravity = Gravity.BOTTOM; hp.bottomMargin = dp(a, 104);
        hp.leftMargin = dp(a, 24); hp.rightMargin = dp(a, 24);
        scannerRoot.addView(scannerHint, hp);

        // Inserimento manuale: stesso lookup della scansione
        // (catalogo locale + fallback Open Food Facts in app.html).
        LinearLayout manual = new LinearLayout(a);
        manual.setOrientation(LinearLayout.HORIZONTAL);
        manual.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(0xE61C1C1E); panelBg.setCornerRadius(dp(a, 28));
        panelBg.setStroke(Math.max(1, dp(a, 1)), 0xFF3A3A3C);
        manual.setBackground(panelBg);
        manual.setPadding(dp(a, 18), dp(a, 4), dp(a, 6), dp(a, 4));

        manualCode = new EditText(a);
        manualCode.setHint("Scrivi il codice a barre");
        manualCode.setHintTextColor(0xFF8E8E93);
        manualCode.setTextColor(Color.WHITE); manualCode.setTextSize(17);
        manualCode.setBackgroundColor(Color.TRANSPARENT);
        manualCode.setSingleLine(true);
        manualCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        manualCode.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        manualCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(14)});
        manualCode.setOnFocusChangeListener((v, has) -> manualEditing = has);
        manualCode.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE) {
                confirmManualCode(a); return true;
            }
            return false;
        });
        manual.addView(manualCode, new LinearLayout.LayoutParams(0, dp(a, 52), 1));

        Button manualBtn = new Button(a);
        manualBtn.setText("Cerca"); manualBtn.setTextColor(0xFF10240F);
        manualBtn.setTextSize(16); manualBtn.setAllCaps(false);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(0xFF2EE66B); btnBg.setCornerRadius(dp(a, 22));
        manualBtn.setBackground(btnBg);
        manualBtn.setOnClickListener(v -> confirmManualCode(a));
        manual.addView(manualBtn, new LinearLayout.LayoutParams(dp(a, 88), dp(a, 44)));

        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(-1, -2);
        mp.gravity = Gravity.BOTTOM;
        mp.leftMargin = dp(a, 16); mp.rightMargin = dp(a, 16);
        mp.bottomMargin = dp(a, 28);
        scannerRoot.addView(manual, mp);

        root.addView(scannerRoot, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    static String startScan(MainActivity a) {
        a.runOnUiThread(() -> {
            if (a.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                openScanner(a);
            else {
                pendingScan = true;
                a.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERM);
            }
        });
        return "{\"ok\":true}";
    }

    static void onPermissionResult(MainActivity a, int code, int[] grants) {
        if (code != REQ_CAMERA_PERM || !pendingScan) return;
        pendingScan = false;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) openScanner(a);
        else jsObj(a, "onBarcodeError", errObj("Permesso fotocamera negato: concedilo per usare il codice a barre"));
    }

    static void openScanner(MainActivity a) {
        decoded = false; torchOn = false; scannerOpen = true; manualEditing = false;
        if (torchBtn != null) torchBtn.setOn(false);
        if (manualCode != null) { manualCode.setText(""); manualCode.clearFocus(); }
        if (scannerHint != null) {
            scannerHint.setText("Tieni il codice dentro la cornice verde");
            scannerHint.setTextColor(0xFFCCCCCC);
        }
        // Con la tastiera aperta il pannello manuale sale sopra di essa
        // senza schiacciare il resto della schermata.
        prevSoftInputMode = a.getWindow().getAttributes().softInputMode;
        a.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        scannerRoot.setVisibility(View.VISIBLE);
        bgThread = new HandlerThread("barcode");
        bgThread.start(); bg = new Handler(bgThread.getLooper());
        if (texture.isAvailable()) openCamera(a);
        else texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { openCamera(a); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { configureTransform(a); }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
    }

    static void closeScanner(MainActivity a) {
        scannerOpen = false; manualEditing = false;
        a.runOnUiThread(() -> {
            hideKeyboard(a);
            if (prevSoftInputMode >= 0)
                a.getWindow().setSoftInputMode(prevSoftInputMode);
            if (scannerRoot != null) scannerRoot.setVisibility(View.GONE);
        });
        try { if (session != null) session.close(); } catch (Exception ignored) {}
        try { if (camera != null) camera.close(); } catch (Exception ignored) {}
        try { if (reader != null) reader.close(); } catch (Exception ignored) {}
        session = null; camera = null; reader = null; previewBuilder = null;
        if (bgThread != null) { bgThread.quitSafely(); bgThread = null; bg = null; }
    }

    static Size chooseSize(Size[] sizes, int tw, int th) {
        Size best = sizes[0]; double bestScore = Double.MAX_VALUE;
        for (Size s : sizes) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) continue;
            double score = Math.abs(s.getWidth() - tw) + Math.abs(s.getHeight() - th);
            if (score < bestScore) { bestScore = score; best = s; }
        }
        return best;
    }

    static void openCamera(MainActivity a) {
        try {
            CameraManager cm = (CameraManager) a.getSystemService(MainActivity.CAMERA_SERVICE);
            String camId = null;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) { camId = id; break; }
                if (camId == null) camId = id;
            }
            if (camId == null) throw new Exception("Nessuna fotocamera");
            CameraCharacteristics ch = cm.getCameraCharacteristics(camId);
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so == null ? 90 : so;
            Boolean flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            flashAvailable = flash != null && flash;
            a.runOnUiThread(() -> torchBtn.setVisibility(flashAvailable ? View.VISIBLE : View.GONE));
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            previewSize = chooseSize(map.getOutputSizes(SurfaceTexture.class), 1280, 720);
            Size readerSize = chooseSize(map.getOutputSizes(ImageFormat.YUV_420_888), 1280, 720);

            reader = ImageReader.newInstance(readerSize.getWidth(), readerSize.getHeight(),
                ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(r -> onFrame(a, r), bg);

            if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
            cm.openCamera(camId, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice dev) { camera = dev; startPreview(a); }
                public void onDisconnected(CameraDevice dev) { dev.close(); }
                public void onError(CameraDevice dev, int err) {
                    dev.close();
                    jsObj(a, "onBarcodeError", errObj("Fotocamera non disponibile"));
                    closeScanner(a);
                }
            }, bg);
        } catch (Exception e) {
            jsObj(a, "onBarcodeError", errObj("Fotocamera non disponibile"));
            closeScanner(a);
        }
    }

    static void startPreview(MainActivity a) {
        try {
            SurfaceTexture st = texture.getSurfaceTexture();
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            a.runOnUiThread(() -> configureTransform(a));
            Surface previewSurface = new Surface(st);
            previewBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewBuilder.addTarget(previewSurface);
            previewBuilder.addTarget(reader.getSurface());
            previewBuilder.set(CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camera.createCaptureSession(Arrays.asList(previewSurface, reader.getSurface()),
                new CameraCaptureSession.StateCallback() {
                    public void onConfigured(CameraCaptureSession s) {
                        session = s;
                        try { s.setRepeatingRequest(previewBuilder.build(), null, bg); }
                        catch (Exception ignored) {}
                    }
                    public void onConfigureFailed(CameraCaptureSession s) {
                        jsObj(a, "onBarcodeError", errObj("Fotocamera non disponibile"));
                        closeScanner(a);
                    }
                }, bg);
        } catch (Exception e) {
            jsObj(a, "onBarcodeError", errObj("Fotocamera non disponibile"));
            closeScanner(a);
        }
    }

    static void hideKeyboard(MainActivity a) {
        try {
            InputMethodManager imm =
                (InputMethodManager) a.getSystemService(MainActivity.INPUT_METHOD_SERVICE);
            View focus = a.getCurrentFocus();
            if (imm != null && focus != null)
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            if (manualCode != null) manualCode.clearFocus();
        } catch (Exception ignored) {}
    }

    // Codice scritto a mano: stessa strada di quello scansionato,
    // app.html fa lookup locale + fallback Open Food Facts.
    static void confirmManualCode(MainActivity a) {
        if (decoded || !scannerOpen || manualCode == null) return;
        String code = manualCode.getText().toString().replaceAll("[^0-9]", "");
        if (code.length() != 8 && code.length() != 12 && code.length() != 13) {
            if (scannerHint != null) {
                scannerHint.setText("Codice non valido: servono 8, 12 o 13 cifre");
                scannerHint.setTextColor(0xFFFF9F0A);
            }
            manualCode.requestFocus();
            return;
        }
        decoded = true;
        closeScanner(a);
        try { jsObj(a, "onBarcodeScanned", new JSONObject().put("code", code)); }
        catch (Exception ignored) {}
    }

    static void toggleTorch(MainActivity a) {
        if (session == null || previewBuilder == null || bg == null) return;
        torchOn = !torchOn;
        if (torchBtn != null) torchBtn.setOn(torchOn);
        previewBuilder.set(CaptureRequest.FLASH_MODE,
            torchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        try { session.setRepeatingRequest(previewBuilder.build(), null, bg); }
        catch (Exception ignored) {}
    }

    static void configureTransform(MainActivity a) {
        int vw = texture.getWidth(), vh = texture.getHeight();
        if (vw == 0 || vh == 0) return;
        int rotation = a.getWindowManager().getDefaultDisplay().getRotation();
        Matrix m = new Matrix();
        RectF viewRect = new RectF(0, 0, vw, vh);
        float cx = viewRect.centerX(), cy = viewRect.centerY();
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            RectF bufferRect = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY());
            m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
            float scale = Math.max((float) vh / previewSize.getHeight(),
                                   (float) vw / previewSize.getWidth());
            m.postScale(scale, scale, cx, cy);
            m.postRotate(90 * (rotation - 2), cx, cy);
        } else {
            // riempimento a tutto schermo con ritaglio centrale
            float scale = Math.max((float) vw / previewSize.getHeight(),
                                   (float) vh / previewSize.getWidth());
            float scaledW = previewSize.getHeight() * scale, scaledH = previewSize.getWidth() * scale;
            m.setScale(scaledW / vw, scaledH / vh, cx, cy);
        }
        texture.setTransform(m);
    }

    static void onFrame(MainActivity a, ImageReader r) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null || decoded || !scannerOpen || manualEditing) return;
            long now = System.currentTimeMillis();
            if (now - lastDecodeMs < 120) return;
            lastDecodeMs = now;
            int w = img.getWidth(), h = img.getHeight();
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rowStride = plane.getRowStride(), pixStride = plane.getPixelStride();
            byte[] data = new byte[w * h];
            byte[] row = new byte[rowStride];
            for (int y = 0; y < h; y++) {
                buf.position(y * rowStride);
                int len = Math.min(rowStride, buf.remaining());
                buf.get(row, 0, len);
                if (pixStride == 1) System.arraycopy(row, 0, data, y * w, w);
                else for (int x = 0; x < w; x++) data[y * w + x] = row[x * pixStride];
            }
            img.close(); img = null;

            // il buffer e' in orientamento sensore: in verticale va ruotato
            int rotation = a.getWindowManager().getDefaultDisplay().getRotation();
            boolean portrait = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180;
            if (portrait && (sensorOrientation == 90 || sensorOrientation == 270)) {
                byte[] rot = new byte[w * h];
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++)
                        rot[x * h + (h - 1 - y)] = data[y * w + x];
                data = rot; int tmp = w; w = h; h = tmp;
            }
            int left = (int) (w * 0.04), top = (int) (h * 0.32);
            int cw = (int) (w * 0.92), chh = (int) (h * 0.36);
            PlanarYUVLuminanceSource src =
                new PlanarYUVLuminanceSource(data, w, h, left, top, cw, chh, false);
            Result res = null;
            try {
                res = zxing.decodeWithState(new BinaryBitmap(new HybridBinarizer(src)));
            } catch (Exception ignored) {
            } finally { zxing.reset(); }
            if (res != null && res.getText() != null && !res.getText().trim().isEmpty()) {
                decoded = true;
                String code = res.getText().trim();
                closeScanner(a);
                try { jsObj(a, "onBarcodeScanned", new JSONObject().put("code", code)); }
                catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally { if (img != null) img.close(); }
    }

    // ---------- foto pasto ----------
    static File photoFile;
    static String startPhoto(MainActivity a, String source) throws Exception {
        if (resolveKey(a).isEmpty())
            throw new IllegalStateException("Manca la chiave Groq: inseriscila dal menu (tre puntini)");
        a.runOnUiThread(() -> {
            try {
                if ("gallery".equals(source)) {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("image/*");
                    a.startActivityForResult(Intent.createChooser(i, "Scegli la foto del pasto"),
                        REQ_PHOTO_GALLERY);
                } else {
                    photoFile = new File(a.getCacheDir(), "foto_pasto.jpg");
                    Uri uri = Uri.parse("content://com.energino.calorie.photos/foto_pasto.jpg");
                    Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                    i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
                    i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                             | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    a.startActivityForResult(i, REQ_PHOTO_CAMERA);
                }
            } catch (Exception e) {
                jsObj(a, "onPhotoResult", errObj("Nessuna app fotocamera/galleria disponibile"));
            }
        });
        return "{\"ok\":true}";
    }

    static void onActivityResult(MainActivity a, int req, int result, Intent data) {
        if (req != REQ_PHOTO_CAMERA && req != REQ_PHOTO_GALLERY) return;
        if (result != MainActivity.RESULT_OK) { jsObj(a, "onPhotoResult", errObj("")); return; }
        final Uri uri = req == REQ_PHOTO_GALLERY && data != null ? data.getData() : null;
        new Thread(() -> {
            try {
                Bitmap bmp = req == REQ_PHOTO_GALLERY ? decodeUri(a, uri) : decodeFile(photoFile);
                if (bmp == null) throw new Exception("Foto non leggibile");
                bmp = scaleMax(bmp, 1024);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos);
                String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                jsObj(a, "onPhotoResult", groqAnalyze(a, b64));
            } catch (Exception e) {
                jsObj(a, "onPhotoResult", errObj(e.getMessage() == null
                    ? "Analisi foto non riuscita" : e.getMessage()));
            }
        }).start();
    }

    static Bitmap decodeFile(File f) throws Exception {
        if (f == null || !f.exists() || f.length() == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, 2048);
        o.inJustDecodeBounds = false;
        Bitmap bmp = BitmapFactory.decodeFile(f.getPath(), o);
        int deg = 0;
        try {
            int ori = new ExifInterface(f.getPath())
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
        } catch (Exception ignored) {}
        return rotate(bmp, deg);
    }

    static Bitmap decodeUri(MainActivity a, Uri uri) throws Exception {
        if (uri == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, 2048);
        o.inJustDecodeBounds = false;
        Bitmap bmp;
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(in, null, o);
        }
        int deg = 0;
        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
            int ori = new ExifInterface(in)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (ori == ExifInterface.ORIENTATION_ROTATE_90) deg = 90;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_180) deg = 180;
            else if (ori == ExifInterface.ORIENTATION_ROTATE_270) deg = 270;
        } catch (Exception ignored) {}
        return rotate(bmp, deg);
    }

    static int sampleSize(int w, int h, int max) {
        int s = 1;
        while (w / (s * 2) >= max || h / (s * 2) >= max) s *= 2;
        return s;
    }
    static Bitmap rotate(Bitmap bmp, int deg) {
        if (bmp == null || deg == 0) return bmp;
        Matrix m = new Matrix(); m.postRotate(deg);
        return Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
    }
    static Bitmap scaleMax(Bitmap bmp, int max) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (Math.max(w, h) <= max) return bmp;
        float k = (float) max / Math.max(w, h);
        return Bitmap.createScaledBitmap(bmp, Math.round(w * k), Math.round(h * k), true);
    }

    // ---------- chiamata Groq ----------
    static JSONObject groqAnalyze(MainActivity a, String jpegB64) throws Exception {
        String key = resolveKey(a);
        if (key.isEmpty()) throw new Exception("Manca la chiave Groq: inseriscila dal menu (tre puntini)");
        JSONObject text = new JSONObject().put("type", "text").put("text", PROMPT);
        JSONObject image = new JSONObject().put("type", "image_url")
            .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + jpegB64));
        JSONObject msg = new JSONObject().put("role", "user")
            .put("content", new JSONArray().put(text).put(image));
        JSONObject body = new JSONObject()
            .put("model", GROQ_MODEL)
            .put("messages", new JSONArray().put(msg))
            .put("temperature", 0.2)
            .put("max_completion_tokens", 1024);

        HttpURLConnection conn = (HttpURLConnection) new URL(GROQ_URL).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000); conn.setReadTimeout(60000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + key);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
        String resp = "";
        if (in != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            resp = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            in.close();
        }
        if (status == 401 || status == 403)
            throw new Exception("Chiave Groq non valida: controllala nel menu (tre puntini)");
        if (status == 429)
            throw new Exception("Limite gratuito Groq raggiunto per ora: riprova piu' tardi");
        if (status < 200 || status >= 300)
            throw new Exception("Groq ha risposto con errore " + status + ": riprova");
        String content = new JSONObject(resp).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content", "");
        JSONArray items = parseAlimenti(content);
        if (items.length() == 0)
            throw new Exception("Non ho riconosciuto alimenti nella foto: riprova con una foto piu' chiara");
        return new JSONObject().put("items", items);
    }

    // Estrae {"alimenti":[...]} anche se attorno c'e' testo o ```json
    static JSONArray parseAlimenti(String content) throws Exception {
        String s = content == null ? "" : content;
        int start = s.indexOf('{'), end = s.lastIndexOf('}');
        if (start < 0 || end <= start) return new JSONArray();
        JSONObject o = new JSONObject(s.substring(start, end + 1));
        JSONArray raw = o.optJSONArray("alimenti");
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject it = raw.optJSONObject(i);
            if (it == null) continue;
            String nome = it.optString("nome", "").trim();
            if (nome.isEmpty()) continue;
            double g;
            Object gv = it.opt("grammi");
            if (gv instanceof Number) g = ((Number) gv).doubleValue();
            else {
                try { g = Double.parseDouble(String.valueOf(gv).replaceAll("[^0-9.,]", "").replace(",", ".")); }
                catch (Exception e) { g = 100; }
            }
            if (!(g > 0)) g = 100;
            g = Math.min(1500, Math.max(5, Math.round(g)));
            out.put(new JSONObject().put("nome", nome).put("grammi", g));
        }
        return out;
    }
}
