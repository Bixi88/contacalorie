package com.energino.calorie;

import android.app.Activity;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.*;
import java.util.zip.GZIPInputStream;

public class MainActivity extends Activity {
    SQLiteDatabase catalog, diary;
    WebView web;
    // Altezza barra di stato in px: passata alla pagina come --sat, cosi'
    // l'alone verde sale sotto l'orologio ma saluto e menu restano sotto.
    int statusBarPx = 0;
    volatile long sensorTotal = -1;
    boolean hasFts = true;
    // Da aumentare ogni volta che cambia il catalogo incluso nell'APK
    static final String CATALOG_VERSION = "5";

    static final Map<String,String[]> SYN = new HashMap<>();
    static {
        SYN.put("latte", new String[]{"milk","bevanda","drink"});
        SYN.put("bevanda", new String[]{"latte","drink"});
        SYN.put("soia", new String[]{"soy","soya"});
        SYN.put("cioccolato", new String[]{"cacao","chocolate","choc"});
        SYN.put("cacao", new String[]{"cioccolato","chocolate"});
        SYN.put("proteico", new String[]{"protein","proteica"});
        SYN.put("proteica", new String[]{"protein","proteico"});
        SYN.put("protein", new String[]{"proteico","proteica"});
        SYN.put("uovo", new String[]{"egg","eggs","uova"});
        SYN.put("uova", new String[]{"egg","eggs","uovo"});
        SYN.put("pollo", new String[]{"chicken"}); SYN.put("petto", new String[]{"breast"});
        SYN.put("riso", new String[]{"rice"}); SYN.put("formaggio", new String[]{"cheese"});
        SYN.put("pane", new String[]{"bread"}); SYN.put("tonno", new String[]{"tuna"});
        SYN.put("patate", new String[]{"potato","potatoes"}); SYN.put("patata", new String[]{"potato"});
        SYN.put("mela", new String[]{"apple"}); SYN.put("olio", new String[]{"oil"});
        SYN.put("burro", new String[]{"butter"}); SYN.put("zucchero", new String[]{"sugar"});
        SYN.put("farina", new String[]{"flour","farino"}); SYN.put("farino", new String[]{"farina"});
        SYN.put("manzo", new String[]{"beef"}); SYN.put("maiale", new String[]{"pork"});
        SYN.put("salmone", new String[]{"salmon"}); SYN.put("avena", new String[]{"oat","oats","oatmeal"});
        SYN.put("vaniglia", new String[]{"vanilla"}); SYN.put("vanilla", new String[]{"vaniglia"});
        SYN.put("salas", new String[]{"salsa"});
        SYN.put("champignos", new String[]{"champignon","champignons"});
        SYN.put("ipossea", new String[]{"iposea"});
        SYN.put("instanst", new String[]{"instant","istantanei"});
        SYN.put("instant", new String[]{"istantanei","istantaneo"});
        SYN.put("choco", new String[]{"chocolate","cioccolato","cacao"});
        SYN.put("coconut", new String[]{"cocco"}); SYN.put("cocco", new String[]{"coconut"});
    }
    static final Set<String> STOP = new HashSet<>(Arrays.asList(
        "di","de","del","della","alla","alle","al","con","e","il","lo","la","le","gli","un","una","per","in"));

