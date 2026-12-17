package com.energino.calorie;

import android.app.Activity;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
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
    WebView webView;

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

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF1D7A3A);
        getWindow().setNavigationBarColor(0xFFFFFFFF);
        try { openDbs(); } catch (Exception e) { throw new RuntimeException(e); }
        WebView w = new WebView(this); webView = w;
        w.setWebChromeClient(new android.webkit.WebChromeClient());
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        w.addJavascriptInterface(new Bridge(), "Bridge");
        setContentView(w);
        w.loadUrl("file:///android_asset/app.html");
    }

    @Override public void onBackPressed() {
        webView.evaluateJavascript("goBack()", v -> { if (!"true".equals(v)) finish(); });
    }
    void openDbs() throws Exception {
        File cat = new File(getFilesDir(), "catalog.db");
        File ver = new File(getFilesDir(), "catalog.version");
        String curVer = "";
        if (ver.exists()) curVer = new String(java.nio.file.Files.readAllBytes(ver.toPath())).trim();
        if (!cat.exists() || cat.length() < 1000000 || !"3".equals(curVer)) {
            File tmp = new File(getFilesDir(), "catalog_new.db");
            InputStream in = new GZIPInputStream(getAssets().open("catalog.db.gz"));
            OutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close(); in.close();
            if (cat.exists() && cat.length() > 1000000) {
                try {
                    SQLiteDatabase nd = SQLiteDatabase.openDatabase(tmp.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
                    nd.execSQL("ATTACH DATABASE '" + cat.getPath() + "' AS old");
                    nd.execSQL("INSERT INTO foods(source,source_id,barcode,name,brand,generic_name,category,countries,serving_g,kcal_100g,protein_100g,carbs_100g,fat_100g,sugars_100g,fiber_100g,salt_100g,quality,popularity,search_text,norm_name,norm_brand) SELECT source,source_id,barcode,name,brand,generic_name,category,countries,serving_g,kcal_100g,protein_100g,carbs_100g,fat_100g,sugars_100g,fiber_100g,salt_100g,quality,popularity,search_text,norm_name,norm_brand FROM old.foods WHERE source='personal' AND norm_name NOT IN (SELECT norm_name FROM foods WHERE source='personal')");
                    nd.execSQL("INSERT INTO foods_fts(foods_fts) VALUES('rebuild')");
                    nd.execSQL("DETACH old"); nd.close();
                } catch (Exception ignored) {}
            }
            if (cat.exists()) cat.delete();
            tmp.renameTo(cat);
            java.nio.file.Files.write(ver.toPath(), "3".getBytes());
        }
        catalog = SQLiteDatabase.openDatabase(cat.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
        diary = SQLiteDatabase.openOrCreateDatabase(new File(getFilesDir(), "diary.db"), null);
        diary.execSQL("CREATE TABLE IF NOT EXISTS entries(id INTEGER PRIMARY KEY,date TEXT,meal TEXT,name TEXT,brand TEXT,grams REAL,kcal REAL,protein REAL,carbs REAL,fat REAL,source TEXT)");
        diary.execSQL("CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY,v TEXT)");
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
        if ("openfoodfacts_it".equals(r.optString("source"))) s += 120;
        s += r.optDouble("quality") * 0.8;
        s += Math.min(60, Math.log10(r.optDouble("popularity") + 1) * 18);
        return s;
    }

    JSONArray search(String q) throws Exception {
        List<String> toks = tokens(q);
        JSONArray out = new JSONArray();
        if (toks.isEmpty()) return out;
        List<String> groups = new ArrayList<>();
        for (String tok : toks) {
            List<String> vars = new ArrayList<>(); vars.add(tok);
            if (SYN.containsKey(tok)) vars.addAll(Arrays.asList(SYN.get(tok)));
            StringBuilder g = new StringBuilder("(");
            for (int i = 0; i < vars.size(); i++) {
                if (i > 0) g.append(" OR ");
                g.append('"').append(vars.get(i)).append("\"*");
            }
            groups.add(g.append(")").toString());
        }
        String fq = String.join(" AND ", groups);
        Map<Long,JSONObject> found = new LinkedHashMap<>();
        try { Cursor pc = catalog.rawQuery("SELECT * FROM foods WHERE source='personal'", null);
            while (pc.moveToNext()) { JSONObject o=rowJson(pc); found.put(o.getLong("id"), o); } pc.close();
        } catch (Exception ignored) {}
        collect(found, fq);
        if (found.size() < 8) {
            List<String> vars = new ArrayList<>();
            for (String tok : toks) {
                vars.add('"' + tok + "\"*");
                if (SYN.containsKey(tok)) for (String v : SYN.get(tok)) vars.add('"' + v + "\"*");
            }
            collect(found, String.join(" OR ", vars));
        }
        String qn = norm(q);
        List<JSONObject> ranked = new ArrayList<>(found.values());
        for (JSONObject r : ranked) r.put("_score", score(r, qn, toks));
        ranked.sort((a, b) -> Double.compare(b.optDouble("_score"), a.optDouble("_score")));
        Set<String> seen = new HashSet<>();
        for (JSONObject r : ranked) {
            String key = r.optString("norm_name") + "|" + r.optString("norm_brand") + "|" + Math.round(r.optDouble("kcal_100g"));
            if (!seen.add(key)) continue;
            out.put(r);
            if (out.length() >= 25) break;
        }
        return out;
    }

    void collect(Map<Long,JSONObject> found, String fq) throws Exception {
        try {
            Cursor c = catalog.rawQuery(
                "SELECT f.* FROM foods_fts JOIN foods f ON f.id=foods_fts.rowid WHERE foods_fts MATCH ? LIMIT 200",
                new String[]{fq});
            while (c.moveToNext()) {
                JSONObject o = rowJson(c);
                found.putIfAbsent(o.getLong("id"), o);
            }
            c.close();
        } catch (Exception e) {
            // Fallback if the device SQLite lacks FTS5: LIKE over normalized text.
            String[] terms = fq.replaceAll("[\"()*]", " ").replaceAll("\\b(AND|OR)\\b", " ")
                .trim().split("\\s+");
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            for (String t : terms) {
                if (t.length() < 2) continue;
                if (where.length() > 0) where.append(" AND ");
                where.append("(norm_name LIKE ? OR norm_brand LIKE ? OR search_text LIKE ?)");
                args.add("%" + t + "%"); args.add("%" + t + "%"); args.add("%" + t + "%");
            }
            if (where.length() == 0) return;
            Cursor c = catalog.rawQuery("SELECT * FROM foods WHERE " + where + " LIMIT 200",
                args.toArray(new String[0]));
            while (c.moveToNext()) {
                JSONObject o = rowJson(c);
                found.putIfAbsent(o.getLong("id"), o);
            }
            c.close();
        }
    }

    public class Bridge {
        @JavascriptInterface
        public String call(String method, String url, String body) {
            try { return dispatch(method, url, new JSONObject(body)); }
            catch (Exception e) { return "{\"error\":\"" + e.getMessage() + "\"}"; }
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
            long id = diary.insert("entries", null, v);
            return new JSONObject().put("id", id).toString();
        }
        if (path.equals("/api/diary") && method.equals("DELETE")) {
            diary.delete("entries", "id=?", new String[]{param(url, "id")});
            return "{\"ok\":true}";
        }
        if (path.equals("/api/goal")) {
            ContentValues v = new ContentValues();
            v.put("k", "goal"); v.put("v", String.valueOf(d.getDouble("goal")));
            diary.insertWithOnConflict("settings", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            return "{\"ok\":true}";
        }
        if (path.equals("/api/history")) {
            JSONArray arr = new JSONArray();
            Cursor c = diary.rawQuery("SELECT date,SUM(kcal) kcal FROM entries GROUP BY date ORDER BY date DESC LIMIT 365", null);
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            return arr.toString();
        }
        if (path.equals("/api/personal") && method.equals("GET")) {
            JSONArray arr = new JSONArray();
            Cursor c = catalog.rawQuery("SELECT * FROM foods WHERE source='personal' ORDER BY name", null);
            while (c.moveToNext()) arr.put(rowJson(c)); c.close();
            return arr.toString();
        }
        if (path.equals("/api/personal") && method.equals("POST")) {
            String name = d.getString("name").trim(), brand = d.optString("brand").trim(), alias = d.optString("alias").trim();
            ContentValues v = new ContentValues();
            String bc = d.optString("barcode");
            if (bc.isEmpty()) v.putNull("barcode"); else v.put("barcode", bc);
            v.put("name", name); v.put("brand", brand); v.put("generic_name", alias);
            v.put("serving_g", d.optDouble("serving_g", 100));
            v.put("kcal_100g", d.getDouble("kcal")); v.put("protein_100g", d.optDouble("protein"));
            v.put("carbs_100g", d.optDouble("carbs")); v.put("fat_100g", d.optDouble("fat"));
            v.put("sugars_100g", d.optDouble("sugars")); v.put("fiber_100g", d.optDouble("fiber"));
            v.put("salt_100g", d.optDouble("salt"));
            v.put("search_text", name + " " + brand + " " + alias);
            v.put("norm_name", norm(name)); v.put("norm_brand", norm(brand));
            if (!d.isNull("id") && d.optLong("id") > 0) {
                catalog.update("foods", v, "id=? AND source='personal'",
                    new String[]{String.valueOf(d.getLong("id"))});
            } else {
                v.put("source", "personal"); v.put("source_id", "editor");
                v.put("category", "Personale"); v.put("countries", "Italy");
                v.put("quality", 100); v.put("popularity", 999);
                catalog.insert("foods", null, v);
            }
            catalog.execSQL("INSERT INTO foods_fts(foods_fts) VALUES('rebuild')");
            return "{\"ok\":true}";
        }
        if (path.equals("/api/personal") && method.equals("DELETE")) {
            catalog.delete("foods", "id=? AND source='personal'", new String[]{param(url, "id")});
            catalog.execSQL("INSERT INTO foods_fts(foods_fts) VALUES('rebuild')");
            return "{\"ok\":true}";
        }
        return "{\"error\":\"not found\"}";
    }
}
