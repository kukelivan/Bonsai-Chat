package dev.bonsai.chat;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;

public final class LocalEngineService extends Service {
    static final int START = 1;
    static final int STOP = 2;
    static final int FAILURE = 3;
    private boolean started;
    private final Messenger messenger = new Messenger(new Handler(Looper.getMainLooper(), this::handle));
    static native int runServer(String[] args, String[] settings, String logPath, String libraryPath);

    @Override public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        Process.killProcess(Process.myPid());
    }

    private boolean handle(Message message) {
        if (message.what == STOP) {
            Process.killProcess(Process.myPid());
            return true;
        }
        if (message.what != START || started) return false;
        started = true;
        Bundle options = message.getData();
        Messenger result = message.replyTo;
        new Thread(() -> run(options, result), "local-llama").start();
        return true;
    }

    private void run(Bundle options, Messenger result) {
        File log = new File(getFilesDir(), "native-engine.log");
        String failure;
        try (FileOutputStream reset = new FileOutputStream(log)) {
            reset.flush();
        } catch (IOException e) {
            fail(result, "Не удалось открыть журнал движка.");
            return;
        }
        try {
            File dsp = installDsp(this);
            String libraries = getApplicationInfo().nativeLibraryDir;
            System.loadLibrary("bonsai_runner");
            clearCachedModels();
            try (ParcelFileDescriptor model = openModel(options.getString("model"), "model");
                 ParcelFileDescriptor projector = options.containsKey("projector")
                         ? openModel(options.getString("projector"), "projector") : null) {
                String cacheType = ContextWindow.cacheType(options.getBoolean("lowMemory", false));
                ArrayList<String> args = new ArrayList<>(Arrays.asList(
                        "llama-server", "-m", path(model), "--device", "HTP0", "-ngl", "99", "-fa", "on",
                        "-c", Integer.toString(options.getInt("window", ContextWindow.DEFAULT)), "-np", "1", "-b", "256", "-ub", "128",
                        "--no-context-shift", "--spec-type", "none", "--cache-type-k", cacheType, "--cache-type-v", cacheType,
                        "--reasoning", "on", "--reasoning-effort", "xhigh",
                        "--temp", "1", "--top-p", ".95", "--top-k", "20", "--min-p", "0",
                        "--presence-penalty", "0", "--repeat-penalty", "1", "--alias", OpenAiGateway.MODEL, "--host", "127.0.0.1",
                        "--port", Integer.toString(options.getInt("port"))));
                if (projector != null) {
                    args.addAll(Arrays.asList("--mmproj", path(projector), "--no-mmproj-offload"));
                }
                String[] settings = {
                        "ADSP_LIBRARY_PATH", dsp.getAbsolutePath(),
                        "GGML_HEXAGON_LIBHTP_DIR", dsp.getAbsolutePath(),
                        "BONSAI_DEPTH_GROUPS", Integer.toString(options.getInt("depthGroups", 0)),
                        "BONSAI_DEPTH_SKIP_FFN", Integer.toString(options.getInt("depthSkipFfn", 0)),
                        "BONSAI_FFN_QUARTERS", Integer.toString(options.getInt("ffnMode", 0)),
                        "GGML_HEXAGON_MM_SELECT", "2", "GGML_HEXAGON_NHVX", "6",
                        "LLAMA_API_KEY", options.getString("key")
                };
                int code = runServer(args.toArray(new String[0]), settings, log.getAbsolutePath(), libraries);
                failure = "Движок завершился с кодом " + code + ". Подробности в логах.";
            }
        } catch (Exception | LinkageError e) {
            failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
        fail(result, failure);
    }

    private static void fail(Messenger result, String failure) {
        if (result == null) return;
        Bundle details = new Bundle();
        details.putString("failure", failure);
        Message message = Message.obtain(null, FAILURE);
        message.setData(details);
        try {
            result.send(message);
        } catch (RemoteException ignored) {
            // The chat process is no longer waiting for this result.
        }
    }

    static File installDsp(android.content.Context context) throws IOException {
        File target = new File(context.getFilesDir(), "libggml-htp-v81.so");
        File staged = File.createTempFile("htp-v81-", ".tmp", context.getFilesDir());
        try {
            try (InputStream source = context.getAssets().open("libggml-htp-v81.so");
                 FileOutputStream output = new FileOutputStream(staged)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = source.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            if (!staged.renameTo(target)) throw new IOException("Не удалось подготовить модуль Hexagon.");
        } finally {
            staged.delete();
        }
        return target.getParentFile();
    }

    private void clearCachedModels() {
        new File(getCacheDir(), "noroot-model.gguf").delete();
        new File(getCacheDir(), "noroot-projector.gguf").delete();
    }

    private ParcelFileDescriptor openModel(String source, String role) throws Exception {
        ParcelFileDescriptor file = getContentResolver().openFileDescriptor(Uri.parse(source), "r");
        if (file == null) throw new IOException("Файл GGUF недоступен.");
        try {
            validateMagic(file);
            try {
                Os.lseek(file.getFileDescriptor(), 0, OsConstants.SEEK_SET);
                return ParcelFileDescriptor.open(new File(path(file)), ParcelFileDescriptor.MODE_READ_ONLY);
            } catch (IOException | ErrnoException unreadablePath) {
                // Some document providers grant a descriptor which cannot be reopened by llama.cpp.
                File local = new File(getCacheDir(), "noroot-" + role + ".gguf");
                if (file.getStatSize() > getCacheDir().getUsableSpace()) {
                    throw new IOException("Недостаточно места для временной копии GGUF.");
                }
                try (InputStream input = getContentResolver().openInputStream(Uri.parse(source));
                     FileOutputStream output = new FileOutputStream(local)) {
                    if (input == null) throw new IOException("Не удалось прочитать GGUF.");
                    byte[] buffer = new byte[1024 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    return ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            }
        } finally {
            file.close();
        }
    }

    private static void validateMagic(ParcelFileDescriptor file) throws Exception {
        byte[] magic = new byte[4];
        int offset = 0;
        while (offset < magic.length) {
            int read = Os.read(file.getFileDescriptor(), magic, offset, magic.length - offset);
            if (read <= 0) break;
            offset += read;
        }
        if (!Arrays.equals(magic, new byte[]{'G', 'G', 'U', 'F'})) {
            throw new IOException("Выбранный файл не является GGUF.");
        }
    }

    private static String path(ParcelFileDescriptor file) {
        return "/proc/self/fd/" + file.getFd();
    }
}
