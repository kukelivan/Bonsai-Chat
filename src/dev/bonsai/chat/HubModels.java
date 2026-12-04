package dev.bonsai.chat;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class HubModels {
    private static final String HOST = "huggingface.co";
    private static final String BONSAI = "prism-ml/Ternary-Bonsai-2.5-27B-GGUF";
    private static final String REVISION = "28a7093cc25bc151cc2b284c5570f12ce343fdcf";
    private static final String[] BONSAI_FILES = {
            "Ternary-Bonsai-2.5-27B-Q2_0.gguf",
            "Ternary-Bonsai-2.5-27B-mmproj-Q8_0.gguf"
    };
    // Keep the original preference keys so existing model and projector jobs survive upgrades.
    private static String jobSuffix(int slot) {
        if (slot == Engine.MODEL) return "0";
        if (slot == Engine.PROJECTOR) return "2";
        throw new IllegalArgumentException("Неизвестный тип файла.");
    }

    private final Context context;
    private final DownloadManager manager;
    private final SharedPreferences jobs;

    HubModels(Context context) {
        this.context = context;
        manager = context.getSystemService(DownloadManager.class);
        jobs = context.getSharedPreferences("hub_downloads", Context.MODE_PRIVATE);
    }

    static Uri official(int slot) {
        return resolve(BONSAI, REVISION, BONSAI_FILES[slot]);
    }

    static String repo(String input) {
        String text = input.trim();
        if (text.indexOf(':') >= 0) {
            List<String> segments = parseLink(text);
            if (segments.size() != 2) throw new IllegalArgumentException("Укажите ID или ссылку на репозиторий.");
            text = segments.get(0) + "/" + segments.get(1);
        }
        if (!text.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}")) {
            throw new IllegalArgumentException("Укажите репозиторий в формате автор/модель.");
        }
        return text;
    }

    static Uri fileLink(String input) {
        List<String> path = parseLink(input.trim());
        if (path.size() < 5 || !("resolve".equals(path.get(2)) || "blob".equals(path.get(2)))) {
            throw new IllegalArgumentException("Вставьте ссылку на конкретный GGUF с Hugging Face.");
        }
        String id = repo(path.get(0) + "/" + path.get(1));
        String file = android.text.TextUtils.join("/", path.subList(4, path.size()));
        if (!supportedFile(file)) throw new IllegalArgumentException("Нужен обычный однофайловый GGUF.");
        return resolve(id, path.get(3), file);
    }

    private static List<String> parseLink(String input) {
        Uri uri = Uri.parse(input);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !(HOST.equalsIgnoreCase(uri.getHost())
                || "hf.co".equalsIgnoreCase(uri.getHost())) || uri.getUserInfo() != null || uri.getPort() != -1) {
            throw new IllegalArgumentException("Принимаются ссылки HTTPS с huggingface.co или hf.co.");
        }
        List<String> path = uri.getPathSegments();
        for (String segment : path) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0
                    || segment.matches(".*[\\p{Cntrl}].*")) {
                throw new IllegalArgumentException("Некорректный путь к файлу.");
            }
        }
        return path;
    }

    private static Uri resolve(String id, String revision, String file) {
        Uri.Builder uri = new Uri.Builder().scheme("https").authority(HOST);
        for (String component : id.split("/")) uri.appendPath(component);
        uri.appendPath("resolve").appendPath(revision);
        for (String component : file.split("/")) uri.appendPath(component);
        return uri.appendQueryParameter("download", "true").build();
    }

    private static boolean supportedFile(String file) {
        String name = file.toLowerCase(Locale.ROOT);
        return name.endsWith(".gguf") && !name.matches(".*-\\d{5}-of-\\d{5}\\.gguf")
                && !name.matches(".*(?:^|[-_./])mtp(?:[-_./].*)?");
    }

    static List<Uri> list(String id) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL("https://" + HOST + "/api/models/" + repo(id)).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(20000);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("Hugging Face ответил HTTP " + code + ".");
            JSONObject manifest;
            try (InputStream input = conn.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > 4 * 1024 * 1024) throw new IOException("Список файлов слишком большой.");
                    bytes.write(buffer, 0, count);
                }
                manifest = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            }
            if (manifest.optBoolean("private") || !"false".equals(manifest.optString("gated", "false"))) {
                throw new IOException("Загрузка доступна для публичных моделей без запроса доступа.");
            }
            String revision = manifest.getString("sha");
            if (!revision.matches("[0-9a-f]{40}")) throw new IOException("Не удалось определить версию репозитория.");
            JSONArray siblings = manifest.getJSONArray("siblings");
            List<Uri> models = new ArrayList<>();
            for (int i = 0; i < siblings.length(); i++) {
                String name = siblings.getJSONObject(i).getString("rfilename");
                if (supportedFile(name)) models.add(resolve(id, revision, name));
            }
            if (models.isEmpty()) throw new IOException("В репозитории нет однофайловых GGUF.");
            return models;
        } finally {
            conn.disconnect();
        }
    }

    void start(int slot, Uri source, boolean allowMetered) {
        Progress previous = progress(slot);
        if (previous != null && previous.active()) throw new IllegalStateException("Загрузка этого файла уже идёт.");
        String name = source.getLastPathSegment();
        if (name == null || !supportedFile(name)) throw new IllegalArgumentException("Нужен обычный однофайловый GGUF.");
        String safe = name.replaceAll("[^A-Za-z0-9._-]", "_");
        String stem = safe.substring(0, Math.min(120, safe.length() - 5));
        String destination = "Bonsai-HF/" + stem + "-" + UUID.randomUUID().toString().substring(0, 8) + ".gguf";
        DownloadManager.Request request = new DownloadManager.Request(source)
                .setTitle(name).setDescription("Bonsai Chat · Hugging Face")
                .setAllowedOverMetered(allowMetered)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, destination);
        long id = manager.enqueue(request);
        String suffix = jobSuffix(slot);
        jobs.edit().putLong("id" + suffix, id).putString("name" + suffix, name).apply();
    }

    Progress progress(int slot) {
        String suffix = jobSuffix(slot);
        long id = jobs.getLong("id" + suffix, -1);
        if (id < 0) return null;
        try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            return new Progress(id, jobs.getString("name" + suffix, "GGUF"),
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                    cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)));
        }
    }

    Uri completed(Progress entry) throws IOException {
        Uri uri = manager.getUriForDownloadedFile(entry.id);
        if (uri == null) throw new IOException("Скачанный файл недоступен.");
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null || stream.read() != 'G' || stream.read() != 'G'
                    || stream.read() != 'U' || stream.read() != 'F') {
                throw new IOException("Загруженное содержимое не является GGUF.");
            }
        }
        return uri;
    }

    void cancel(int slot, Progress entry) {
        Progress current = progress(slot);
        if (current == null || current.id != entry.id || !current.active()) return;
        manager.remove(current.id);
        String suffix = jobSuffix(slot);
        jobs.edit().remove("id" + suffix).remove("name" + suffix).apply();
    }

    static final class Progress {
        final long id;
        final String name;
        final int state, reason;
        final long bytes, total;

        Progress(long id, String name, int state, int reason, long bytes, long total) {
            this.id = id;
            this.name = name;
            this.state = state;
            this.reason = reason;
            this.bytes = bytes;
            this.total = total;
        }

        boolean active() {
            return state == DownloadManager.STATUS_PENDING || state == DownloadManager.STATUS_RUNNING
                    || state == DownloadManager.STATUS_PAUSED;
        }
    }
}
