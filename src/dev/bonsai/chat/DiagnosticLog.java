package dev.bonsai.chat;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

final class DiagnosticLog {
    private static final int VISIBLE_BYTES = 48 * 1024;
    private static final int MAX_BYTES = 192 * 1024;
    private final File file;
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    DiagnosticLog(File file) {
        this.file = file;
    }

    void event(String message) {
        append("Приложение", message);
    }

    Thread capture(Process process, String secret) {
        Thread reader = new Thread(() -> {
            try (BufferedReader stream = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = stream.readLine()) != null) {
                    append("Движок", line.replace(secret, "[скрыто]"));
                }
            } catch (IOException e) {
                event("Поток журнала движка закрыт · " + e.getClass().getSimpleName());
            }
        }, "engine-log");
        reader.setDaemon(true);
        reader.start();
        return reader;
    }

    private synchronized void append(String source, String line) {
        if (line.length() > 4096) line = line.substring(0, 4096) + "…";
        String entry = time.format(new Date()) + "  " + source + "  " + line + "\n";
        byte[] bytes = entry.getBytes(StandardCharsets.UTF_8);
        try {
            if (file.length() + bytes.length > MAX_BYTES) {
                byte[] recent = tail(VISIBLE_BYTES);
                try (FileOutputStream output = new FileOutputStream(file)) {
                    output.write(recent);
                }
            }
            try (FileOutputStream output = new FileOutputStream(file, true)) {
                output.write(bytes);
            }
        } catch (IOException ignored) {
            // Diagnostics must not interrupt model loading or generation.
        }
    }

    synchronized String snapshot() {
        try {
            return new String(tail(VISIBLE_BYTES), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private byte[] tail(int limit) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long length = input.length();
            long start = Math.max(0, length - limit);
            boolean partialLine = false;
            if (start != 0) {
                input.seek(start - 1);
                partialLine = input.read() != '\n';
            }
            byte[] recent = new byte[(int) (length - start)];
            input.readFully(recent);
            if (partialLine) {
                for (int i = 0; i + 1 < recent.length; i++) {
                    if (recent[i] == '\n') return Arrays.copyOfRange(recent, i + 1, recent.length);
                }
            }
            return recent;
        }
    }
}
