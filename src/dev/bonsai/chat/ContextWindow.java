package dev.bonsai.chat;

import android.content.Context;

import java.text.NumberFormat;
import java.util.Locale;

final class ContextWindow {
    static final int DEFAULT = 24576;
    static final int MAX_F16 = 65536;
    private static final int[] F16_SIZES = {DEFAULT, 32768, 49152, MAX_F16};
    private static final int[] Q8_SIZES = {DEFAULT, 32768, 49152, MAX_F16, 81920, 98304, 114688};
    private static final String PREFS = "engine_settings";
    private static final String KEY = "context_window";
    private static final String LOW_MEMORY = "low_memory_kv";
    private static final String COMPRESS = "compress_history";

    private ContextWindow() {}

    private static int[] sizes(boolean lowMemory) {
        return lowMemory ? Q8_SIZES : F16_SIZES;
    }

    static int normalize(int window, boolean lowMemory) {
        for (int size : Q8_SIZES) {
            if (size == window) return lowMemory ? window : Math.min(window, MAX_F16);
        }
        return DEFAULT;
    }

    static int indexOf(int window, boolean lowMemory) {
        int selected = normalize(window, lowMemory);
        int[] sizes = sizes(lowMemory);
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] == selected) return i;
        }
        return 0;
    }

    static int at(int index, boolean lowMemory) {
        int[] sizes = sizes(lowMemory);
        return index >= 0 && index < sizes.length ? sizes[index] : DEFAULT;
    }

    static int selected(Context context) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return normalize(prefs.getInt(KEY, DEFAULT), prefs.getBoolean(LOW_MEMORY, false));
    }

    static boolean lowMemory(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(LOW_MEMORY, false);
    }

    static String cacheType(boolean lowMemory) {
        return lowMemory ? "q8_0" : "f16";
    }

    static boolean compress(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(COMPRESS, false);
    }

    static void select(Context context, int index, boolean lowMemory, boolean compress) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY, at(index, lowMemory)).putBoolean(LOW_MEMORY, lowMemory).putBoolean(COMPRESS, compress).apply();
    }

    static String label(int window) {
        return NumberFormat.getIntegerInstance(new Locale("ru", "RU")).format(window)
                .replace('\u00a0', '\u202f');
    }

    static String[] options(boolean lowMemory) {
        int[] sizes = sizes(lowMemory);
        String[] result = new String[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            result[i] = label(sizes[i]) + (sizes[i] == DEFAULT ? " · по умолчанию" : "");
        }
        return result;
    }
}
