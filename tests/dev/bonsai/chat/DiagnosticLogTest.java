package dev.bonsai.chat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class DiagnosticLogTest {
    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected.length() + " characters, received " + actual.length());
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("bonsai-log-test-", ".txt");
        DiagnosticLog log = new DiagnosticLog(file.toFile());
        int limit = 48 * 1024;
        String line = "x".repeat(limit * 2);
        try {
            expect("", log.snapshot());
            Files.writeString(file, "первая\nвторая\n");
            expect("первая\nвторая\n", log.snapshot());

            Files.writeString(file, line);
            expect("x".repeat(limit), log.snapshot());
            Files.writeString(file, "\n", StandardOpenOption.APPEND);
            expect("x".repeat(limit - 1) + "\n", log.snapshot());
            Files.writeString(file, "следующая строка\n", StandardOpenOption.APPEND);
            expect("следующая строка\n", log.snapshot());

            Files.writeString(file, "prefix\n" + "k".repeat(limit));
            expect("k".repeat(limit), log.snapshot());
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
