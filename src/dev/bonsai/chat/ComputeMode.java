package dev.bonsai.chat;

import android.content.Context;

enum ComputeMode {
    FULL("Полный расчёт", 0, 0, 0),
    SKIP_12("Пропуск 12 FFN из 64", 1, 0, 0),
    SKIP_24("Пропуск 24 FFN из 64", 2, 0, 0),
    SKIP_36("Пропуск 36 FFN из 64", 3, 0, 0),
    DEPTH_32("Глубина 32 из 64 блоков", 0, 8, 0),
    DEPTH_24("Глубина 24 из 64 блоков", 0, 6, 0),
    DEPTH_16("Глубина 16 из 64 блоков", 0, 4, 0),
    DEPTH_12("Глубина 12 из 64 блоков", 0, 3, 0),
    DEPTH_12_SKIP_4("12 блоков, пропуск 4 FFN", 0, 3, 4),
    DEPTH_12_SKIP_8("12 блоков, пропуск 8 FFN", 0, 3, 8);

    private final String label;
    final int ffnQuarters;
    final int depthGroups;
    final int depthSkipFfn;

    ComputeMode(String label, int ffnQuarters, int depthGroups, int depthSkipFfn) {
        this.label = label;
        this.ffnQuarters = ffnQuarters;
        this.depthGroups = depthGroups;
        this.depthSkipFfn = depthSkipFfn;
    }

    static ComputeMode selected(Context context) {
        if (!BuildProfile.SPEED_MODES) return FULL;
        String saved = context.getSharedPreferences("engine_settings", Context.MODE_PRIVATE)
                .getString("compute_mode", FULL.name());
        for (ComputeMode mode : values()) {
            if (mode.name().equals(saved)) return mode;
        }
        return FULL;
    }

    void save(Context context) {
        context.getSharedPreferences("engine_settings", Context.MODE_PRIVATE)
                .edit().putString("compute_mode", name()).apply();
    }

    @Override public String toString() { return label; }
}