    static String norm(String t) {
        if (t == null) return "";
        t = Normalizer.normalize(t, Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
        return t.toLowerCase().replaceAll("[^a-z0-9]+", " ").trim().replaceAll("\\s+", " ");
    }
    static List<String> tokens(String q) {
        List<String> out = new ArrayList<>();
        for (String t : norm(q).split(" ")) if (t.length() >= 2 && !STOP.contains(t)) out.add(t);
        return out;
    }

    // Barra di stato trasparente, contenuto disegnato sotto (edge-to-edge):
    // l'alone verde della pagina continua fino in cima senza stacco nero.
    // Icone chiare (niente LIGHT_STATUS_BAR): leggibili sul verde scuro.
    // L'altezza reale arriva dagli insets e va in CSS come --sat, che la
    // pagina usa come padding superiore: saluto/menu non finiscono sotto
    // l'orologio. In basso il root si accorcia di nav/tastiera, cosi' le
    // barre fisse restano sopra la barra di navigazione e la tastiera.
    void setupEdgeToEdge(View root) {
        Window win = getWindow();
        win.setStatusBarColor(Color.TRANSPARENT);
        win.setNavigationBarColor(Color.BLACK);
        View decor = win.getDecorView();
        int vis = decor.getSystemUiVisibility();
        vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        vis &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        if (Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false);
            decor.setSystemUiVisibility(vis);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
                statusBarPx = top;
                Features.setStatusBarPx(this, top);
                root.setPadding(0, 0, 0, Math.max(nav, ime));
                injectStatusBarInset();
                return insets;
            });
        } else {
            decor.setSystemUiVisibility(vis
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            statusBarPx = id > 0 ? getResources().getDimensionPixelSize(id)
                                 : Math.round(24 * getResources().getDisplayMetrics().density);
            Features.setStatusBarPx(this, statusBarPx);
        }
    }

    void injectStatusBarInset() {
        if (web == null || statusBarPx <= 0) return;
        float dp = statusBarPx / getResources().getDisplayMetrics().density;
        web.evaluateJavascript(
            "document.documentElement.style.setProperty('--sat','" + dp + "px')", null);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { openDbs(); } catch (Exception e) { throw new RuntimeException(e); }
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
        WebView w = new WebView(this);
        w.setBackgroundColor(0xFF000000);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        // Senza WebChromeClient alert(), confirm() e prompt() non vengono mostrati
        w.setWebChromeClient(new WebChromeClient());
        w.setFitsSystemWindows(false);
        w.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                injectStatusBarInset();
            }
        });
        w.addJavascriptInterface(new Bridge(), "Bridge");
        web = w;
        try {
            android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
            android.hardware.Sensor stepSensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_COUNTER);
            if (stepSensor != null) sm.registerListener(new android.hardware.SensorEventListener() {
                public void onSensorChanged(android.hardware.SensorEvent e) { sensorTotal = (long) e.values[0]; }
                public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}
            }, stepSensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        } catch (Exception ignored) {}
        View root = Features.buildRoot(this, w);
        root.setFitsSystemWindows(false);
        setupEdgeToEdge(root);
        setContentView(root);
        w.loadUrl("file:///android_asset/app.html");
    }

    @Override public void onBackPressed() {
        if (Features.scannerOpen) { Features.closeScanner(this); return; }
        web.evaluateJavascript("goBack()", handled -> { if (!"true".equals(handled)) finish(); });
    }

    @Override protected void onActivityResult(int req, int result, android.content.Intent data) {
        super.onActivityResult(req, result, data);
        Features.onActivityResult(this, req, result, data);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(code, perms, grants);
        Features.onPermissionResult(this, code, grants);
    }

    @Override protected void onPause() {
        super.onPause();
        if (Features.scannerOpen) Features.closeScanner(this);
    }

    void openDbs() throws Exception {
        // Tutto cio' che e' dell'utente sta in diary.db
        diary = SQLiteDatabase.openOrCreateDatabase(new File(getFilesDir(), "diary.db"), null);
        diary.execSQL("CREATE TABLE IF NOT EXISTS entries(id INTEGER PRIMARY KEY,date TEXT,meal TEXT,name TEXT,brand TEXT,grams REAL,kcal REAL,protein REAL,carbs REAL,fat REAL,source TEXT)");
        diary.execSQL("CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY,v TEXT)");
        diary.execSQL("CREATE TABLE IF NOT EXISTS personal(id INTEGER PRIMARY KEY,barcode TEXT,name TEXT NOT NULL,brand TEXT,generic_name TEXT,serving_g REAL,kcal_100g REAL NOT NULL,protein_100g REAL NOT NULL,carbs_100g REAL NOT NULL,fat_100g REAL NOT NULL,sugars_100g REAL,fiber_100g REAL,salt_100g REAL)");
        diary.execSQL("CREATE TABLE IF NOT EXISTS meals(id INTEGER PRIMARY KEY, name TEXT NOT NULL)");
        diary.execSQL("CREATE TABLE IF NOT EXISTS meal_items(id INTEGER PRIMARY KEY, meal_id INTEGER, name TEXT, brand TEXT, grams REAL, kcal REAL, protein REAL, carbs REAL, fat REAL, source TEXT)");
        // Aggiornamento da una versione precedente: gli alimenti personali stanno ancora
        // nel vecchio catalog.db, vanno portati in diary.db prima di sostituirlo.
        File oldCat = new File(getFilesDir(), "catalog.db");
        if (oldCat.exists() && !personalSeeded()) {
            SQLiteDatabase old = null;
            try {
                old = SQLiteDatabase.openDatabase(oldCat.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                seedPersonal(old);
            } catch (Exception e) {
                // vecchio file illeggibile: lo si mette da parte invece di cancellarlo
                java.nio.file.Files.copy(oldCat.toPath(), new File(getFilesDir(), "catalog_vecchio.db").toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { if (old != null) old.close(); }
        }

        // Il catalogo e' sacrificabile: sola lettura, riestratto a ogni nuova versione.
        File cat = new File(getFilesDir(), "catalog.db");
        File ver = new File(getFilesDir(), "catalog.version");
        String curVer = "";
        if (ver.exists()) curVer = new String(java.nio.file.Files.readAllBytes(ver.toPath())).trim();
        if (!cat.exists() || !CATALOG_VERSION.equals(curVer)) {
            File tmp = new File(getFilesDir(), "catalog_new.db");
            try (InputStream in = new GZIPInputStream(getAssets().open("catalog.db.gz"));
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            java.nio.file.Files.move(tmp.toPath(), cat.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            java.nio.file.Files.write(ver.toPath(), CATALOG_VERSION.getBytes());
        }
        catalog = SQLiteDatabase.openDatabase(cat.getPath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            Cursor c = catalog.rawQuery("SELECT rowid FROM foods_fts WHERE foods_fts MATCH ? LIMIT 1", new String[]{"latte"});
            c.moveToFirst(); c.close();
        } catch (Exception e) { hasFts = false; }

        if (!personalSeeded()) seedPersonal(catalog);
    }

    boolean personalSeeded() {
        Cursor s = diary.rawQuery("SELECT v FROM settings WHERE k='personal_seeded'", null);
        boolean seeded = s.moveToFirst(); s.close();
        return seeded;
    }

    void seedPersonal(SQLiteDatabase from) throws Exception {
            diary.beginTransaction();
            try {
                Cursor c = from.rawQuery("SELECT barcode,name,brand,generic_name,serving_g,kcal_100g,protein_100g,carbs_100g,fat_100g,sugars_100g,fiber_100g,salt_100g FROM foods WHERE source='personal' ORDER BY id", null);
                while (c.moveToNext()) {
                    JSONObject o = rowJson(c);
                    ContentValues v = new ContentValues();
                    for (int i = 0; i < c.getColumnCount(); i++) {
                        String k = c.getColumnName(i);
                        if (c.isNull(i)) v.putNull(k);
                        else if (i < 4) v.put(k, o.getString(k));
                        else v.put(k, o.getDouble(k));
                    }
                    if (diary.insert("personal", null, v) < 0) throw new IOException("import alimenti personali fallito");
                }
                c.close();
                diary.execSQL("INSERT INTO settings(k,v) VALUES('personal_seeded','1')");
                diary.setTransactionSuccessful();
            } finally { diary.endTransaction(); }
    }

    JSONObject rowJson(Cursor c) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < c.getColumnCount(); i++) {
            String name = c.getColumnName(i);
            switch (c.getType(i)) {
                case Cursor.FIELD_TYPE_INTEGER: o.put(name, c.getLong(i)); break;
                case Cursor.FIELD_TYPE_FLOAT: o.put(name, c.getDouble(i)); break;
                case Cursor.FIELD_TYPE_NULL: o.put(name, JSONObject.NULL); break;
                default: o.put(name, c.getString(i));
            }
        }
        return o;
    }

    double score(JSONObject r, String qn, List<String> toks) throws Exception {
        String name = r.optString("norm_name"), brand = r.optString("norm_brand");
        String full = norm(r.optString("name") + " " + r.optString("brand"));
        double s = 0;
        if (name.equals(qn)) s += 1000;
        else if (name.startsWith(qn)) s += 700;
        else if (name.contains(qn)) s += 550;
        else if (full.contains(qn)) s += 450;
        Set<String> nameWords = new HashSet<>(Arrays.asList(name.split(" ")));
        Set<String> brandWords = new HashSet<>(Arrays.asList(brand.split(" ")));
        for (String tok : toks) {
            List<String> vars = new ArrayList<>(); vars.add(tok);
            if (SYN.containsKey(tok)) vars.addAll(Arrays.asList(SYN.get(tok)));
            boolean inName = false, subName = false, subBrand = false, subFull = false;
            for (String v : vars) {
                if (nameWords.contains(v)) inName = true;
                if (name.contains(v)) subName = true;
                if (brand.contains(v)) subBrand = true;
                if (full.contains(v)) subFull = true;
            }
            if (brandWords.contains(tok)) s += 220;
            else if (inName) s += 110;
            else if (subName) s += 65;
            else if (subBrand) s += 80;
            else if (subFull) s += 25;
            else s -= 180;
        }
        s -= Math.min(80, Math.max(0, name.length() - qn.length()) * 0.7);
        for (String fl : new String[]{"cacao","cioccolato","vaniglia","riso","orzo","malto","caffe","fragola","mirtillo"}) {
            boolean wanted = toks.contains(fl);
            if (!wanted) for (String t : toks)
                if (SYN.containsKey(t) && Arrays.asList(SYN.get(t)).contains(fl)) wanted = true;
            if (nameWords.contains(fl) && !wanted) s -= 45;
        }
        if ("base".equals(r.optString("source"))) s += 420;
        if ("openfoodfacts_it".equals(r.optString("source"))) s += 120;
        s += r.optDouble("quality") * 0.8;
        s += Math.min(60, Math.log10(r.optDouble("popularity") + 1) * 18);
        return s;
    }

    static List<String> variants(String tok) {
        List<String> vars = new ArrayList<>(); vars.add(tok);
        if (SYN.containsKey(tok)) vars.addAll(Arrays.asList(SYN.get(tok)));
        return vars;
    }

    JSONArray search(String q) throws Exception {
        List<String> toks = tokens(q);
        JSONArray out = new JSONArray();
        if (toks.isEmpty()) return out;
        String qn = norm(q);

        // 1) alimenti personali: sono pochi, si guardano tutti e vanno sempre in cima
        List<JSONObject> mine = new ArrayList<>();
        Cursor p = diary.rawQuery("SELECT * FROM personal", null);
        while (p.moveToNext()) {
            JSONObject o = rowJson(p);
            String hay = norm(o.optString("name") + " " + o.optString("brand") + " " + o.optString("generic_name"));
            boolean all = true;
            for (String tok : toks) {
                boolean any = false;
                for (String v : variants(tok)) if (hay.contains(v)) { any = true; break; }
                if (!any) { all = false; break; }
            }
            if (!all) continue;
            o.put("source", "personal");
            o.put("quality", 100); o.put("popularity", 999);
            o.put("norm_name", norm(o.optString("name"))); o.put("norm_brand", norm(o.optString("brand")));
            o.put("_score", score(o, qn, toks));
            mine.add(o);
        }
        p.close();
        mine.sort((a, b) -> Double.compare(b.optDouble("_score"), a.optDouble("_score")));

        // 2) catalogo
        Map<Long,JSONObject> found = new LinkedHashMap<>();
        collect(found, toks, qn, true);
        if (found.size() < 8 && toks.size() > 1) collect(found, toks, qn, false);
        List<JSONObject> ranked = new ArrayList<>(found.values());
        for (JSONObject r : ranked) r.put("_score", score(r, qn, toks));
        ranked.sort((a, b) -> Double.compare(b.optDouble("_score"), a.optDouble("_score")));

        for (JSONObject r : mine) { if (out.length() >= 25) break; out.put(r); }
        Set<String> seen = new HashSet<>();
        for (JSONObject r : ranked) {
            if (out.length() >= 25) break;
            String key = r.optString("norm_name") + "|" + r.optString("norm_brand") + "|" + Math.round(r.optDouble("kcal_100g"));
            if (seen.add(key)) out.put(r);
        }
        return out;
    }

    // all = devono esserci tutte le parole (ognuna o un suo sinonimo); altrimenti ne basta una
    void collect(Map<Long,JSONObject> found, List<String> toks, String qn, boolean all) throws Exception {
        String order = " ORDER BY (f.norm_name = ?) DESC, (f.source = 'base') DESC, (f.norm_name LIKE ?) DESC, f.popularity DESC, f.quality DESC LIMIT 300";
        List<String> args = new ArrayList<>();
        String sql;
        List<String> groups = new ArrayList<>();
        if (hasFts) {
            for (String tok : toks) {
                List<String> alts = new ArrayList<>();
                for (String v : variants(tok)) alts.add('"' + v + "\"*");
                groups.add("(" + String.join(" OR ", alts) + ")");
            }
            args.add(String.join(all ? " AND " : " OR ", groups));
            sql = "SELECT f.* FROM foods_fts JOIN foods f ON f.id=foods_fts.rowid WHERE foods_fts MATCH ? AND f.source<>'personal'" + order;
        } else {
            for (String tok : toks) {
                List<String> alts = new ArrayList<>();
                for (String v : variants(tok)) {
                    alts.add("(f.norm_name || ' ' || f.norm_brand || ' ' || f.search_text) LIKE ?");
                    args.add("%" + v + "%");
                }
                groups.add("(" + String.join(" OR ", alts) + ")");
            }
            sql = "SELECT f.* FROM foods f WHERE f.source<>'personal' AND (" + String.join(all ? " AND " : " OR ", groups) + ")" + order;
        }
        args.add(qn); args.add(qn + "%");
        Cursor c = catalog.rawQuery(sql, args.toArray(new String[0]));
        while (c.moveToNext()) {
            JSONObject o = rowJson(c);
            found.putIfAbsent(o.getLong("id"), o);
        }
        c.close();
    }


    String setting(String k, String def) {
        Cursor c = diary.rawQuery("SELECT v FROM settings WHERE k=?", new String[]{k});
        String v = c.moveToFirst() ? c.getString(0) : def; c.close(); return v;
    }
    void putSetting(String k, String v) {
        ContentValues cv = new ContentValues(); cv.put("k", k); cv.put("v", v);
        diary.insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }
    long sensorStepsToday() {
        if (sensorTotal < 0) return -1;
        String today = java.time.LocalDate.now().toString();
        if (!today.equals(setting("step_base_date", ""))) {
            // primo avvio del giorno: la base e' il totale attuale meno i passi gia' salvati
            long saved = Long.parseLong(setting("step_today", "0"));
            putSetting("step_base_date", today);
            putSetting("step_base", String.valueOf(sensorTotal - saved));
        }
        long steps = Math.max(0, sensorTotal - Long.parseLong(setting("step_base", "0")));
        putSetting("step_today", String.valueOf(steps));
        return steps;
    }
    // Passi Health Connect per una data (yyyy-MM-dd); -1 se non disponibile/permesso negato
    long healthConnectSteps(String dateStr) {
        if (android.os.Build.VERSION.SDK_INT < 34) return -1;
        try {
            if (checkSelfPermission(android.health.connect.HealthPermissions.READ_STEPS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return -1;
            android.health.connect.HealthConnectManager mgr =
                (android.health.connect.HealthConnectManager) getSystemService("healthconnect");
            if (mgr == null) return -1;
            java.time.LocalDate day = java.time.LocalDate.parse(dateStr);
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            android.health.connect.TimeInstantRangeFilter filter =
                new android.health.connect.TimeInstantRangeFilter.Builder()
                    .setStartTime(day.atStartOfDay(zone).toInstant())
                    .setEndTime(day.plusDays(1).atStartOfDay(zone).toInstant()).build();
            android.health.connect.AggregateRecordsRequest<Long> req =
                new android.health.connect.AggregateRecordsRequest.Builder<Long>(filter)
                    .addAggregationType(android.health.connect.datatypes.StepsRecord.STEPS_COUNT_TOTAL).build();
            final long[] result = {-1};
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
            mgr.aggregate(req, java.util.concurrent.Executors.newSingleThreadExecutor(),
                new android.os.OutcomeReceiver<android.health.connect.AggregateRecordsResponse<Long>,
                        android.health.connect.HealthConnectException>() {
                    public void onResult(android.health.connect.AggregateRecordsResponse<Long> r) {
                        Long v = r.get(android.health.connect.datatypes.StepsRecord.STEPS_COUNT_TOTAL);
                        result[0] = v == null ? 0 : v; latch.countDown();
                    }
                    public void onError(android.health.connect.HealthConnectException e) { latch.countDown(); }
                });
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return result[0];
        } catch (Exception e) { return -1; }
    }
    boolean stepsPermissionGranted() {
        return android.os.Build.VERSION.SDK_INT >= 34
            && checkSelfPermission(android.health.connect.HealthPermissions.READ_STEPS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    public class Bridge {
        @JavascriptInterface
        public String call(String method, String url, String body) {
            try { return dispatch(method, url, new JSONObject(body)); }
            catch (Exception e) {
                try { return new JSONObject().put("error", String.valueOf(e.getMessage())).toString(); }
                catch (Exception e2) { return "{\"error\":\"errore\"}"; }
            }
        }
    }

    String param(String url, String key) throws Exception {
        int i = url.indexOf('?'); if (i < 0) return "";
        for (String p : url.substring(i + 1).split("&")) {
            String[] kv = p.split("=", 2);
            if (kv[0].equals(key)) return URLDecoder.decode(kv.length > 1 ? kv[1] : "", "UTF-8");
        }
        return "";
    }

    String dispatch(String method, String url, JSONObject d) throws Exception {
        String path = url.split("\\?")[0];
        if (path.equals("/api/search")) return search(param(url, "q")).toString();
        if (path.equals("/api/diary") && method.equals("GET")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT * FROM entries WHERE date=? ORDER BY id", new String[]{param(url, "date")});
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            JSONObject o = new JSONObject(); o.put("entries", arr);
            Cursor g = diary.rawQuery("SELECT v FROM settings WHERE k='goal'", null);
            if (g.moveToFirst()) o.put("goal", Double.parseDouble(g.getString(0)));
            else o.put("goal", JSONObject.NULL);
            g.close(); return o.toString();
        }
        if (path.equals("/api/diary") && method.equals("POST")) {
            ContentValues v = new ContentValues();
            v.put("date", d.getString("date")); v.put("meal", d.getString("meal"));
            v.put("name", d.getString("name")); v.put("brand", d.optString("brand"));
            v.put("grams", d.getDouble("grams")); v.put("kcal", d.getDouble("kcal"));
            v.put("protein", d.getDouble("protein")); v.put("carbs", d.getDouble("carbs"));
            v.put("fat", d.getDouble("fat")); v.put("source", d.optString("source"));
            long id;
            if (!d.isNull("id") && d.optLong("id") > 0) {
                id = d.getLong("id");
                if (diary.update("entries", v, "id=?", new String[]{String.valueOf(id)}) <= 0)
                    throw new IOException("Salvataggio non riuscito");
            } else id = diary.insert("entries", null, v);
            return new JSONObject().put("id", id).toString();
        }
        if (path.equals("/api/diary") && method.equals("DELETE")) {
            diary.delete("entries", "id=?", new String[]{param(url, "id")});
            return "{\"ok\":true}";
        }
        if (path.equals("/api/goal")) {
            ContentValues v = new ContentValues();
            v.put("k", "goal"); v.put("v", String.valueOf(d.getDouble("goal")));
            double goal = d.getDouble("goal");
            if (goal < 800 || goal > 6000) throw new IllegalArgumentException("Obiettivo non valido");
            diary.insertWithOnConflict("settings", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            return "{\"ok\":true}";
        }
        if (path.equals("/api/name") && method.equals("GET")) {
            Cursor c = diary.rawQuery("SELECT v FROM settings WHERE k='display_name'", null);
            String name = c.moveToFirst() ? c.getString(0) : "Fabrizio";
            c.close();
            return new JSONObject().put("name", name).toString();
        }
        if (path.equals("/api/name")) {
            String name = d.optString("name", "").trim();
            if (name.isEmpty() || name.length() > 40)
                throw new IllegalArgumentException("Nome non valido");
            ContentValues v = new ContentValues();
            v.put("k", "display_name"); v.put("v", name);
            diary.insertWithOnConflict("settings", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            return "{\"ok\":true}";
        }

        if (path.equals("/api/settings") && method.equals("GET")) {
            JSONObject o = new JSONObject();
            o.put("weight", Double.parseDouble(setting("body_weight", "0")));
            o.put("height", Double.parseDouble(setting("body_height", "0")));
            o.put("age", Long.parseLong(setting("age", "0")));
            o.put("sex", setting("sex", ""));
            o.put("macroP", Double.parseDouble(setting("macro_p", "0")));
            o.put("macroC", Double.parseDouble(setting("macro_c", "0")));
            o.put("macroF", Double.parseDouble(setting("macro_f", "0")));
            return o.toString();
        }
        if (path.equals("/api/settings")) {
            if (d.has("weight")) {
                double w = d.optDouble("weight", 0);
                if (w < 30 || w > 300) throw new IllegalArgumentException("Peso non valido");
                putSetting("body_weight", String.valueOf(w));
            }
            if (d.has("height")) {
                double hh = d.optDouble("height", 0);
                if (hh < 100 || hh > 250) throw new IllegalArgumentException("Altezza non valida");
                putSetting("body_height", String.valueOf(hh));
            }
            if (d.has("macroP") || d.has("macroC") || d.has("macroF")) {
                double mp = d.optDouble("macroP", 0), mc = d.optDouble("macroC", 0), mf = d.optDouble("macroF", 0);
                boolean reset = mp == 0 && mc == 0 && mf == 0;
                if (!reset && !(mp > 0 && mp <= 500 && mc > 0 && mc <= 1000 && mf > 0 && mf <= 500))
                    throw new IllegalArgumentException("Obiettivo macro non valido");
                putSetting("macro_p", String.valueOf(mp));
                putSetting("macro_c", String.valueOf(mc));
                putSetting("macro_f", String.valueOf(mf));
            }
            return "{\"ok\":true}";
        }
        if (path.equals("/api/steps") && method.equals("GET")) {
            String dateStr = param(url, "date");
            long goal = Long.parseLong(setting("steps_goal", "6000"));
            long hc = healthConnectSteps(dateStr);
            JSONObject o = new JSONObject();
            o.put("goal", goal);
            o.put("permission", stepsPermissionGranted());
            o.put("weight", Double.parseDouble(setting("body_weight", "0")));
            if (hc >= 0) { o.put("steps", hc); o.put("source", "healthconnect"); }
            else if (dateStr.equals(java.time.LocalDate.now().toString())) {
                long st = sensorStepsToday();
                o.put("steps", Math.max(0, st)); o.put("source", st >= 0 ? "sensor" : "none");
            } else { o.put("steps", 0); o.put("source", "none"); }
            return o.toString();
        }
        if (path.equals("/api/steps/goal")) {
            long g = d.getLong("goal");
            if (g < 100 || g > 100000) throw new IllegalArgumentException("Obiettivo passi non valido");
            putSetting("steps_goal", String.valueOf(g));
            return "{\"ok\":true}";
        }
        if (path.equals("/api/steps/permission")) {
            runOnUiThread(() -> {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 34 && !stepsPermissionGranted())
                        requestPermissions(new String[]{android.health.connect.HealthPermissions.READ_STEPS,
                            android.Manifest.permission.ACTIVITY_RECOGNITION}, 77);
                    else if (android.os.Build.VERSION.SDK_INT >= 29)
                        requestPermissions(new String[]{android.Manifest.permission.ACTIVITY_RECOGNITION}, 77);
                } catch (Exception ignored) {}
            });
            return "{\"ok\":true}";
        }
        if (path.equals("/api/history")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT date,SUM(kcal) kcal FROM entries GROUP BY date ORDER BY date DESC LIMIT 60", null);
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            return arr.toString();
        }
        if (path.equals("/api/days")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT DISTINCT date FROM entries", null);
            while (c.moveToNext()) arr.put(c.getString(0));
            c.close();
            return arr.toString();
        }
        if (path.equals("/api/personal") && method.equals("GET")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT * FROM personal ORDER BY name", null);
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            return arr.toString();
        }
        if (path.equals("/api/personal") && method.equals("POST")) {
            ContentValues v = new ContentValues();
            String bc = d.optString("barcode").trim();
            if (bc.isEmpty()) v.putNull("barcode"); else v.put("barcode", bc);
            String name = d.getString("name").trim();
            if (name.isEmpty()) throw new IllegalArgumentException("Manca il nome");
            v.put("name", name);
            v.put("brand", d.optString("brand").trim()); v.put("generic_name", d.optString("alias").trim());
            v.put("kcal_100g", d.getDouble("kcal")); v.put("protein_100g", d.optDouble("protein", 0));
            v.put("carbs_100g", d.optDouble("carbs", 0)); v.put("fat_100g", d.optDouble("fat", 0));
            String[][] opt = {{"serving_g","serving_g"},{"sugars","sugars_100g"},{"fiber","fiber_100g"},{"salt","salt_100g"}};
            for (String[] f : opt) {
                double x = d.optDouble(f[0]);
                if (Double.isNaN(x) || Double.isInfinite(x)) v.putNull(f[1]); else v.put(f[1], x);
            }
            long res;
            if (!d.isNull("id") && d.optLong("id") > 0)
                res = diary.update("personal", v, "id=?", new String[]{String.valueOf(d.getLong("id"))});
            else res = diary.insert("personal", null, v);
            if (res <= 0) throw new IOException("Salvataggio non riuscito");
            return "{\"ok\":true}";
        }
        if (path.equals("/api/personal") && method.equals("DELETE")) {
            diary.delete("personal", "id=?", new String[]{param(url, "id")});
            return "{\"ok\":true}";
        }
        if (path.equals("/api/frequent") && method.equals("GET")) {
            JSONArray arr = new JSONArray();
            String meal = param(url, "meal");
            // "Ultima riga" = data piu' recente, a parita' di data l'id piu' alto.
            Cursor c = diary.rawQuery(
                "SELECT e.name,e.brand,e.source,a.cnt AS count,e.grams AS last_grams,e.grams AS serving_g,"
                + "e.kcal*100.0/e.grams AS kcal_100g,e.protein*100.0/e.grams AS protein_100g,"
                + "e.carbs*100.0/e.grams AS carbs_100g,e.fat*100.0/e.grams AS fat_100g"
                + " FROM (SELECT name,brand,COUNT(*) cnt,MAX(date) last_date,"
                + "(SELECT id FROM entries e2 WHERE e2.meal=? AND e2.grams>0 AND e2.name IS entries.name"
                + " AND e2.brand IS entries.brand ORDER BY e2.date DESC,e2.id DESC LIMIT 1) last_id"
                + " FROM entries WHERE meal=? AND grams>0 GROUP BY name,brand) a"
                + " JOIN entries e ON e.id=a.last_id"
                + " ORDER BY a.cnt DESC,a.last_date DESC,e.id DESC LIMIT 15",
                new String[]{meal, meal});
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            return arr.toString();
        }
        if (path.equals("/api/pasti") && method.equals("GET")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT id,name FROM meals ORDER BY id", null);
            while (c.moveToNext()) {
                JSONObject o = rowJson(c);
                JSONArray items = new JSONArray();
                Cursor it = diary.rawQuery("SELECT id,name,brand,grams,kcal,protein,carbs,fat,source FROM meal_items WHERE meal_id=? ORDER BY id",
                    new String[]{String.valueOf(o.getLong("id"))});
                while (it.moveToNext()) items.put(rowJson(it)); it.close();
                o.put("items", items);
                arr.put(o);
            }
            c.close();
            return arr.toString();
        }
        if (path.equals("/api/pasti") && method.equals("POST")) {
            String name = d.getString("name").trim();
            if (name.isEmpty()) throw new IllegalArgumentException("Manca il nome");
            JSONArray items = d.optJSONArray("items");
            if (items == null) items = new JSONArray();
            long mealId;
            diary.beginTransaction();
            try {
                ContentValues v = new ContentValues();
                v.put("name", name);
                if (!d.isNull("id") && d.optLong("id") > 0) {
                    mealId = d.getLong("id");
                    if (diary.update("meals", v, "id=?", new String[]{String.valueOf(mealId)}) <= 0)
                        throw new IOException("Salvataggio non riuscito");
                    diary.delete("meal_items", "meal_id=?", new String[]{String.valueOf(mealId)});
                } else {
                    mealId = diary.insert("meals", null, v);
                    if (mealId <= 0) throw new IOException("Salvataggio non riuscito");
                }
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    ContentValues iv = new ContentValues();
                    iv.put("meal_id", mealId);
                    iv.put("name", item.optString("name")); iv.put("brand", item.optString("brand"));
                    iv.put("grams", item.optDouble("grams", 0)); iv.put("kcal", item.optDouble("kcal", 0));
                    iv.put("protein", item.optDouble("protein", 0)); iv.put("carbs", item.optDouble("carbs", 0));
                    iv.put("fat", item.optDouble("fat", 0)); iv.put("source", item.optString("source"));
                    if (diary.insert("meal_items", null, iv) < 0)
                        throw new IOException("Salvataggio non riuscito");
                }
                diary.setTransactionSuccessful();
            } finally { diary.endTransaction(); }
            return new JSONObject().put("ok", true).put("id", mealId).toString();
        }
        if (path.equals("/api/pasti") && method.equals("DELETE")) {
            diary.beginTransaction();
            try {
                diary.delete("meal_items", "meal_id=?", new String[]{param(url, "id")});
                diary.delete("meals", "id=?", new String[]{param(url, "id")});
                diary.setTransactionSuccessful();
            } finally { diary.endTransaction(); }
            return "{\"ok\":true}";
        }

        if (path.equals("/api/onboarding") && method.equals("GET")) {
            boolean done = "1".equals(setting("onboarding_done", ""));
            String existingGoal = setting("goal", "");
            // Utenti gia' configurati prima dell'onboarding: non bloccarli.
            if (!done && !existingGoal.isEmpty()) { putSetting("onboarding_done", "1"); done = true; }
            JSONObject o = new JSONObject();
            o.put("done", done);
            o.put("name", setting("display_name", ""));
            o.put("stepsGoal", Long.parseLong(setting("steps_goal", "6000")));
            o.put("weight", Double.parseDouble(setting("body_weight", "0")));
            o.put("height", Double.parseDouble(setting("body_height", "0")));
            o.put("age", Long.parseLong(setting("age", "0")));
            o.put("sex", setting("sex", ""));
            if (!existingGoal.isEmpty()) o.put("goal", Double.parseDouble(existingGoal));
            return o.toString();
        }
        if (path.equals("/api/onboarding")) {
            String name = d.optString("name", "").trim();
            double goal = d.optDouble("goal", 0);
            long steps = d.optLong("stepsGoal", 0);
            if (name.isEmpty() || name.length() > 40) throw new IllegalArgumentException("Nome non valido");
            if (goal < 800 || goal > 6000) throw new IllegalArgumentException("Obiettivo non valido");
            if (steps < 100 || steps > 100000) throw new IllegalArgumentException("Obiettivo passi non valido");
            putSetting("display_name", name);
            putSetting("goal", String.valueOf(goal));
            putSetting("steps_goal", String.valueOf(steps));
            double weight = d.optDouble("weight", 0);
            if (weight >= 30 && weight <= 300) putSetting("body_weight", String.valueOf(weight));
            double height = d.optDouble("height", 0);
            if (height >= 100 && height <= 250) putSetting("body_height", String.valueOf(height));
            long age = d.optLong("age", 0);
            if (age >= 10 && age <= 110) putSetting("age", String.valueOf(age));
            String sex = d.optString("sex", "");
            if (sex.equals("m") || sex.equals("f")) putSetting("sex", sex);
            double activity = d.optDouble("activity", 0);
            if (activity >= 1.2 && activity <= 1.725) putSetting("activity_factor", String.valueOf(activity));
            String objective = d.optString("objective", "");
            if (objective.equals("lose") || objective.equals("maintain") || objective.equals("gain"))
                putSetting("weight_objective", objective);
            putSetting("onboarding_done", "1");
            return "{\"ok\":true}";
        }
        if (path.equals("/api/permissions") && method.equals("GET")) {
            boolean cam = checkSelfPermission(android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
            boolean ar = android.os.Build.VERSION.SDK_INT < 29
                || checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
            boolean stepsOk = ar && (android.os.Build.VERSION.SDK_INT < 34 || stepsPermissionGranted());
            return new JSONObject().put("camera", cam).put("steps", stepsOk).toString();
        }
        if (path.equals("/api/permissions")) {
            final String which = d.optString("which", "");
            runOnUiThread(() -> {
                try {
                    java.util.List<String> perms = new java.util.ArrayList<>();
                    if (!"steps".equals(which)
                            && checkSelfPermission(android.Manifest.permission.CAMERA)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        perms.add(android.Manifest.permission.CAMERA);
                    if (!"camera".equals(which)) {
                        if (android.os.Build.VERSION.SDK_INT >= 29
                                && checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED)
                            perms.add(android.Manifest.permission.ACTIVITY_RECOGNITION);
                        if (android.os.Build.VERSION.SDK_INT >= 34 && !stepsPermissionGranted())
                            perms.add(android.health.connect.HealthPermissions.READ_STEPS);
                    }
                    if (!perms.isEmpty())
                        requestPermissions(perms.toArray(new String[0]), 79);
                } catch (Exception ignored) {}
            });
            return "{\"ok\":true}";
        }
        if (path.equals("/api/barcode/scan")) return Features.startScan(this);
        if (path.equals("/api/barcode")) return Features.barcodeLookup(this, param(url, "code"));
        if (path.equals("/api/photo/start")) return Features.startPhoto(this, param(url, "source"));
        return "{\"error\":\"not found\"}";
    }
}
