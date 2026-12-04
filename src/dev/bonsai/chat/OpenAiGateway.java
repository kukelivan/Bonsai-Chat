package dev.bonsai.chat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

final class OpenAiGateway implements Closeable {
    static final String MODEL = "bonsai";
    private static final String CHAT = "/v1/chat/completions";
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private static final int MAX_HEADER = 16 * 1024;
    private static final int MAX_LINE = 4096;
    private static final int CLIENT_TIMEOUT = 15000;

    interface Upstream {
        HttpURLConnection connect(byte[] body) throws IOException;
    }

    private final ServerSocket server;
    private final Inet4Address address;
    private final int prefix;
    private final String origin;
    private final String host;
    private final BooleanSupplier ready;
    private final Upstream upstream;
    private final Semaphore generation = new Semaphore(1);
    private final Set<Socket> clients = new HashSet<>();
    private final Set<HttpURLConnection> requests = new HashSet<>();
    private final ExecutorService pool = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
            new SynchronousQueue<>(), r -> daemon(r, "bonsai-api-client"));
    private boolean closed;

    OpenAiGateway(Inet4Address address, int prefix, int port, BooleanSupplier ready, Upstream upstream)
            throws IOException {
        if (prefix < 1 || prefix > 32 || port < 1024 || port > 65535
                || !(address.isLoopbackAddress() || address.isSiteLocalAddress())) {
            throw new IOException("Недопустимый локальный адрес или порт.");
        }
        this.address = address;
        this.prefix = prefix;
        this.host = address.getHostAddress() + ":" + port;
        this.origin = "http://" + host;
        this.ready = ready;
        this.upstream = upstream;
        server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(address, port), 12);
            daemon(this::accept, "bonsai-api-listener").start();
        } catch (IOException | RuntimeException e) {
            server.close();
            throw e;
        }
    }

    String baseUrl() { return origin + "/v1"; }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private void accept() {
        try {
            while (true) {
                Socket socket = server.accept();
                synchronized (this) {
                    if (closed || !sameSubnet(address, socket.getInetAddress(), prefix)) {
                        socket.close();
                        if (closed) break;
                        continue;
                    }
                    clients.add(socket);
                    try {
                        pool.execute(() -> handle(socket));
                    } catch (RejectedExecutionException e) {
                        clients.remove(socket);
                        socket.close();
                    }
                }
            }
        } catch (IOException ignored) {
            close();
        }
    }

    static boolean sameSubnet(Inet4Address local, InetAddress peer, int prefix) {
        if (!(peer instanceof Inet4Address)) return false;
        byte[] left = local.getAddress(), right = peer.getAddress();
        for (int i = 0; i < 4 && prefix > 0; i++, prefix -= 8) {
            int mask = (255 << Math.max(0, 8 - prefix)) & 255;
            if (((left[i] ^ right[i]) & mask) != 0) return false;
        }
        return true;
    }

    private void handle(Socket client) {
        try (Socket socket = client) {
            socket.setSoTimeout(CLIENT_TIMEOUT);
            socket.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLIENT_TIMEOUT);
            try {
                String request = line(in, deadline);
                String[] parts = request.split(" ", -1);
                if (parts.length != 3 || (!parts[2].equals("HTTP/1.1") && !parts[2].equals("HTTP/1.0"))) {
                    throw new HttpError(400, "Invalid HTTP request");
                }
                Map<String,String> headers = readHeaders(in, deadline);
                if (!host.equals(headers.get("host"))
                        || (headers.containsKey("origin") && !origin.equals(headers.get("origin")))) {
                    throw new HttpError(403, "Use the local IP address shown in Bonsai Chat");
                }
                if (headers.containsKey("transfer-encoding") || headers.containsKey("expect")
                        || headers.containsKey("content-encoding")) {
                    throw new HttpError(400, "Send a JSON request with Content-Length");
                }
                String length = headers.get("content-length");
                boolean chat = "POST".equals(parts[0]) && CHAT.equals(parts[1]);
                boolean models = "GET".equals(parts[0]) && "/v1/models".equals(parts[1]);
                if (!chat && !models) throw new HttpError(404, "Unknown API endpoint");
                if (!ready.getAsBoolean()) throw new HttpError(503, "Load a model in Bonsai Chat first");
                if (models) {
                    if (length != null && !length.equals("0")) throw new HttpError(400, "GET requires no body");
                    JSONObject model = new JSONObject().put("id", MODEL).put("object", "model")
                            .put("created", 0).put("owned_by", "bonsai");
                    sendJson(out, 200, new JSONObject().put("object", "list")
                            .put("data", new JSONArray().put(model)));
                    return;
                }
                if (length == null || !length.matches("[0-9]{1,9}")) {
                    throw new HttpError(411, "Content-Length is required");
                }
                int bytes = Integer.parseInt(length);
                if (bytes < 1) throw new HttpError(400, "Empty JSON body");
                if (bytes > MAX_BODY) throw new HttpError(413, "Request body is too large");
                String mime = headers.getOrDefault("content-type", "").split(";", 2)[0].trim();
                if (!"application/json".equalsIgnoreCase(mime)) throw new HttpError(415, "Expected application/json");
                if (!generation.tryAcquire()) throw new HttpError(429, "Another API generation is running");
                try {
                    byte[] data = new byte[bytes];
                    for (int offset = 0; offset < bytes;) {
                        if (System.nanoTime() > deadline) throw new HttpError(408, "Request timed out");
                        int n = in.read(data, offset, bytes - offset);
                        if (n < 0) throw new HttpError(400, "Incomplete request body");
                        offset += n;
                    }
                    checkJsonDepth(data);
                    byte[] normalized = normalize(new JSONObject(new String(data, StandardCharsets.UTF_8)))
                            .toString().getBytes(StandardCharsets.UTF_8);
                    relay(out, normalized);
                } finally {
                    generation.release();
                }
            } catch (HttpError e) {
                error(out, e.status, e.getMessage());
            } catch (JSONException e) {
                error(out, 400, "Invalid chat completion JSON");
            } catch (SocketTimeoutException e) {
                error(out, 408, "Request timed out");
            }
        } catch (IOException ignored) {
            // A disconnected client must not stop the listener.
        } finally {
            synchronized (this) { clients.remove(client); }
        }
    }

    private static void checkJsonDepth(byte[] input) throws HttpError {
        int depth = 0;
        boolean quoted = false, escaped = false;
        for (byte b : input) {
            if (quoted) {
                if (escaped) escaped = false;
                else if (b == 92) escaped = true;
                else if (b == '"') quoted = false;
            } else if (b == '"') quoted = true;
            else if (b == '{' || b == '[') {
                if (++depth > 32) throw new HttpError(400, "JSON nesting is too deep");
            } else if (b == '}' || b == ']') depth--;
        }
    }

    static JSONObject normalize(JSONObject input) throws JSONException, HttpError {
        if (input.has("model") && !MODEL.equals(input.optString("model"))) {
            throw new HttpError(404, "Model not found. Use bonsai");
        }
        JSONArray messages = input.optJSONArray("messages");
        if (messages == null || messages.length() == 0) throw new HttpError(400, "messages must be a non-empty array");
        JSONArray clean = new JSONArray();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject item = messages.getJSONObject(i);
            String role = item.getString("role");
            switch (role) {
                case "system": case "developer": case "user": case "assistant": case "tool": break;
                default: throw new HttpError(400, "Unsupported message role");
            }
            JSONObject message = new JSONObject().put("role", role);
            Object content = item.opt("content");
            if (content instanceof JSONArray) {
                JSONArray parts = (JSONArray) content;
                JSONArray text = new JSONArray();
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.getJSONObject(j);
                    if (!"text".equals(part.optString("type")) || !(part.opt("text") instanceof String)) {
                        throw new HttpError(400, "The local API accepts only text content");
                    }
                    text.put(new JSONObject().put("type", "text").put("text", part.getString("text")));
                }
                message.put("content", text);
            } else if (content instanceof String) {
                message.put("content", content);
            } else if (!("assistant".equals(role) && item.optJSONArray("tool_calls") != null
                    && (content == null || content == JSONObject.NULL))) {
                throw new HttpError(400, "Invalid message content");
            }
            if ("assistant".equals(role) && item.optJSONArray("tool_calls") != null) {
                message.put("tool_calls", item.getJSONArray("tool_calls"));
            }
            if ("tool".equals(role) && item.has("tool_call_id")) {
                message.put("tool_call_id", item.getString("tool_call_id"));
            }
            clean.put(message);
        }
        JSONObject out = new JSONObject().put("model", MODEL).put("messages", clean).put("reasoning_effort", "xhigh");
        String[] standard = {"stream", "stream_options", "max_tokens", "max_completion_tokens", "temperature",
                "top_p", "frequency_penalty", "presence_penalty", "stop", "seed", "response_format",
                "tools", "tool_choice", "parallel_tool_calls", "logprobs", "top_logprobs", "logit_bias"};
        for (String key : standard) if (input.has(key)) out.put(key, input.get(key));
        if (!out.has("max_tokens") && out.has("max_completion_tokens")) {
            out.put("max_tokens", out.get("max_completion_tokens"));
        }
        return out;
    }

    private void relay(OutputStream out, byte[] request) throws IOException {
        HttpURLConnection conn = null;
        boolean headersSent = false;
        try {
            conn = upstream.connect(request);
            synchronized (this) {
                if (closed) return;
                requests.add(conn);
            }
            try (OutputStream body = conn.getOutputStream()) { body.write(request); }
            int status = conn.getResponseCode();
            if (status < 200 || status >= 600 || (status >= 300 && status < 400)) {
                error(out, 502, "Unexpected response from the model");
                return;
            }
            boolean event = status < 300 && conn.getContentType() != null
                    && conn.getContentType().toLowerCase(Locale.ROOT).startsWith("text/event-stream");
            InputStream data = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (data == null) {
                error(out, status >= 400 ? status : 502, "The model did not return a response");
                return;
            }
            try (InputStream stream = data) {
                head(out, status, event ? "text/event-stream" : "application/json; charset=utf-8", -1);
                headersSent = true;
                out.flush();
                byte[] buffer = new byte[8192];
                for (int n; (n = stream.read(buffer)) != -1;) {
                    out.write(buffer, 0, n);
                    if (event) out.flush();
                }
                out.flush();
            }
        } catch (IOException e) {
            if (!headersSent) error(out, 502, "Cannot reach the model");
        } finally {
            if (conn != null) {
                synchronized (this) { requests.remove(conn); }
                conn.disconnect();
            }
        }
    }

    private static Map<String,String> readHeaders(InputStream in, long deadline) throws IOException, HttpError {
        Map<String,String> headers = new HashMap<>();
        int count = 0;
        for (String s; !(s = line(in, deadline)).isEmpty();) {
            count += s.length() + 2;
            if (count > MAX_HEADER) throw new HttpError(431, "Request headers are too large");
            int colon = s.indexOf(':');
            if (colon < 1 || !s.substring(0, colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
                throw new HttpError(400, "Invalid request header");
            }
            String name = s.substring(0, colon).toLowerCase(Locale.ROOT);
            if (headers.put(name, s.substring(colon + 1).trim()) != null) {
                throw new HttpError(400, "Duplicate request header");
            }
        }
        return headers;
    }

    private static String line(InputStream in, long deadline) throws IOException, HttpError {
        ByteArrayOutputStream text = new ByteArrayOutputStream(128);
        while (text.size() <= MAX_LINE) {
            if (System.nanoTime() > deadline) throw new HttpError(408, "Request timed out");
            int ch = in.read();
            if (ch == '\r' && in.read() == '\n') return text.toString("US-ASCII");
            if ((ch < 32 && ch != '\t') || ch >= 127) throw new HttpError(400, "Malformed HTTP line");
            text.write(ch);
        }
        throw new HttpError(431, "Request header line is too large");
    }

    private static void sendJson(OutputStream out, int status, JSONObject json) throws IOException {
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        head(out, status, "application/json; charset=utf-8", bytes.length);
        out.write(bytes);
        out.flush();
    }

    private static void error(OutputStream out, int status, String message) throws IOException {
        try {
            sendJson(out, status, new JSONObject().put("error", new JSONObject().put("message", message)
                    .put("type", status >= 500 ? "server_error" : "invalid_request_error")));
        } catch (JSONException impossible) {
            throw new IOException(impossible);
        }
    }

    private static void head(OutputStream out, int status, String type, int length) throws IOException {
        String reason;
        switch (status) {
            case 200: reason = "OK"; break;
            case 400: reason = "Bad Request"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 408: reason = "Request Timeout"; break;
            case 411: reason = "Length Required"; break;
            case 413: reason = "Payload Too Large"; break;
            case 415: reason = "Unsupported Media Type"; break;
            case 429: reason = "Too Many Requests"; break;
            case 431: reason = "Request Header Fields Too Large"; break;
            case 502: reason = "Bad Gateway"; break;
            case 503: reason = "Service Unavailable"; break;
            default: reason = "Response";
        }
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\nConnection: close\r\n"
                + "Content-Type: " + type + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + (length < 0 ? "" : "Content-Length: " + length + "\r\n") + "\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
    }

    @Override public void close() {
        Socket[] sockets;
        HttpURLConnection[] connections;
        synchronized (this) {
            if (closed) return;
            closed = true;
            try { server.close(); } catch (IOException ignored) { }
            sockets = clients.toArray(new Socket[0]);
            connections = requests.toArray(new HttpURLConnection[0]);
            clients.clear();
            requests.clear();
        }
        for (Socket socket : sockets) try { socket.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
        if (connections.length != 0) daemon(() -> {
            for (HttpURLConnection conn : connections) conn.disconnect();
        }, "bonsai-api-close").start();
    }

    static final class HttpError extends Exception {
        final int status;
        HttpError(int status, String message) { super(message); this.status = status; }
    }
}
