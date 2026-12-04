package dev.bonsai.chat;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class Engine {
    static final int MODEL = 0;
    static final int PROJECTOR = 1;
    private static final String[] FILE_KEYS = {"model", "projector"};
    private final Context context;
    private final String key = UUID.randomUUID().toString();
    private final DiagnosticLog log, nativeLog;
    private volatile Connection service;
    private Runnable onModelLost;
    private int port;
    private volatile boolean vision;
    private volatile ComputeMode activeComputeMode = ComputeMode.FULL;
    private volatile int activeWindow = ContextWindow.DEFAULT;
    private volatile boolean activeLowMemory;
    private volatile boolean apiReady;

    Engine(Context context) {
        this.context = context;
        this.log = new DiagnosticLog(new File(context.getFilesDir(), "diagnostics.log"));
        this.nativeLog = new DiagnosticLog(new File(context.getFilesDir(), "native-engine.log"));
    }

    void setOnModelLost(Runnable listener) {
        onModelLost = listener;
    }

    DiagnosticLog diagnostics() {
        return log;
    }

    String logSnapshot() {
        String app = log.snapshot();
        String nativeText = nativeLog.snapshot().replace(key, "[скрыто]");
        return nativeText.isEmpty() ? app : app + "\nПоследний запуск Hexagon\n" + nativeText;
    }

    String loadedStatus() {
        if (!isRunning()) return "Движок остановлен";
        if (vision) return "Hexagon · изображения";
        return "Hexagon · обычный режим";
    }

    Uri file(int index) {
        String value = context.getSharedPreferences("gguf_files", Context.MODE_PRIVATE)
                .getString(FILE_KEYS[index], "");
        return value.isEmpty() ? null : Uri.parse(value);
    }

    boolean hasModel() {
        return file(MODEL) != null;
    }

    void selectFile(int index, Uri uri) {
        context.getSharedPreferences("gguf_files", Context.MODE_PRIVATE).edit()
                .putString(FILE_KEYS[index], uri == null ? "" : uri.toString()).apply();
    }

    synchronized void load(int window, boolean lowMemory) throws Exception {
        Uri model = file(MODEL);
        if (model == null) throw new IOException("Выберите файл модели GGUF.");
        start(model, null, ContextWindow.normalize(window, lowMemory), lowMemory);
    }

    int activeWindow() {
        return activeWindow;
    }

    boolean computeModePending() {
        return !hasVision() && activeComputeMode != ComputeMode.selected(context);
    }

    boolean activeLowMemory() {
        return activeLowMemory;
    }

    boolean hasVision() {
        return vision && isRunning();
    }

    synchronized void enableVision() throws Exception {
        if (hasVision()) return;
        Uri model = file(MODEL);
        Uri projector = file(PROJECTOR);
        if (model == null || projector == null) {
            throw new IOException("Для изображений выберите основной GGUF и проектор.");
        }
        int window = activeWindow;
        boolean lowMemory = activeLowMemory;
        unload();
        start(model, projector, window, lowMemory);
    }

    private void start(Uri model, Uri projector, int window, boolean lowMemory) throws Exception {
        apiReady = false;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        Connection connection = new Connection();
        service = connection;
        Intent intent = new Intent(context, LocalEngineService.class);
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) {
            service = null;
            throw new IOException("Не удалось запустить локальный сервис модели.");
        }
        try {
            if (!connection.connected.await(10, TimeUnit.SECONDS) || connection.remote == null) {
                throw new IOException("Сервис модели не ответил.");
            }
            Bundle settings = new Bundle();
            settings.putString("model", model.toString());
            if (projector != null) settings.putString("projector", projector.toString());
            settings.putInt("window", window);
            settings.putBoolean("lowMemory", lowMemory);
            ComputeMode speedMode = projector == null ? ComputeMode.selected(context) : ComputeMode.FULL;
            settings.putInt("ffnMode", speedMode.ffnQuarters);
            settings.putInt("depthSkipFfn", speedMode.depthSkipFfn);
            settings.putInt("depthGroups", speedMode.depthGroups);
            settings.putInt("port", port);
            settings.putString("key", key);
            Message request = Message.obtain(null, LocalEngineService.START);
            request.setData(settings);
            request.replyTo = new Messenger(new Handler(Looper.getMainLooper(), reply -> {
                if (reply.what != LocalEngineService.FAILURE) return false;
                connection.failure = reply.getData().getString("failure");
                return true;
            }));
            connection.remote.send(request);
            long deadline = android.os.SystemClock.elapsedRealtime() + 360_000;
            while (connection.ended.getCount() != 0 && connection.failure == null
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                try {
                    JSONObject props = json("/props", null, 1500);
                    if (props.getInt("total_slots") == 1
                            && props.getJSONObject("default_generation_settings").getInt("n_ctx") == window) {
                        JSONObject modalities = props.optJSONObject("modalities");
                        if (projector != null && (modalities == null || !modalities.optBoolean("vision"))) {
                            throw new IllegalStateException("Движок не подтвердил режим изображений.");
                        }
                        activeWindow = window;
                        activeComputeMode = speedMode;
                        activeLowMemory = lowMemory;
                        apiReady = true;
                        vision = projector != null;
                        log.event("Hexagon HTP0 готов · окно " + window + " · KV " + ContextWindow.cacheType(lowMemory)
                                + " · " + speedMode);
                        return;
                    }
                } catch (IOException ignored) {
                    // The loopback server is not ready yet.
                }
                Thread.sleep(400);
            }
            throw new IOException(connection.failure != null ? connection.failure
                    : "Hexagon не запустился. Подробности на странице «Логи».");
        } catch (Exception failure) {
            try {
                unload();
            } catch (Exception stopFailure) {
                failure.addSuppressed(stopFailure);
            }
            throw failure;
        }
    }

    synchronized void unload() throws IOException, InterruptedException {
        apiReady = false;
        Connection connection = service;
        if (connection == null) return;
        try {
            if (connection.remote != null && connection.ended.getCount() != 0) {
                try {
                    connection.remote.send(Message.obtain(null, LocalEngineService.STOP));
                } catch (RemoteException dead) {
                    connection.ended.countDown();
                }
                if (!connection.ended.await(10, TimeUnit.SECONDS)) {
                    throw new IOException("Сервис модели ещё останавливается.");
                }
            }
        } finally {
            context.unbindService(connection);
            if (connection.ended.getCount() == 0) {
                new File(context.getCacheDir(), "noroot-model.gguf").delete();
                new File(context.getCacheDir(), "noroot-projector.gguf").delete();
            }
            service = null;
            vision = false;
        }
    }

    boolean isRunning() {
        Connection connection = service;
        return connection != null && connection.remote != null && connection.failure == null
                && connection.ended.getCount() != 0;
    }

    private final class Connection implements ServiceConnection {
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(1);
        volatile Messenger remote;
        volatile String failure;

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (ended.getCount() == 0) return;
            try {
                binder.linkToDeath(this::disconnected, 0);
                remote = new Messenger(binder);
            } catch (RemoteException dead) {
                ended.countDown();
            } finally {
                connected.countDown();
            }
        }

        private void disconnected() {
            ended.countDown();
            connected.countDown();
            new Handler(Looper.getMainLooper()).post(() -> {
                if (service != this || !apiReady) return;
                apiReady = false;
                if (onModelLost != null) onModelLost.run();
            });
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            disconnected();
        }

        @Override public void onBindingDied(ComponentName name) {
            onServiceDisconnected(name);
        }

        @Override public void onNullBinding(ComponentName name) {
            onServiceDisconnected(name);
        }
    }

    boolean apiAvailable() {
        return apiReady && isRunning();
    }

    HttpURLConnection connectApi(byte[] body) throws IOException {
        if (!apiAvailable()) throw new IOException("Model unavailable");
        HttpURLConnection conn = (HttpURLConnection) new URL(
                "http://127.0.0.1:" + port + "/v1/chat/completions").openConnection(Proxy.NO_PROXY);
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(900_000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Authorization", "Bearer " + key);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(body.length);
        return conn;
    }

    JSONObject json(String path, JSONObject body, int timeout) throws Exception {
        HttpURLConnection conn = open(path, body, timeout);
        try (InputStream in = conn.getInputStream()) {
            return new JSONObject(readAll(in));
        } finally {
            conn.disconnect();
        }
    }

    HttpURLConnection open(String path, JSONObject body, int timeout) throws IOException {
        return open(path, body, timeout, null);
    }

    interface ConnectionObserver {
        void opened(HttpURLConnection conn) throws IOException;
    }

    HttpURLConnection open(String path, JSONObject body, int timeout, ConnectionObserver observer) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path)
                .openConnection(Proxy.NO_PROXY);
        conn.setConnectTimeout(2000);
        conn.setReadTimeout(timeout);
        conn.setRequestProperty("Authorization", "Bearer " + key);
        try {
            if (observer != null) observer.opened(conn);
            if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(data.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(data);
                }
            }
            if (observer != null) observer.opened(conn);
            if (conn.getResponseCode() >= 400) {
                try (InputStream error = conn.getErrorStream()) {
                    throw new IOException("HTTP " + conn.getResponseCode()
                            + (error == null ? "" : " " + readAll(error)));
                }
            }
            return conn;
        } catch (IOException e) {
            conn.disconnect();
            throw e;
        }
    }

    private static String readAll(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

}
