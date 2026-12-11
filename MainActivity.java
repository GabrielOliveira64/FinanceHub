package com.financehub.app;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {

    private static final int REQ_EXPORT = 1;
    private static final int REQ_IMPORT = 2;

    private WebView web;
    private Db db;
    private String pendingExport;

    /* Banco local. updated_at e deleted já deixam tudo pronto para sincronizar com a nuvem. */
    static class Db extends SQLiteOpenHelper {
        Db(Activity a) {
            super(a, "financehub.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE records (collection TEXT NOT NULL, id TEXT NOT NULL, data TEXT, "
                    + "updated_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (collection, id))");
        }

        @Override
        public void onUpgrade(SQLiteDatabase d, int oldV, int newV) {
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        db = new Db(this);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setTextZoom(100);
        s.setAllowContentAccess(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return true; // o app nunca sai da própria página
            }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                web.evaluateJavascript(code, null);
            }
        });
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.app ? app.back() : false", new android.webkit.ValueCallback<String>() {
            @Override
            public void onReceiveValue(String handled) {
                if (!"true".equals(handled)) {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        js("window.app && app.pause()");
    }

    @Override
    protected void onResume() {
        super.onResume();
        js("window.app && app.resume()");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) {
            pendingExport = null;
            return;
        }
        Uri uri = data.getData();
        try {
            if (req == REQ_EXPORT && pendingExport != null) {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(pendingExport.getBytes("UTF-8"));
                out.close();
                pendingExport = null;
                js("app.toast('Arquivo salvo')");
            } else if (req == REQ_IMPORT) {
                InputStream in = getContentResolver().openInputStream(uri);
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                    if (buf.size() > 20 * 1024 * 1024) {
                        throw new Exception("arquivo grande demais");
                    }
                }
                in.close();
                js("app.restore(" + JSONObject.quote(buf.toString("UTF-8")) + ")");
            }
        } catch (Exception e) {
            js("app.toast('Não foi possível abrir o arquivo')");
        }
    }

    class Bridge {
        @JavascriptInterface
        public String load() {
            JSONArray out = new JSONArray();
            Cursor c = db.getReadableDatabase().rawQuery(
                    "SELECT collection, id, data FROM records WHERE deleted = 0 ORDER BY rowid", null);
            try {
                while (c.moveToNext()) {
                    JSONObject row = new JSONObject();
                    row.put("c", c.getString(0));
                    row.put("id", c.getString(1));
                    row.put("d", new JSONObject(c.getString(2)));
                    out.put(row);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                c.close();
            }
            return out.toString();
        }

        @JavascriptInterface
        public boolean apply(String json) {
            SQLiteDatabase d = db.getWritableDatabase();
            d.beginTransaction();
            try {
                JSONArray ops = new JSONArray(json);
                long now = System.currentTimeMillis();
                for (int i = 0; i < ops.length(); i++) {
                    JSONObject op = ops.getJSONObject(i);
                    ContentValues v = new ContentValues();
                    v.put("collection", op.getString("c"));
                    v.put("id", op.getString("id"));
                    boolean del = op.optBoolean("del", false);
                    v.put("data", del ? null : op.getJSONObject("d").toString());
                    v.put("updated_at", now);
                    v.put("deleted", del ? 1 : 0);
                    d.insertWithOnConflict("records", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                }
                d.setTransactionSuccessful();
                return true;
            } catch (Exception e) {
                return false;
            } finally {
                d.endTransaction();
            }
        }

        @JavascriptInterface
        public boolean isDark() {
            int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        }

        @JavascriptInterface
        public void setBars(final boolean dark) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Window w = getWindow();
                    w.setStatusBarColor(Color.parseColor(dark ? "#0e1013" : "#f5f6f8"));
                    if (android.os.Build.VERSION.SDK_INT >= 26) {
                        w.setNavigationBarColor(Color.parseColor(dark ? "#171a1f" : "#ffffff"));
                    }
                    int flags = 0;
                    if (!dark) {
                        flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (android.os.Build.VERSION.SDK_INT >= 26) {
                            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        }
                    }
                    w.getDecorView().setSystemUiVisibility(flags);
                }
            });
        }

        @JavascriptInterface
        public void exportFile(final String name, final String mime, String text) {
            pendingExport = text;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_TITLE, name);
            startActivityForResult(i, REQ_EXPORT);
        }

        @JavascriptInterface
        public void importFile() {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT);
        }
    }
}
