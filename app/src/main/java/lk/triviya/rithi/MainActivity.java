package lk.triviya.rithi;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.Enumeration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private ServerSocket server;
    private Socket sock;
    private PrintWriter out;
    private int session = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setKeepScreenOn(true);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack&&window.onBack()", null);
    }

    @Override
    protected void onDestroy() {
        synchronized (lock) { session++; closeAll(); }
        sender.shutdownNow();
        super.onDestroy();
    }

    private void emit(final String ev, final String data) {
        final String js = "window.onNative&&window.onNative(" + JSONObject.quote(ev) + "," + JSONObject.quote(data) + ")";
        ui.post(() -> web.evaluateJavascript(js, null));
    }

    private void closeAll() {
        try { if (sock != null) sock.close(); } catch (Exception ignored) { }
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        sock = null; server = null; out = null;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    private void attach(Socket s, int my) {
        try {
            s.setTcpNoDelay(true);
            PrintWriter w = new PrintWriter(new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8")));
            synchronized (lock) {
                if (my != session) { s.close(); return; }
                sock = s; out = w;
            }
            emit("connected", "");
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                if (my != session) return;
                emit("msg", line);
            }
        } catch (Exception ignored) { }
        if (my == session) emit("closed", "");
    }

    private class Bridge {
        @JavascriptInterface
        public String localIp() {
            String fallback = "";
            try {
                for (Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces(); e.hasMoreElements(); ) {
                    NetworkInterface ni = e.nextElement();
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    String name = ni.getName().toLowerCase();
                    for (Enumeration<InetAddress> a = ni.getInetAddresses(); a.hasMoreElements(); ) {
                        InetAddress ia = a.nextElement();
                        if (ia instanceof Inet4Address && ia.isSiteLocalAddress()) {
                            if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) return ia.getHostAddress();
                            if (fallback.isEmpty()) fallback = ia.getHostAddress();
                        }
                    }
                }
            } catch (Exception ignored) { }
            return fallback;
        }

        @JavascriptInterface
        public String readBank() {
            try {
                File f = new File(getFilesDir(), "bank.json");
                InputStream in = f.exists() ? new FileInputStream(f) : getAssets().open("questions.json");
                return readAll(in);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void fetchBank(final String url) {
            new Thread(() -> {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(20000);
                    c.setInstanceFollowRedirects(true);
                    String t = readAll(c.getInputStream()).trim();
                    Object v = new JSONTokener(t).nextValue();
                    if (!(v instanceof JSONObject) || !((JSONObject) v).has("questions")) throw new IOException("not a question bank");
                    File tmp = new File(getFilesDir(), "bank.tmp");
                    FileOutputStream fo = new FileOutputStream(tmp);
                    fo.write(t.getBytes("UTF-8"));
                    fo.close();
                    File dst = new File(getFilesDir(), "bank.json");
                    if (dst.exists()) dst.delete();
                    tmp.renameTo(dst);
                    emit("bank", "ok");
                } catch (Exception e) {
                    emit("bank", "fail");
                }
            }).start();
        }

        @JavascriptInterface
        public void host(final int port) {
            final int my;
            synchronized (lock) { closeAll(); my = ++session; }
            new Thread(() -> {
                try {
                    ServerSocket ss = new ServerSocket();
                    ss.setReuseAddress(true);
                    ss.bind(new InetSocketAddress(port));
                    synchronized (lock) {
                        if (my != session) { ss.close(); return; }
                        server = ss;
                    }
                    emit("hosting", localIp());
                    Socket s = ss.accept();
                    try { ss.close(); } catch (Exception ignored) { }
                    attach(s, my);
                } catch (Exception e) {
                    if (my == session) emit("error", String.valueOf(e.getMessage()));
                }
            }).start();
        }

        @JavascriptInterface
        public void join(final String ip, final int port) {
            final int my;
            synchronized (lock) { closeAll(); my = ++session; }
            new Thread(() -> {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(ip, port), 6000);
                    attach(s, my);
                } catch (Exception e) {
                    if (my == session) emit("error", String.valueOf(e.getMessage()));
                }
            }).start();
        }

        @JavascriptInterface
        public void send(final String line) {
            try {
                sender.execute(() -> {
                    synchronized (lock) {
                        if (out != null) { out.println(line); out.flush(); }
                    }
                });
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void stop() {
            synchronized (lock) { session++; closeAll(); }
        }

        @JavascriptInterface
        public void exit() {
            runOnUiThread(() -> finish());
        }
    }
}
