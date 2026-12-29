package com.frostwire.icebase;

import java.io.*;
import java.net.*;
import javax.net.ssl.*;
import static java.nio.charset.StandardCharsets.US_ASCII;

// A single fixed HTTP exchange avoids global cookie handlers, proxies and redirects.
final class Transport {
    private final Config config;
    private volatile Socket current;
    private volatile boolean cancelled;

    Transport(Config config) { this.config = config; }

    void resume() { cancelled = false; }

    void cancel() {
        cancelled = true;
        Socket socket = current;
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
    }

    boolean post(String json, boolean beat) throws IOException {
        try { return exchange(json,beat); }
        catch (Rejected old) {
            if (beat) return true;
            String retry=legacy(json,config.tag);
            if (retry==null) return true;
            try { return exchange(retry,false); }
            catch (Rejected permanent) { return true; }
        }
    }

    // Only the fixed suffix emitted by Reporter. Never retry an uncertain delivery.
    static String legacy(String json,String tag) {
        int start=json.lastIndexOf(",\"reason\":\"");
        if (start>=0 && json.contains("\"report_type\":\"process_exit\"")) {
            java.util.regex.Matcher m=java.util.regex.Pattern.compile(
                ",\"reason\":\"([a-z_]{1,32})\",\"importance\":\"([a-z_]{1,32})\"[,}]").matcher(json);
            if (!m.region(start,json.length()).lookingAt()) return null;
            return json.substring(0,start).replace("\"report_type\":\"process_exit\"","\"report_type\":\"crash\"")
                +",\"exception_class\":\""+tag+"system-exit:"+m.group(2)+":"+m.group(1)+"\",\"stack_frames\":[]}";
        }
        String plain=json.replaceFirst(",\"r8_map_id\":\"r8-map-id-[0-9a-fA-F]{64}\"","");
        return json.equals(plain) ? null : plain;
    }

    private static final class Rejected extends IOException {
        private static final long serialVersionUID=1L;
    }

    private boolean exchange(String json,boolean beat) throws IOException {
        URI u = config.url;
        boolean secure = "https".equals(u.getScheme());
        int port = u.getPort() < 0 ? (secure ? 443 : 80) : u.getPort();
        String host = u.getHost();
        String path = beat ? "/presence.php" : "/";
        String auth = config.key.isEmpty() ? "" : "Authorization: Bearer " + config.key + "\r\n";
        byte[] req = ("POST " + path + " HTTP/1.0\r\nHost: " + u.getAuthority() + "\r\n"
            + "Content-Type: application/json\r\nConnection: close\r\n" + auth
            + "Content-Length: " + json.length() + "\r\n\r\n" + json).getBytes(US_ASCII);
        try (Socket raw = new Socket(Proxy.NO_PROXY)) {
            current = raw;
            if (cancelled || config.mobile!=null && !config.mobile.active()) return false;
            String address = !secure && "localhost".equalsIgnoreCase(host) ? "127.0.0.1" : host;
            // Only the daemon posts. Keep timeouts short during main-loop probes.
            // Recheck the budget between stages. TLS applies the timeout per
            // read, so multiple handshake reads can run past the deadline.
            boolean slow=config.mobile!=null && !config.mobile.probing();
            long deadline=Reporter.now()+5000;
            raw.connect(new InetSocketAddress(address, port), slow ? remaining(deadline) : 800);
            raw.setSoTimeout(slow ? remaining(deadline) : 800);
            try (Socket s = secure ? tls(raw, host, port) : raw) {
                s.getOutputStream().write(req);
                BufferedInputStream in=new BufferedInputStream(s.getInputStream());
                if (slow) {
                    s.setSoTimeout(remaining(deadline));
                    in.mark(1);
                    if (in.read()<0) return false;
                    in.reset();
                    // Keep the original limits on slow or incomplete headers and bodies.
                    s.setSoTimeout(800);
                }
                boolean ok = accepted(in, beat ? 200 : 202);
                if (!ok) guidance();
                return ok;
            }
        } catch (IOException failure) {
            guidance();
            throw failure;
        } finally { current = null; }
    }

    private static int remaining(long deadline) throws SocketTimeoutException {
        long left=deadline-Reporter.now();
        if (left<=0) throw new SocketTimeoutException();
        return (int)left;
    }

    private void guidance() {
        if (!cancelled && config.mobile == null)
            Config.setup("Check ICEBASE_URL and ICEBASE_APP, then check the connection and server settings.");
    }

    private static Socket tls(Socket raw, String host, int port) throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(raw, host, port, true);
        SSLParameters params = ssl.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        ssl.setSSLParameters(params);
        ssl.startHandshake();
        return ssl;
    }

    static boolean accepted(InputStream in, int status) throws IOException {
        long start = System.nanoTime();
        StringBuilder headers = new StringBuilder();
        while (headers.length() < 8192 && System.nanoTime() - start < 1200000000L) {
            int b = in.read();
            if (b < 0) return false;
            headers.append((char)b);
            int n = headers.length();
            if (b != '\n' || n < 4 || !headers.substring(n - 4).equals("\r\n\r\n")) continue;
            String h = headers.toString();
            // Permanent payload errors must not jam the entire queue.
            if (h.startsWith("HTTP/1.0 400 ") || h.startsWith("HTTP/1.1 400 ")) throw new Rejected();
            if (!h.startsWith("HTTP/1.0 " + status + " ") && !h.startsWith("HTTP/1.1 " + status + " ")) return false;
            boolean length = false;
            for (String header : h.split("\\r\\n")) {
                if (header.regionMatches(true, 0, "Transfer-Encoding:", 0, 18)) return false;
                if (header.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                    if (length || !header.substring(15).trim().equals("17")) return false;
                    length = true;
                }
            }
            for (byte expected : "{\"accepted\":true}".getBytes(US_ASCII))
                if (in.read() != expected || System.nanoTime() - start > 1500000000L) return false;
            return length || in.read() < 0;
        }
        return false;
    }
}
