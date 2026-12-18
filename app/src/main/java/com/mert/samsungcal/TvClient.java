package com.mert.samsungcal;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Samsung IP Control client: JSON-RPC 2.0 over HTTPS on port 1516 (1515 for 2019 and older).
 * The TV requires Content-Type and Accept = application/json, a string "id",
 * and params.AccessToken on every call except createAccessToken.
 * A call with only AccessToken is a read; any extra param makes it a write.
 * Protocol details from TheFab21/ha-samsungtv-smart (Apache-2.0).
 */
public class TvClient {
    public final String host;
    public final int port;
    public String token;
    private int nextId = 1;
    private final SSLSocketFactory sslFactory;

    public TvClient(String host, int port, String token) {
        this.host = host;
        this.port = port;
        this.token = token;
        this.sslFactory = trustAll();
    }

    private static SSLSocketFactory trustAll() {
        try {
            // The TV uses a self-signed "Samsung IP Control G2" certificate.
            TrustManager[] tm = {new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) {}
                public void checkServerTrusted(X509Certificate[] c, String a) {}
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tm, new SecureRandom());
            return ctx.getSocketFactory();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Sends one call and returns the full JSON-RPC response object. Blocking: run off the UI thread.
     * The whole HTTP request goes out in ONE write: the TV starts parsing as soon as data arrives,
     * so a body sent separately from the headers can be read as empty ("Parse error").
     * The TV closes every connection, but reusing one SSLSocketFactory lets TLS sessions resume,
     * which makes each new handshake cheaper.
     */
    public synchronized JSONObject call(String method, JSONObject extra, boolean auth, int timeoutMs) throws Exception {
        JSONObject params = new JSONObject();
        if (auth) {
            if (token == null || token.isEmpty()) throw new IllegalStateException("Not paired");
            params.put("AccessToken", token);
        }
        if (extra != null) {
            for (java.util.Iterator<String> it = extra.keys(); it.hasNext(); ) {
                String k = it.next();
                params.put(k, extra.get(k));
            }
        }
        JSONObject body = new JSONObject();
        body.put("jsonrpc", "2.0");
        body.put("id", String.valueOf(nextId++));
        body.put("method", method);
        body.put("params", params);
        byte[] raw = body.toString().getBytes(StandardCharsets.UTF_8);
        String head = "POST / HTTP/1.1\r\nHost: " + host + ":" + port + "\r\n"
                + "Content-Type: application/json\r\nAccept: application/json\r\n"
                + "Content-Length: " + raw.length + "\r\nConnection: close\r\n\r\n";
        byte[] headBytes = head.getBytes(StandardCharsets.US_ASCII);
        byte[] req = new byte[headBytes.length + raw.length];
        System.arraycopy(headBytes, 0, req, 0, headBytes.length);
        System.arraycopy(raw, 0, req, headBytes.length, raw.length);

        Socket tcp = new Socket();
        try {
            tcp.setTcpNoDelay(true);
            tcp.connect(new InetSocketAddress(host, port), 5000);
            tcp.setSoTimeout(timeoutMs);
            // Passing host+port lets the TLS layer find and resume the cached session.
            try (SSLSocket tls = (SSLSocket) sslFactory.createSocket(tcp, host, port, true)) {
                tls.startHandshake();
                OutputStream os = tls.getOutputStream();
                os.write(req);
                os.flush();
                String resp = readResponse(tls.getInputStream());
                int split = resp.indexOf("\r\n\r\n");
                String status = split > 0 ? resp.substring(0, resp.indexOf("\r\n")) : resp;
                String txt = split > 0 ? resp.substring(split + 4).trim() : "";
                if (txt.isEmpty()) {
                    JSONObject err = new JSONObject();
                    err.put("code", 0);
                    err.put("message", status);
                    return new JSONObject().put("error", err);
                }
                JSONObject r = new JSONObject(txt);
                // A parse error comes back as a bare {"code","message"} without the JSON-RPC envelope.
                if (!r.has("result") && !r.has("error") && r.has("code")) return new JSONObject().put("error", r);
                return r;
            }
        } finally {
            try { tcp.close(); } catch (Exception ignored) {}
        }
    }

    /** Reads until the declared Content-Length is in, or the TV closes the connection. */
    private static String readResponse(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            bo.write(buf, 0, n);
            String sofar = bo.toString("UTF-8");
            int split = sofar.indexOf("\r\n\r\n");
            if (split > 0) {
                Matcher m = CONTENT_LENGTH.matcher(sofar.substring(0, split));
                if (m.find()) {
                    int want = Integer.parseInt(m.group(1));
                    if (bo.size() - split - 4 >= want) break;
                }
            }
        }
        return bo.toString("UTF-8");
    }

    private static final Pattern CONTENT_LENGTH = Pattern.compile("(?i)content-length:\\s*(\\d+)");

    public JSONObject call(String method, JSONObject extra) throws Exception {
        return call(method, extra, true, 8000);
    }

    /** Pairing: the TV shows an allow/deny prompt; returns the AccessToken or null. */
    public String pair() throws Exception {
        JSONObject r = call("createAccessToken", null, false, 60000);
        JSONObject res = r.optJSONObject("result");
        if (res != null && res.has("AccessToken")) {
            token = res.getString("AccessToken");
            return token;
        }
        return null;
    }

    /** Human-readable error text from a response, or null if it succeeded. */
    public static String errorOf(JSONObject r) {
        JSONObject e = r.optJSONObject("error");
        if (e == null) return null;
        int code = e.optInt("code");
        String hint = "";
        if (code == -32700) hint = " (TV could not read the request)";
        else if (code == -32002) hint = " (TV refused in current mode)";
        else if (code == -32601) hint = " (not supported / not in normal viewing)";
        return code + " " + e.optString("message") + hint;
    }
}
