package com.home.jarvisoverlay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * A very small HTTP/1.1 server: one request per connection, JSON in and out.
 * Plain Java (no Android classes) so it can be tested on a PC.
 */
public final class TinyHttp {
    public static final int MAX_HEADER = 8 * 1024;
    public static final int MAX_BODY = 64 * 1024;

    public interface Handler {
        Response handle(String method, String path, Map<String, String> headers, byte[] body, String peer);
    }

    public static final class Response {
        public final int status;
        public final String json;

        public Response(int status, String json) {
            this.status = status;
            this.json = json;
        }
    }

    private final int port;
    private final Handler handler;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile ServerSocket server;
    private Thread acceptor;

    public TinyHttp(int port, Handler handler) {
        this.port = port;
        this.handler = handler;
    }

    public synchronized void start() throws IOException {
        if (server != null) return;
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port), 16);
        server = s;
        acceptor = new Thread(this::acceptLoop, "jarvis-http");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    public int localPort() {
        ServerSocket s = server;
        return s == null ? -1 : s.getLocalPort();
    }

    public synchronized void stop() {
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (true) {
            ServerSocket s = server;
            if (s == null || s.isClosed()) return;
            try {
                Socket c = s.accept();
                c.setSoTimeout(5000);
                try {
                    pool.execute(() -> serve(c));
                } catch (RejectedExecutionException e) {
                    closeQuietly(c);
                }
            } catch (SocketException e) {
                return; // closed by stop()
            } catch (IOException e) {
                // keep accepting
            }
        }
    }

    private void serve(Socket c) {
        try (Socket sock = c) {
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            Response r;
            try {
                r = read(in, sock);
            } catch (BadRequest e) {
                r = new Response(e.status, "{\"ok\":false,\"error\":" + quote(e.getMessage()) + "}");
            }
            write(out, r);
        } catch (IOException ignored) {
        } catch (RuntimeException e) {
            // a handler bug must not kill the server
        }
    }

    private static final class BadRequest extends Exception {
        final int status;

        BadRequest(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    private Response read(InputStream in, Socket sock) throws IOException, BadRequest {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int last4 = 0; // the last four bytes read, to spot the blank line that ends the headers
        while (last4 != 0x0d0a0d0a) {
            int b = in.read();
            if (b < 0) throw new BadRequest(400, "incomplete request");
            head.write(b);
            if (head.size() > MAX_HEADER) throw new BadRequest(431, "headers too large");
            last4 = (last4 << 8) | (b & 0xff);
        }
        String[] lines = head.toString(StandardCharsets.ISO_8859_1.name()).split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length < 3 || !first[2].startsWith("HTTP/1.")) throw new BadRequest(400, "bad request line");
        String method = first[0].toUpperCase(Locale.ROOT);
        String path = first[1];
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int k = lines[i].indexOf(':');
            if (k > 0) headers.put(lines[i].substring(0, k).trim().toLowerCase(Locale.ROOT), lines[i].substring(k + 1).trim());
        }
        int len = 0;
        String cl = headers.get("content-length");
        if (cl != null) {
            try {
                len = Integer.parseInt(cl);
            } catch (NumberFormatException e) {
                throw new BadRequest(400, "bad content-length");
            }
        }
        if (len < 0) throw new BadRequest(400, "bad content-length");
        if (len > MAX_BODY) throw new BadRequest(413, "body too large");
        if (headers.containsKey("transfer-encoding")) throw new BadRequest(411, "send a content-length");
        byte[] body = new byte[len];
        int got = 0;
        while (got < len) {
            int n = in.read(body, got, len - got);
            if (n < 0) throw new BadRequest(400, "body cut short");
            got += n;
        }
        String peer = sock.getInetAddress() == null ? "?" : sock.getInetAddress().getHostAddress();
        Response r = handler.handle(method, path, headers, body, peer);
        return r == null ? new Response(404, "{\"ok\":false,\"error\":\"not found\"}") : r;
    }

    private static void write(OutputStream out, Response r) throws IOException {
        byte[] body = r.json.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + r.status + " " + reason(r.status) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static String reason(int s) {
        switch (s) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 411: return "Length Required";
            case 413: return "Payload Too Large";
            case 431: return "Request Header Fields Too Large";
            default: return "Error";
        }
    }

    /** JSON string literal. */
    public static String quote(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (ch < 0x20 || ch == 0x2028 || ch == 0x2029) b.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    else b.append(ch);
            }
        }
        return b.append('"').toString();
    }

    /** Compares secrets without leaking how much matched through timing. */
    public static boolean sameSecret(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8), y = b.getBytes(StandardCharsets.UTF_8);
        int d = x.length ^ y.length;
        for (int i = 0; i < Math.max(x.length, y.length); i++) d |= (i < x.length ? x[i] : 0) ^ (i < y.length ? y[i] : 0);
        return d == 0;
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
