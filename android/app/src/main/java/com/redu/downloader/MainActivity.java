package com.redu.downloader;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity {
    private WebView web;

    public class Bridge {
        @JavascriptInterface public void copyText(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("REDU Downloader", text));
        }
        @JavascriptInterface public String pasteText() {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(MainActivity.this);
                return t == null ? "" : t.toString();
            }
            return "";
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return handleUrl(req.getUrl().toString());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url);
            }
            @Override public void onPageFinished(WebView view, String url) {
                // WebView-এ navigator.clipboard কাজ করে না — native clipboard বসাই
                view.evaluateJavascript(
                    "(function(){try{var b=window.AndroidBridge;if(!b)return;" +
                    "var c={writeText:function(t){b.copyText(String(t));return Promise.resolve();}," +
                    "readText:function(){return Promise.resolve(b.pasteText()||'');}};" +
                    "Object.defineProperty(navigator,'clipboard',{value:c,configurable:true});}catch(e){}})();", null);
            }
        });
        web.setDownloadListener(new DownloadListener() {
            @Override public void onDownloadStart(String url, String ua, String cd, String mime, long len) {
                startDownload(url, cd, mime);
            }
        });
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl("file:///android_asset/index.html");
    }

    private boolean isFileLink(String url) {
        String u = url.toLowerCase(Locale.ROOT).split("[?#]")[0];
        String[] ext = {".mp4",".mkv",".webm",".mp3",".m4a",".wav",".ogg",".jpg",".jpeg",".png",".gif",".webp",".zip",".rar",".pdf",".apk",".doc",".docx",".xls",".xlsx",".ppt",".pptx",".txt"};
        for (String e : ext) if (u.endsWith(e)) return true;
        return false;
    }

    private boolean handleUrl(String url) {
        if (url == null) return false;
        if (url.startsWith("file:///android_asset/") || url.startsWith("about:") || url.startsWith("data:")) return false;
        if (url.startsWith("http://") || url.startsWith("https://")) {
            if (isFileLink(url)) { startDownload(url, null, null); return true; }
            openExternal(url); // Telegram (t.me) সহ সব বাইরের লিংক আসল অ্যাপ/ব্রাউজারে
            return true;
        }
        // tg://, intent:// ইত্যাদি
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { Toast.makeText(this, "লিংকটা খোলা গেল না", Toast.LENGTH_SHORT).show(); }
        return true;
    }

    private void openExternal(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { Toast.makeText(this, "লিংকটা খোলা গেল না", Toast.LENGTH_SHORT).show(); }
    }

    private void startDownload(String url, String contentDisposition, String mime) {
        try {
            String name = URLUtil.guessFileName(url, contentDisposition, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setTitle(name);
            r.setDescription("REDU Downloader থেকে ডাউনলোড হচ্ছে");
            if (mime != null) r.setMimeType(mime);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(r);
            Toast.makeText(this, "ডাউনলোড শুরু হলো: " + name, Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            openExternal(url);
        }
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }
}
