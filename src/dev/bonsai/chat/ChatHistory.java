package dev.bonsai.chat;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ChatHistory extends SQLiteOpenHelper {
    private static final int DIMENSIONS = 512;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    ChatHistory(Context context) {
        super(context, "chats.db", null, 2);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE chats (id INTEGER PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE messages (chat INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE,"
                + " position INTEGER NOT NULL, payload TEXT NOT NULL, vector BLOB NOT NULL, PRIMARY KEY(chat, position))");
        createSummaries(db);
    }

    private static void createSummaries(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE summaries (chat INTEGER PRIMARY KEY REFERENCES chats(id) ON DELETE CASCADE,"
                + " covered INTEGER NOT NULL, note TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion == 1 && newVersion == 2) createSummaries(db);
        else throw new IllegalStateException("Unsupported chat database migration");
    }

    HistoryCompactor.State readSummary(long chat) {
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT covered,note FROM summaries WHERE chat=?", args(chat))) {
            return rows.moveToFirst() ? new HistoryCompactor.State(rows.getInt(0), rows.getString(1)) : null;
        }
    }

    void saveSummary(long chat, HistoryCompactor.State state) {
        ContentValues row = new ContentValues();
        row.put("chat", chat);
        row.put("covered", state.covered);
        row.put("note", state.note);
        if (getWritableDatabase().insertWithOnConflict("summaries", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("Не удалось сохранить сводку контекста.");
        }
    }

    void importLegacy(JSONArray messages) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (DatabaseUtils.queryNumEntries(db, "chats") == 0) {
                long id = create();
                for (int i = 0; i < messages.length(); i++) insert(db, id, i, messages.getJSONObject(i));
                touch(db, id, messages.optJSONObject(0));
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    long create() {
        ContentValues row = new ContentValues();
        row.put("title", "Новый чат");
        row.put("updated", System.currentTimeMillis());
        return getWritableDatabase().insertOrThrow("chats", null, row);
    }

    long activeOrLatest(long preferred) {
        return DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT COALESCE((SELECT id FROM chats WHERE id=?),"
                        + "(SELECT id FROM chats ORDER BY updated DESC,id DESC LIMIT 1))",
                args(preferred));
    }

    long delete(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("chats", "id=?", args(id));
            long next;
            try (Cursor rows = db.rawQuery("SELECT id FROM chats ORDER BY updated DESC,id DESC LIMIT 1", null)) {
                next = rows.moveToNext() ? rows.getLong(0) : create();
            }
            db.setTransactionSuccessful();
            return next;
        } finally {
            db.endTransaction();
        }
    }

    JSONArray read(long id) throws JSONException {
        JSONArray result = new JSONArray();
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT payload FROM messages WHERE chat=? ORDER BY position", args(id))) {
            while (rows.moveToNext()) result.put(new JSONObject(rows.getString(0)));
        }
        return result;
    }

    void startTurn(long id, int position, JSONObject prompt, JSONObject reply) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.insertOrThrow("messages", null, messageRow(id, position, prompt));
            db.insertOrThrow("messages", null, messageRow(id, position + 1, reply));
            touch(db, id, position == 0 ? prompt : null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void saveReply(long id, int position, JSONObject reply) {
        int updated = getWritableDatabase().update("messages", messageRow(id, position, reply),
                "chat=? AND position=?", new String[]{Long.toString(id), Integer.toString(position)});
        if (updated != 1) throw new IllegalStateException("Ответ не найден в истории.");
    }

    private void insert(SQLiteDatabase db, long id, int position, JSONObject message) {
        db.insertOrThrow("messages", null, messageRow(id, position, message));
    }

    private static ContentValues messageRow(long id, int position, JSONObject message) {
        ContentValues row = new ContentValues();
        row.put("chat", id);
        row.put("position", position);
        row.put("payload", message.toString());
        ByteBuffer bytes = ByteBuffer.allocate(DIMENSIONS * Float.BYTES);
        for (float value : vector(message.optString("content"))) bytes.putFloat(value);
        row.put("vector", bytes.array());
        return row;
    }

    private void touch(SQLiteDatabase db, long id, JSONObject first) {
        ContentValues row = new ContentValues();
        row.put("updated", System.currentTimeMillis());
        if (first != null) {
            String title = first.optString("content").trim().replaceAll("\\s+", " ");
            int end = title.offsetByCodePoints(0, Math.min(64, title.codePointCount(0, title.length())));
            if (end > 0) row.put("title", title.substring(0, end) + (end < title.length() ? "…" : ""));
        }
        db.update("chats", row, "id=?", args(id));
    }

    List<Chat> list(String query) {
        SQLiteDatabase db = getReadableDatabase();
        float[] target = vector(query);
        List<Chat> result = new ArrayList<>();
        try (Cursor rows = db.rawQuery("SELECT id,title FROM chats ORDER BY updated DESC,id DESC", null)) {
            while (rows.moveToNext()) {
                result.add(new Chat(rows.getLong(0), rows.getString(1)));
            }
        }
        if (!WORD.matcher(query).find()) return result;
        java.util.Map<Long, Chat> byId = new java.util.HashMap<>();
        for (Chat chat : result) byId.put(chat.id, chat);
        try (Cursor rows = db.rawQuery("SELECT chat,position,vector FROM messages", null)) {
            while (rows.moveToNext()) {
                Chat chat = byId.get(rows.getLong(0));
                if (chat == null) continue;
                ByteBuffer bytes = ByteBuffer.wrap(rows.getBlob(2));
                float score = 0;
                for (float value : target) score += value * bytes.getFloat();
                if (score > chat.score) {
                    chat.score = score;
                    chat.position = rows.getInt(1);
                }
            }
        }
        result.removeIf(chat -> chat.score < 0.06f);
        result.sort(Comparator.comparingDouble((Chat chat) -> chat.score).reversed());
        // Load payloads only for displayed hits; they can contain large image attachments.
        if (result.size() > 50) result.subList(50, result.size()).clear();
        for (Chat hit : result) {
            try (Cursor row = db.rawQuery("SELECT payload FROM messages WHERE chat=? AND position=?",
                    new String[]{Long.toString(hit.id), Integer.toString(hit.position)})) {
                if (row.moveToFirst()) {
                    String content = new JSONObject(row.getString(0)).optString("content");
                    hit.snippet = snippet(content, query);
                }
            } catch (JSONException e) {
                throw new IllegalStateException("Не удалось прочитать сообщение.", e);
            }
        }
        return result;
    }

    private static String snippet(String content, String query) {
        String text = content.trim().replaceAll("\\s+", " ");
        if (text.codePointCount(0, text.length()) <= 200) return text;
        java.util.Set<String> terms = new java.util.HashSet<>();
        Matcher words = WORD.matcher(query.toLowerCase(Locale.ROOT));
        while (words.find()) terms.add(words.group());
        int anchor = 0;
        words = WORD.matcher(text);
        while (words.find()) {
            if (terms.contains(words.group().toLowerCase(Locale.ROOT))) {
                anchor = words.start();
                break;
            }
        }
        int start = text.offsetByCodePoints(anchor, -Math.min(55, text.codePointCount(0, anchor)));
        int end = text.offsetByCodePoints(start, Math.min(200, text.codePointCount(start, text.length())));
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }

    private static float[] vector(String text) {
        float[] counts = new float[DIMENSIONS];
        Matcher words = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (words.find()) {
            int hash = words.group().hashCode();
            hash ^= hash >>> 16;
            counts[hash & (DIMENSIONS - 1)] += (hash & DIMENSIONS) == 0 ? 1 : -1;
        }
        double norm = 0;
        for (int i = 0; i < counts.length; i++) {
            counts[i] = Math.copySign((float) Math.sqrt(Math.abs(counts[i])), counts[i]);
            norm += counts[i] * counts[i];
        }
        if (norm > 0) {
            float length = (float) Math.sqrt(norm);
            for (int i = 0; i < counts.length; i++) counts[i] /= length;
        }
        return counts;
    }

    private static String[] args(long id) {
        return new String[]{Long.toString(id)};
    }

    static final class Chat {
        final long id;
        final String title;
        float score;
        int position = -1;
        String snippet = "";

        Chat(long id, String title) {
            this.id = id;
            this.title = title;
        }
    }
}
