package dev.bonsai.chat;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.SharedPreferences;
import java.util.Set;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewTreeObserver;
import android.view.MotionEvent;
import android.view.inputmethod.InputMethodManager;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ChatActivity extends Activity {
    private static final int PAPER = Color.rgb(17, 24, 22);
    private static final int PANEL = Color.rgb(32, 45, 40);
    private static final int INK = Color.rgb(233, 241, 235);
    private static final int SOFT = Color.rgb(172, 193, 184);
    private static final int ACCENT = Color.rgb(174, 231, 154);
    private static final int PICK_IMAGE = 110;
    private static final int PICK_MODEL = 120;
    private static final String[] MODEL_LABELS = {"Основной GGUF", "Проектор изображений"};
    private static final int IMAGE_BYTES = 250_000;
    private static final String HISTORY = "messages";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Engine engine;
    private HubModels hubModels;
    private JSONArray messages;
    private TextView status, contextBudget;
    private Button apiButton;
    private OpenAiGateway api;
    private boolean loadingModel, destroying;
    private static final int REQUEST_NOTIFICATIONS = 180;
    private LinearLayout logsPage;
    private ScrollView logScroll;
    private TextView logText;
    private Button copyLogs;
    private String displayedLogs = "";
    private boolean resumed, readingLogs;
    private final ExecutorService logReader = Executors.newSingleThreadExecutor();
    private final Runnable refreshLogs = this::refreshLogPage;
    private Runnable pendingBudget;
    private volatile int budgetRevision;
    private LinearLayout transcript;
    private EditText input;
    private Button load, unload, send, stop, historyButton, jump;
    private Generation activeGeneration;
    private LinearLayout chatPage, historyPage, chatList;
    private EditText search;
    private ChatHistory history;
    private LinearLayout toolsPage;
    private Button toolsButton, filesButton;
    private SharedPreferences toolSettings;
    private long chatId;
    private ViewTreeObserver.OnPreDrawListener pendingBottom;
    private int searchRevision;
    private boolean reading, touchingTranscript;
    private ScrollView scroll;
    private Button pickImage, removeImage;
    private LinearLayout attachmentBar;
    private ImageView imagePreview;
    private String attachment = "";
    private boolean decodingImage, preparingVision;
    private boolean ready, switching, generating, unloading;
    private volatile boolean closing;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        engine = new Engine(getApplicationContext());
        engine.setOnModelLost(() -> {
            if (closing || destroying) return;
            ready = false;
            if (!switching) status.setText("Движок остановлен. Загрузите модель заново.");
            controls();
            syncBackgroundSession();
        });
        hubModels = new HubModels(getApplicationContext());
        history = new ChatHistory(this);
        toolSettings = getSharedPreferences("tools", MODE_PRIVATE);
        try {
            history.importLegacy(new JSONArray(getPreferences(0).getString(HISTORY, "[]")));
            getPreferences(0).edit().remove(HISTORY).apply();
            chatId = history.activeOrLatest(getPreferences(0).getLong("active_chat", -1));
            messages = history.read(chatId);
        } catch (Exception e) {
            messages = new JSONArray();
            Toast.makeText(this, "Не удалось открыть историю: " + error(e), Toast.LENGTH_LONG).show();
        }
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        LinearLayout page = new LinearLayout(this);
        chatPage = page;
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAPER);
        page.setPadding(dp(18), dp(12), dp(18), dp(12));

        LinearLayout navigation = new LinearLayout(this);
        historyButton = button("Чаты", false);
        toolsButton = button("Функции", false);
        toolsButton.setContentDescription("Инструменты");
        Button logsButton = button("Логи", false);
        filesButton = button("Файлы", false);
        filesButton.setContentDescription("Файлы модели");
        filesButton.setOnClickListener(v -> showModelFiles());
        addAction(navigation, historyButton);
        addAction(navigation, filesButton);
        addAction(navigation, toolsButton);
        addAction(navigation, logsButton);
        toolsButton.setOnClickListener(v -> {
            hideKeyboard(input);
            cancelBottom();
            chatPage.setVisibility(View.GONE);
            toolsPage.setVisibility(View.VISIBLE);
        });
        logsButton.setOnClickListener(v -> showLogs());
        page.addView(navigation);

        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        modelRow.setPadding(0, dp(6), 0, dp(4));
        status = label("Модель выгружена", 13, SOFT);
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setOnClickListener(v -> showLogs());
        modelRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        load = button("Загрузить", true);
        unload = button("Выгрузить", false);
        load.setContentDescription("Загрузить модель");
        unload.setContentDescription("Выгрузить модель");
        addModelAction(modelRow, load);
        addModelAction(modelRow, unload);
        page.addView(modelRow);

        scroll = new ScrollView(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    touchingTranscript = true;
                    cancelBottom();
                    reading = true;
                }
                boolean handled = super.dispatchTouchEvent(event);
                if (event.getActionMasked() == MotionEvent.ACTION_UP
                        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    touchingTranscript = false;
                    reading = !nearBottom();
                }
                return handled;
            }
        };
        scroll.setFillViewport(true);
        transcript = new LinearLayout(this);
        transcript.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(transcript);
        transcript.setFocusableInTouchMode(true);
        FrameLayout conversation = new FrameLayout(this);
        conversation.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        jump = button("К последнему сообщению", false);
        FrameLayout.LayoutParams jumpParams = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        jumpParams.bottomMargin = dp(8);
        conversation.addView(jump, jumpParams);
        jump.setVisibility(View.GONE);
        jump.setOnClickListener(v -> bottom());
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (y < oldY && pendingBottom == null) reading = !nearBottom();
            if (nearBottom() && !touchingTranscript) reading = false;
            updateJump();
        });
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int oldHeight = oldB - oldT;
            if (oldHeight > 0 && b - t < oldHeight && !reading
                    && transcript.getHeight() - oldHeight - scroll.getScrollY() <= dp(36)) bottom();
            updateJump();
        });
        page.addView(conversation, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout composer = new LinearLayout(this);
        composer.setGravity(Gravity.BOTTOM);
        composer.setPadding(0, dp(10), 0, 0);
        pickImage = button("+", false);
        pickImage.setTextSize(24);
        pickImage.setPadding(0, 0, 0, 0);
        pickImage.setContentDescription("Прикрепить фото");
        pickImage.setTooltipText("Прикрепить фото");
        LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        pickParams.rightMargin = dp(8);
        composer.addView(pickImage, pickParams);
        input = new EditText(this);
        input.setId(View.generateViewId());
        input.setTextColor(INK);
        input.setHintTextColor(SOFT);
        input.setHint("Сообщение");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextSize(16);
        input.setMaxLines(4);
        input.setBackground(shape(PANEL));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        composer.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        send = button("↑", true);
        send.setTextSize(25);
        send.setPadding(0, 0, 0, 0);
        send.setContentDescription("Отправить сообщение");
        send.setTooltipText("Отправить");
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        sendParams.leftMargin = dp(8);
        composer.addView(send, sendParams);
        attachmentBar = new LinearLayout(this);
        attachmentBar.setGravity(Gravity.CENTER_VERTICAL);
        imagePreview = new ImageView(this);
        imagePreview.setContentDescription("Прикреплённое фото");
        imagePreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        attachmentBar.addView(imagePreview, new LinearLayout.LayoutParams(dp(54), dp(44)));
        stop = button("■", true);
        stop.setTextSize(16);
        stop.setPadding(0, 0, 0, 0);
        stop.setContentDescription("Остановить генерацию");
        stop.setTooltipText("Остановить");
        LinearLayout.LayoutParams stopParams = new LinearLayout.LayoutParams(sendParams);
        composer.addView(stop, stopParams);
        stop.setOnClickListener(v -> {
            Generation generation = activeGeneration;
            if (generation == null || !generation.cancel()) return;
            status.setText("Останавливаю ответ…");
            controls();
        });
        removeImage = button("Убрать фото", false);
        attachmentBar.addView(removeImage, new LinearLayout.LayoutParams(-2, -2));
        page.addView(attachmentBar);
        contextBudget = label("", 13, SOFT);
        contextBudget.setPadding(0, dp(7), 0, dp(7));
        contextBudget.setTooltipText("Настроить окно и режим памяти");
        contextBudget.setOnClickListener(v -> showContextSettings());
        LinearLayout contextRow = new LinearLayout(this);
        contextRow.setGravity(Gravity.CENTER_VERTICAL);
        contextRow.addView(contextBudget, new LinearLayout.LayoutParams(0, -2, 1));
        apiButton = button("API", false);
        apiButton.setContentDescription("Локальный OpenAI API");
        apiButton.setOnClickListener(v -> showApiServer());
        LinearLayout.LayoutParams apiParams = new LinearLayout.LayoutParams(-2, -2);
        apiParams.setMarginStart(dp(6));
        contextRow.addView(apiButton, apiParams);
        page.addView(contextRow);
        page.addView(composer);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { refreshBudget(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        pickImage.setOnClickListener(v -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("image/*");
            startActivityForResult(picker, PICK_IMAGE);
        });
        removeImage.setOnClickListener(v -> setAttachment(""));
        setAttachment("");
        FrameLayout root = new FrameLayout(this);
        root.addView(chatPage, new FrameLayout.LayoutParams(-1, -1));
        historyPage = buildHistoryPage();
        historyPage.setVisibility(View.GONE);
        root.addView(historyPage, new FrameLayout.LayoutParams(-1, -1));
        toolsPage = buildToolsPage();
        toolsPage.setVisibility(View.GONE);
        root.addView(toolsPage, new FrameLayout.LayoutParams(-1, -1));
        logsPage = buildLogsPage();
        logsPage.setVisibility(View.GONE);
        root.addView(logsPage, new FrameLayout.LayoutParams(-1, -1));
        root.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            android.view.WindowInsets insets = root.getRootWindowInsets();
            boolean keyboard = input.hasFocus();
            if (android.os.Build.VERSION.SDK_INT >= 30 && insets != null) {
                keyboard = insets.isVisible(android.view.WindowInsets.Type.ime());
            }
            boolean compact = keyboard && b - t < dp(360);
            modelRow.setVisibility(compact ? View.GONE : View.VISIBLE);
            contextRow.setVisibility(compact ? View.GONE : View.VISIBLE);
            int lines = compact ? 2 : 4;
            if (input.getMaxLines() != lines) input.setMaxLines(lines);
        });
        setContentView(root);
        load.setOnClickListener(v -> loadModel());
        unload.setOnClickListener(v -> unloadModel());
        send.setOnClickListener(v -> sendMessage());
        historyButton.setOnClickListener(v -> showHistory());
        controls();
        renderChat();
    }

    private void showModelFiles() {
        String[] choices = new String[MODEL_LABELS.length];
        for (int i = 0; i < choices.length; i++) {
            choices[i] = MODEL_LABELS[i] + (engine.file(i) == null ? " · не выбран" : " · выбран");
        }
        new android.app.AlertDialog.Builder(this).setTitle("Файлы модели")
                .setItems(choices, (dialog, index) -> showFileOptions(index))
                .setNegativeButton("Закрыть", null).show();
    }

    private void showFileOptions(int index) {
        java.util.List<String> titles = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        titles.add("Выбрать файл на телефоне");
        actions.add(() -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("*/*");
            picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(picker, PICK_MODEL + index);
        });
        titles.add("Скачать с Hugging Face");
        actions.add(() -> showHubSources(index));
        if (hubModels.progress(index) != null) {
            titles.add("Показать загрузку Hugging Face");
            actions.add(() -> showHubProgress(index));
        }
        if (engine.file(index) != null) {
            titles.add("Снять выбор");
            actions.add(() -> saveModelFile(index, null));
        }
        new android.app.AlertDialog.Builder(this).setTitle(MODEL_LABELS[index])
                .setItems(titles.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .setNegativeButton("Назад", (dialog, which) -> showModelFiles()).show();
    }

    private void showHubSources(int index) {
        HubModels.Progress entry = hubModels.progress(index);
        if (entry != null && entry.active()) {
            showHubProgress(index);
            return;
        }
        String[] choices = {"Официальный файл Bonsai 2.5", "Открыть репозиторий", "Вставить ссылку на GGUF"};
        new android.app.AlertDialog.Builder(this).setTitle("Hugging Face")
                .setItems(choices, (dialog, which) -> {
                    if (which == 0) confirmHubDownload(index, HubModels.official(index));
                    else askHubAddress(index, which == 2);
                }).setNegativeButton("Назад", (dialog, which) -> showFileOptions(index)).show();
    }

    private void askHubAddress(int index, boolean direct) {
        EditText address = new EditText(this);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint(direct ? "https://huggingface.co/…/файл.gguf" : "автор/репозиторий");
        LinearLayout form = new LinearLayout(this);
        form.setPadding(dp(20), 0, dp(20), 0);
        form.addView(address, new LinearLayout.LayoutParams(-1, -2));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(direct ? "Ссылка на GGUF" : "Публичный репозиторий")
                .setView(form).setNegativeButton("Отмена", null)
                .setPositiveButton(direct ? "Далее" : "Найти GGUF", null).create();
        dialog.show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String text = address.getText().toString();
                if (direct) {
                    Uri uri = HubModels.fileLink(text);
                    dialog.dismiss();
                    confirmHubDownload(index, uri);
                    return;
                }
                String id = HubModels.repo(text);
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                logReader.execute(() -> {
                    try {
                        java.util.List<Uri> files = HubModels.list(id);
                        runOnUiThread(() -> {
                            if (!dialog.isShowing() || closing) return;
                            dialog.dismiss();
                            String[] names = new String[files.size()];
                            for (int i = 0; i < names.length; i++) {
                                java.util.List<String> path = files.get(i).getPathSegments();
                                names[i] = android.text.TextUtils.join("/", path.subList(4, path.size()));
                            }
                            new android.app.AlertDialog.Builder(this).setTitle("Выберите GGUF")
                                    .setItems(names, (d, selected) -> confirmHubDownload(index, files.get(selected)))
                                    .setNegativeButton("Отмена", null).show();
                        });
                    } catch (Exception e) {
                        runOnUiThread(() -> {
                            if (!dialog.isShowing() || closing) return;
                            address.setError(error(e));
                            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        });
                    }
                });
            } catch (IllegalArgumentException e) {
                address.setError(e.getMessage());
            }
        });
    }

    private void confirmHubDownload(int index, Uri uri) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(10), dp(20), dp(6));
        form.addView(label(uri.getLastPathSegment(), 16, INK));
        form.addView(label("Загрузки → Bonsai-HF", 13, SOFT));
        CheckBox metered = new CheckBox(this);
        metered.setText("Разрешить лимитную сеть");
        form.addView(metered);
        new android.app.AlertDialog.Builder(this).setTitle("Скачать файл")
                .setView(form).setNegativeButton("Отмена", null)
                .setPositiveButton("Скачать", (dialog, which) -> {
                    try {
                        hubModels.start(index, uri, metered.isChecked());
                        showHubProgress(index);
                    } catch (RuntimeException e) {
                        Toast.makeText(this, error(e), Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    private void showHubProgress(int index) {
        if (hubModels.progress(index) == null) return;
        TextView details = label("", 16, INK);
        details.setPadding(dp(20), dp(12), dp(20), dp(8));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this).setTitle("Загрузка Hugging Face")
                .setView(details).setNegativeButton("Закрыть", null)
                .setPositiveButton("Использовать", null)
                .setNeutralButton("Отменить загрузку", null).create();
        dialog.show();
        Button use = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        Button cancel = dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL);
        Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing() || closing) return;
                HubModels.Progress entry = hubModels.progress(index);
                if (entry == null) {
                    dialog.dismiss();
                    return;
                }
                boolean complete = entry.state == android.app.DownloadManager.STATUS_SUCCESSFUL;
                use.setVisibility(complete ? View.VISIBLE : View.GONE);
                cancel.setVisibility(entry.active() ? View.VISIBLE : View.GONE);
                String state;
                if (complete) state = "Файл скачан";
                else if (entry.state == android.app.DownloadManager.STATUS_FAILED) {
                    state = entry.reason == android.app.DownloadManager.ERROR_INSUFFICIENT_SPACE
                            ? "Недостаточно места" : "Загрузка не удалась · код " + entry.reason;
                } else if (entry.state == android.app.DownloadManager.STATUS_PAUSED) state = "Ожидает подключения";
                else if (entry.state == android.app.DownloadManager.STATUS_PENDING) state = "В очереди";
                else state = "Скачивается";
                String bytes = android.text.format.Formatter.formatShortFileSize(ChatActivity.this, entry.bytes);
                if (entry.total > 0) {
                    bytes += " / " + android.text.format.Formatter.formatShortFileSize(ChatActivity.this, entry.total)
                            + " · " + Math.min(100, Math.round(entry.bytes * 100.0 / entry.total)) + "%";
                }
                details.setText(entry.name + "\n\n" + state + " · " + bytes);
                if (entry.active()) details.postDelayed(this, 1000);
            }
        };
        use.setOnClickListener(v -> {
            HubModels.Progress entry = hubModels.progress(index);
            if (entry == null || entry.state != android.app.DownloadManager.STATUS_SUCCESSFUL || ready || switching) return;
            use.setEnabled(false);
            logReader.execute(() -> {
                try {
                    Uri uri = hubModels.completed(entry);
                    runOnUiThread(() -> {
                        if (!dialog.isShowing() || closing || ready || switching) return;
                        saveModelFile(index, uri);
                        status.setText("Файл скачан и выбран · нажмите «Загрузить»");
                        dialog.dismiss();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (!dialog.isShowing() || closing) return;
                        use.setEnabled(true);
                        details.setText(error(e));
                    });
                }
            });
        });
        cancel.setOnClickListener(v -> {
            HubModels.Progress entry = hubModels.progress(index);
            if (entry == null) return;
            hubModels.cancel(index, entry);
            dialog.dismiss();
        });
        dialog.setOnDismissListener(d -> details.removeCallbacks(refresh));
        refresh.run();
    }

    private void saveModelFile(int index, Uri uri) {
        Uri old = engine.file(index);
        engine.selectFile(index, uri);
        if (old == null || old.equals(uri)) return;
        for (int i = 0; i < MODEL_LABELS.length; i++) {
            if (old.equals(engine.file(i))) return;
        }
        try {
            getContentResolver().releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Previous access may already have been revoked by Android.
        }
    }

    private void loadModel() {
        if (!engine.hasModel()) {
            showModelFiles();
            return;
        }
        int window = ContextWindow.selected(this);
        boolean lowMemory = ContextWindow.lowMemory(this);
        switching = true;
        loadingModel = true;
        status.setText("Загружаю модель · окно " + ContextWindow.label(window));
        controls();
        syncBackgroundSession();
        worker.execute(() -> {
            String result = null;
            boolean loaded = false;
            try {
                engine.diagnostics().event("Запрошена загрузка модели · окно " + window);
                engine.load(window, lowMemory);
                if (closing) engine.unload();
                else loaded = true;
            } catch (Exception e) {
                result = error(e);
                engine.diagnostics().event("Ошибка загрузки · " + result);
                try { engine.unload(); } catch (Exception ignored) { }
            }
            boolean success = loaded;
            String failure = result;
            runOnUiThread(() -> {
                if (closing || destroying) return;
                ready = success && engine.isRunning();
                loadingModel = false;
                switching = false;
                status.setText(ready ? engine.loadedStatus() : (failure == null ? "Движок остановлен." : failure));
                if (!ready && window > ContextWindow.MAX_F16) {
                    Toast.makeText(this, "Не удалось запустить большое окно. Попробуйте меньший размер в настройках.",
                            Toast.LENGTH_LONG).show();
                }
                controls();
                syncBackgroundSession();
            });
        });
    }

    private void unloadModel() {
        unloading = true;
        switching = true;
        status.setText("Выгружаю модель…");
        controls();
        new Thread(() -> {
            String result = null;
            try {
                engine.diagnostics().event("Запрошена выгрузка модели");
                engine.unload();
            } catch (Exception e) {
                result = error(e);
                engine.diagnostics().event("Ошибка выгрузки · " + e.getClass().getSimpleName());
            }
            String failure = result;
            boolean running = engine.isRunning();
            runOnUiThread(() -> {
                if (closing) return;
                ready = running;
                unloading = false;
                switching = false;
                status.setText(failure == null ? "Модель выгружена" : failure);
                controls();
                syncBackgroundSession();
            });
        }, "model-unload").start();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode >= PICK_MODEL && requestCode < PICK_MODEL + MODEL_LABELS.length) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
            try {
                Uri uri = data.getData();
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                saveModelFile(requestCode - PICK_MODEL, uri);
                status.setText("Файл выбран · нажмите «Загрузить»");
            } catch (SecurityException e) {
                Toast.makeText(this, "Android не сохранил доступ. Выберите локальный файл.", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        decodingImage = true;
        controls();
        worker.execute(() -> {
            String image = "";
            String failure = "";
            try {
                Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri),
                        (decoder, info, source) -> {
                            int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                            double scale = Math.min(1.0, 1024.0 / Math.max(width, height));
                            decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
                            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        });
                try (ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                    for (int quality = 88; quality >= 40; quality -= 12) {
                        buffer.reset();
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer)) break;
                        if (buffer.size() <= IMAGE_BYTES) {
                            image = Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP);
                            break;
                        }
                    }
                } finally {
                    bitmap.recycle();
                }
                if (image.isEmpty()) throw new IOException("Не удалось подготовить фото.");
            } catch (Exception e) {
                failure = error(e);
            }
            String result = image;
            String detail = failure;
            runOnUiThread(() -> {
                if (closing) return;
                decodingImage = false;
                if (!result.isEmpty()) setAttachment(result);
                else Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
                controls();
            });
        });
    }

    private Bitmap thumbnail(String image) {
        byte[] bytes = Base64.decode(image, Base64.NO_WRAP);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 4;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private void setAttachment(String image) {
        attachment = image;
        imagePreview.setImageBitmap(image.isEmpty() ? null : thumbnail(image));
        attachmentBar.setVisibility(image.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private final class Generation {
        final long chat;
        final int replyPosition;
        final long sentAt = SystemClock.elapsedRealtime();
        final StringBuilder text = new StringBuilder();
        final StringBuilder reasoning = new StringBuilder();
        long firstTokenMs = -1;
        long lastCheckpoint = sentAt;
        private volatile boolean cancelled;
        private boolean done;
        private HttpURLConnection connection;

        Generation(long chat, int replyPosition) {
            this.chat = chat;
            this.replyPosition = replyPosition;
        }

        synchronized void attach(HttpURLConnection conn) throws IOException {
            check();
            connection = conn;
        }

        synchronized void detach() {
            connection = null;
        }

        synchronized boolean cancel() {
            if (cancelled || done) return false;
            cancelled = true;
            HttpURLConnection conn = connection;
            if (conn != null) new Thread(conn::disconnect, "cancel-completion").start();
            return true;
        }

        synchronized void finish() throws IOException {
            check();
            done = true;
        }

        void check() throws IOException {
            if (cancelled || closing) throw new IOException("Ответ прерван.");
        }

        void resetRound() {
            text.setLength(0);
            reasoning.setLength(0);
        }

        JSONObject partial() throws Exception {
            return stamp(message("assistant", text.toString(), reasoning.toString())
                    .put("finish_reason", "interrupted"));
        }

        JSONObject stamp(JSONObject reply) throws Exception {
            if (firstTokenMs >= 0) reply.put("first_token_ms", firstTokenMs);
            return reply;
        }
    }

    private void sendMessage() {
        String typed = input.getText().toString().trim();
        String image = attachment;
        if (typed.isEmpty() && image.isEmpty()) return;
        String prompt = typed.isEmpty() ? "Опиши изображение." : typed;
        generating = true;
        preparingVision = !engine.hasVision() && (!image.isEmpty() || containsImages());
        Generation generation = new Generation(chatId, messages.length() + 1);
        activeGeneration = generation;
        setAttachment("");
        input.setText("");
        View user = userBubble(prompt, image);
        ReplyView assistant = new ReplyView();
        bottom();
        status.setText("Обрабатываю контекст…");
        controls();
        String snapshot = messages.toString();
        Set<ChatTools.Tool> enabled = ChatTools.enabled(toolSettings);
        worker.execute(() -> {
            JSONArray conversation = null;
            boolean persisted = false;
            String failure = null;
            JSONObject reply = null;
            try {
                conversation = new JSONArray(snapshot);
                JSONObject question = message("user", prompt, "");
                if (!image.isEmpty()) question.put("image_jpeg", image);
                reply = generation.partial();
                conversation.put(question).put(reply);
                history.startTurn(generation.chat, generation.replyPosition - 1, question, reply);
                persisted = true;
                generation.check();
                engine.diagnostics().event("Начат запрос · xhigh");
                reply = generation.stamp(complete(conversation, assistant, enabled, generation));
                generation.finish();
                history.saveReply(generation.chat, generation.replyPosition, reply);
                engine.diagnostics().event("Запрос завершён · " + reply.optString("finish_reason")
                        + (reply.has("generated_tokens") ? " · токенов " + reply.optInt("generated_tokens") : ""));
            } catch (Exception e) {
                engine.diagnostics().event(generation.cancelled ? "Генерация остановлена пользователем"
                        : "Ошибка запроса · " + e.getClass().getSimpleName());
                if (!generation.cancelled) failure = error(e);
                if (persisted) {
                    try {
                        reply = generation.partial();
                        history.saveReply(generation.chat, generation.replyPosition, reply);
                    } catch (Exception storageError) {
                        failure = error(storageError);
                    }
                }
            }
            JSONArray saved = persisted ? conversation : null;
            JSONObject result = reply;
            String detail = failure;
            runOnUiThread(() -> {
                if (closing) return;
                activeGeneration = null;
                if (saved != null && result != null) {
                    try {
                        saved.put(generation.replyPosition, result);
                        messages = saved;
                        assistant.finish(result);
                    } catch (org.json.JSONException e) {
                        throw new IllegalStateException(e);
                    }
                } else {
                    transcript.removeView(user);
                    transcript.removeView(assistant.card);
                    if (input.length() == 0) input.setText(typed);
                    if (!image.isEmpty()) setAttachment(image);
                }
                ready = engine.isRunning();
                syncBackgroundSession();
                if (!unloading) status.setText(detail == null ? engine.loadedStatus() : detail);
                generating = false;
                preparingVision = false;
                controls();
            });
        });
    }

    private boolean containsImages() {
        for (int i = 0; i < messages.length(); i++) {
            JSONObject item = messages.optJSONObject(i);
            if (item != null && !item.optString("image_jpeg").isEmpty()) return true;
        }
        return false;
    }

    private JSONArray modelMessages(JSONArray conversation, int count) throws Exception {
        JSONArray chat = new JSONArray();
        for (int i = 0; i < count; i++) {
            JSONObject item = conversation.getJSONObject(i);
            String content = item.optString("content");
            boolean interrupted = "interrupted".equals(item.optString("finish_reason"));
            JSONObject turn = message(item.getString("role"), content,
                    interrupted ? "" : item.optString("reasoning_content"));
            String image = item.optString("image_jpeg");
            if (!image.isEmpty()) {
                turn.put("content", new JSONArray()
                        .put(new JSONObject().put("type", "image_url").put("image_url",
                                new JSONObject().put("url", "data:image/jpeg;base64," + image)))
                        .put(new JSONObject().put("type", "text").put("text", content)));
            }
            chat.put(turn);
        }
        return chat;
    }

    private static JSONObject request(JSONArray chat, JSONArray tools, String toolChoice) throws Exception {
        JSONObject request = new JSONObject().put("messages", chat).put("reasoning_effort", "xhigh")
                .put("cache_prompt", true);
        if (tools.length() > 0) request.put("tools", tools).put("tool_choice", toolChoice);
        return request;
    }

    private int promptTokens(JSONObject body) throws Exception {
        String rendered = engine.json("/apply-template", body, 30_000).getString("prompt");
        return engine.json("/tokenize", new JSONObject().put("content", rendered)
                .put("add_special", true).put("parse_special", true), 30_000).getJSONArray("tokens").length();
    }

    private void showApiServer() {
        if (api != null) {
            String address = api.baseUrl();
            String model = engine.apiAvailable() ? "Модель загружена." : "Загрузите модель, чтобы принимать запросы.";
            new android.app.AlertDialog.Builder(this).setTitle("OpenAI API · включён")
                    .setMessage(address + "\nМодель: " + OpenAiGateway.MODEL + "\nБез ключа доступа. " + model)
                    .setPositiveButton("Копировать URL", (dialog, which) -> copyToClipboard("OpenAI Base URL", address))
                    .setNegativeButton("Остановить", (dialog, which) -> stopApi())
                    .setNeutralButton("Закрыть", null).show();
            return;
        }

        SharedPreferences saved = getSharedPreferences("local_api", MODE_PRIVATE);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(12));
        form.addView(label("OpenAI Chat Completions · модель bonsai. Доступ без ключа.", 14, SOFT));
        android.widget.Switch onlyPhone = new android.widget.Switch(this);
        onlyPhone.setText("Только этот телефон");
        onlyPhone.setChecked(saved.getBoolean("local_only", false));
        onlyPhone.setMinHeight(dp(48));
        form.addView(onlyPhone, new LinearLayout.LayoutParams(-1, -2));
        form.addView(label("Если выключено, API доступен по Wi-Fi или Ethernet в локальной сети.", 13, SOFT));
        EditText portField = new EditText(this);
        portField.setHint("Порт");
        portField.setContentDescription("Порт API");
        portField.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        portField.setSingleLine(true);
        portField.setFilters(new android.text.InputFilter[] { new android.text.InputFilter.LengthFilter(5) });
        portField.setText(String.valueOf(saved.getInt("port", 8080)));
        form.addView(portField, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this).setTitle("Локальный API")
                .setView(scroll).setPositiveButton("Запустить", null).setNegativeButton("Отмена", null).create();
        dialog.show();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int port;
            try { port = Integer.parseInt(portField.getText().toString()); }
            catch (NumberFormatException ignored) { port = 0; }
            if (port < 1024 || port > 65535) {
                portField.setError("Порт должен быть от 1024 до 65535.");
                return;
            }
            try {
                LanAddress target = LanAddress.select(this, onlyPhone.isChecked());
                api = new OpenAiGateway(target.address, target.prefix, port, engine::apiAvailable, engine::connectApi);
                saved.edit().putBoolean("local_only", onlyPhone.isChecked()).putInt("port", port).apply();
                apiButton.setText("API •");
                engine.diagnostics().event("Запущен локальный API · порт " + port);
                syncBackgroundSession();
                dialog.dismiss();
                showApiServer();
            } catch (java.net.BindException e) {
                portField.setError("Не удалось открыть порт. Попробуйте другой.");
            } catch (IOException e) {
                Toast.makeText(this, error(e), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void stopApi() {
        if (api == null) return;
        api.close();
        api = null;
        if (apiButton != null) apiButton.setText("API");
        engine.diagnostics().event("Локальный API остановлен");
        syncBackgroundSession();
    }

    private void syncBackgroundSession() {
        if (destroying || !ForegroundSessionService.enabled(this)
                || (!loadingModel && !ready && api == null)) {
            ForegroundSessionService.stopIfNeeded(this);
            return;
        }
        // Start requests are made only while the UI is visible.
        if (!resumed) return;
        try {
            ForegroundSessionService.startIfNeeded(this);
        } catch (IllegalStateException | SecurityException e) {
            engine.diagnostics().event("Фоновый режим недоступен · " + e.getClass().getSimpleName());
            Toast.makeText(this, "Android не разрешил запуск в фоне. Откройте приложение и попробуйте снова.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void requestBackgroundNotification() {
        if (android.os.Build.VERSION.SDK_INT >= 35 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, REQUEST_NOTIFICATIONS);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQUEST_NOTIFICATIONS && results.length > 0
                && results[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Уведомление в шторке отключено. Разрешить его можно в настройках Android.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updateContextSizes(android.widget.Spinner view, int window, boolean lowMemory) {
        android.widget.ArrayAdapter<String> options = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, ContextWindow.options(lowMemory));
        options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        view.setAdapter(options);
        view.setSelection(ContextWindow.indexOf(window, lowMemory));
    }

    private void showContextSettings() {
        if (switching || generating || decodingImage || closing) return;
        int original = ContextWindow.selected(this);
        boolean originalLowMemory = ContextWindow.lowMemory(this);
        boolean originalCompress = ContextWindow.compress(this);
        boolean originalBackground = ForegroundSessionService.enabled(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(12));

        android.widget.Spinner sizes = new android.widget.Spinner(this);
        sizes.setId(View.generateViewId());
        TextView sizeLabel = label("Окно контекста, токенов", 14, SOFT);
        sizeLabel.setLabelFor(sizes.getId());
        form.addView(sizeLabel);
        updateContextSizes(sizes, original, originalLowMemory);
        form.addView(sizes, new LinearLayout.LayoutParams(-1, dp(48)));

        android.widget.Switch memory = new android.widget.Switch(this);
        memory.setText("Экономия памяти");
        memory.setChecked(originalLowMemory);
        memory.setMinHeight(dp(48));
        form.addView(memory, new LinearLayout.LayoutParams(-1, -2));
        form.addView(label("Q8_0 экономит RAM и открывает окна больше 65 536. Большие окна могут замедлить длинные запросы.",
                13, SOFT));
        // Preserve the draft Q8 choice if the switch is toggled off and back before saving.
        int[] savedQ8Window = {originalLowMemory ? original : 0};
        memory.setOnCheckedChangeListener((view, lowMemory) -> {
            int window = ContextWindow.at(sizes.getSelectedItemPosition(), !lowMemory);
            if (!lowMemory) savedQ8Window[0] = window;
            else if (savedQ8Window[0] > ContextWindow.MAX_F16 && window == ContextWindow.MAX_F16) {
                window = savedQ8Window[0];
            }
            updateContextSizes(sizes, window, lowMemory);
        });

        android.widget.Spinner speed = new android.widget.Spinner(this);
        ComputeMode originalMode = ComputeMode.selected(this);
        if (BuildProfile.SPEED_MODES) {
            speed.setId(View.generateViewId());
            TextView speedLabel = label("Вычисления Bonsai при генерации", 14, SOFT);
            speedLabel.setLabelFor(speed.getId());
            form.addView(speedLabel);
            android.widget.ArrayAdapter<ComputeMode> modes = new android.widget.ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_item, ComputeMode.values());
            modes.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            speed.setAdapter(modes);
            speed.setSelection(originalMode.ordinal());
            form.addView(speed, new LinearLayout.LayoutParams(-1, dp(48)));
            form.addView(label("Для текстового чата с Bonsai 2.5 27B Q2_0. Пропуск слоёв или FFN ускоряет вычисления и может заметно ухудшить ответы. Для изображений используется полный расчёт.", 13, SOFT));
        }

        android.widget.Switch compression = new android.widget.Switch(this);
        compression.setText("Автосжатие истории");
        compression.setChecked(originalCompress);
        compression.setMinHeight(dp(48));
        form.addView(compression, new LinearLayout.LayoutParams(-1, -2));
        form.addView(label("В текстовом чате заменяет старые реплики сводкой. Оригиналы остаются в истории.",
                13, SOFT));

        android.widget.Switch background = new android.widget.Switch(this);
        if (ForegroundSessionService.supported()) {
            background.setText("Работа в фоне");
            background.setChecked(originalBackground);
            background.setMinHeight(dp(48));
            form.addView(background, new LinearLayout.LayoutParams(-1, -2));
            form.addView(label("Показывает уведомление при активной модели или API и снижает риск остановки в фоне.",
                    13, SOFT));
        }

        ScrollView settings = new ScrollView(this);
        settings.addView(form);
        new android.app.AlertDialog.Builder(this).setTitle("Настройки контекста")
                .setView(settings)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", (dialog, which) -> {
                    if (switching || generating || decodingImage || closing) return;
                    ComputeMode newMode = BuildProfile.SPEED_MODES ? (ComputeMode) speed.getSelectedItem() : originalMode;
                    if (newMode != originalMode) {
                        newMode.save(this);
                        engine.diagnostics().event("Вычисления Bonsai · " + newMode);
                    }
                    boolean lowMemory = memory.isChecked();
                    boolean compress = compression.isChecked();
                    ContextWindow.select(this, sizes.getSelectedItemPosition(), lowMemory, compress);
                    boolean keepRunning = background.isChecked();
                    if (ForegroundSessionService.supported() && keepRunning != originalBackground) {
                        ForegroundSessionService.setEnabled(this, keepRunning);
                        syncBackgroundSession();
                        if (keepRunning) requestBackgroundNotification();
                    }
                    int window = ContextWindow.selected(this);
                    if (window != original || lowMemory != originalLowMemory || compress != originalCompress || newMode != originalMode) {
                        engine.diagnostics().event("Контекст " + window + " · KV " + ContextWindow.cacheType(lowMemory));
                        boolean pending = ready && (window != engine.activeWindow()
                                || lowMemory != engine.activeLowMemory() || engine.computeModePending());
                        Toast.makeText(this, pending ? "Выгрузите и загрузите модель, чтобы применить настройки."
                                : "Настройки сохранены.", Toast.LENGTH_LONG).show();
                    }
                    refreshBudget();
                }).show();
    }

    private void refreshBudget() {
        if (contextBudget == null) return;
        int revision = ++budgetRevision;
        if (pendingBudget != null) contextBudget.removeCallbacks(pendingBudget);
        boolean canConfigure = !switching && !generating && !decodingImage && !closing;
        contextBudget.setEnabled(canConfigure);
        if (!canConfigure) {
            contextBudget.setText("");
            return;
        }
        int selected = ContextWindow.selected(this);
        int window = ready ? engine.activeWindow() : selected;
        boolean selectedLowMemory = ContextWindow.lowMemory(this);
        boolean lowMemory = ready ? engine.activeLowMemory() : selectedLowMemory;
        boolean pending = selected != window || selectedLowMemory != lowMemory || (ready && engine.computeModePending());
        boolean compress = ContextWindow.compress(this);
        String display = "Окно " + ContextWindow.label(window) + (lowMemory ? " · Q8_0" : "")
                + (compress ? " · Автосжатие" : "")
                + (pending ? " · Применится при загрузке" : " · Настроить");
        contextBudget.setText(display);
        if (!ready) return;
        if (!attachment.isEmpty() || containsImages()) {
            contextBudget.setText(display + "\nТокены изображений считаются при отправке");
            return;
        }
        String draft = input.getText().toString().trim();
        if (draft.isEmpty()) return;
        contextBudget.setText(display + "\nСчитаю контекст…");
        JSONArray snapshot = messages;
        long draftChat = chatId;
        int count = snapshot.length();
        Set<ChatTools.Tool> enabled = ChatTools.enabled(toolSettings);
        pendingBudget = () -> worker.execute(() -> {
            if (closing || revision != budgetRevision) return;
            String estimate;
            try {
                JSONArray chat = modelMessages(snapshot, count).put(message("user", draft, ""));
                JSONArray tools = ChatTools.definitions(enabled);
                HistoryCompactor.Counter counter = turns -> promptTokens(request(turns, tools, "auto"));
                HistoryCompactor.Result compact = compress
                        ? HistoryCompactor.baseline(chat, history.readSummary(draftChat), counter) : null;
                int used = compact == null ? counter.tokens(chat) : compact.tokens;
                int free = window - used - 1;
                if (compact != null && used > HistoryCompactor.trigger(window)
                        && HistoryCompactor.canUpdate(chat, compact.state)) {
                    estimate = used + " на входе · сводка обновится при отправке";
                } else {
                    estimate = free > 0 ? used + " на входе · " + free + " на ответ"
                            : "Окно заполнено · " + used + " на входе";
                }
            } catch (Exception e) {
                estimate = "Не удалось оценить контекст";
            }
            String result = estimate;
            runOnUiThread(() -> {
                if (!closing && revision == budgetRevision) contextBudget.setText(display + "\n" + result);
            });
        });
        contextBudget.postDelayed(pendingBudget, 350);
    }

    private JSONObject complete(JSONArray conversation, ReplyView assistant, Set<ChatTools.Tool> enabled,
                                Generation generation) throws Exception {
        JSONArray chat = modelMessages(conversation, conversation.length() - 1);
        boolean hasImage = false;
        for (int i = 0; i < chat.length(); i++) {
            if (chat.getJSONObject(i).optJSONArray("content") != null) {
                hasImage = true;
                break;
            }
        }
        if (hasImage) {
            runOnUiThread(() -> status.setText("Подготавливаю изображения…"));
            engine.enableVision();
            runOnUiThread(() -> {
                preparingVision = false;
                controls();
            });
        }
        JSONArray tools = ChatTools.definitions(enabled);
        int preparedTokens = -1;
        if (!hasImage && ContextWindow.compress(this)) {
            JSONArray original = chat;
            HistoryCompactor.Counter counter = turns -> promptTokens(request(turns, tools, "auto"));
            HistoryCompactor.Result initial = HistoryCompactor.baseline(original, history.readSummary(generation.chat), counter);
            HistoryCompactor.Result compact = initial;
            int window = engine.activeWindow();
            if (initial.tokens > HistoryCompactor.trigger(window)
                    && (initial.state != null || HistoryCompactor.canUpdate(original, initial.state))) {
                runOnUiThread(() -> { if (!unloading && !generation.cancelled) status.setText("Сжимаю историю…"); });
                try {
                    generation.check();
                    compact = HistoryCompactor.prepare(original, initial, window, counter);
                    generation.check();
                    if (compact.state != null && compact.state != initial.state && compact.tokens < window - 1) {
                        generation.check();
                        history.saveSummary(generation.chat, compact.state);
                        engine.diagnostics().event("История сжата · " + initial.tokens + " → " + compact.tokens
                                + " токенов · архивных реплик " + compact.state.covered);
                    }
                } catch (Exception failure) {
                    generation.check();
                    engine.diagnostics().event("Не удалось обновить сводку · " + failure.getClass().getSimpleName());
                    compact = initial;
                }
            }
            if (compact.tokens >= window - 1) {
                throw new IOException("Окно заполнено даже со сжатием. Сократи запрос или увеличь окно.");
            }
            chat = compact.messages;
            preparedTokens = compact.tokens;
        }
        JSONArray used = new JSONArray();
        int tokens = 0;
        double ms = 0;
        final int maxToolRounds = 4;
        for (int round = 0; round <= maxToolRounds; round++) {
            generation.check();
            JSONObject body = request(chat, tools, round < maxToolRounds ? "auto" : "none");
            JSONObject response = completeRound(body, assistant, hasImage, generation, round == 0 ? preparedTokens : -1);
            tokens += Math.max(0, response.optInt("generated_tokens", -1));
            ms += Math.max(0, response.optDouble("generation_ms", -1));
            JSONArray calls = response.optJSONArray("tool_calls");
            if (calls == null || calls.length() == 0) {
                if (used.length() > 0) {
                    response.put("used_tools", used).put("generated_tokens", tokens).put("generation_ms", ms);
                    // Each round's first token is measured as part of prompt processing.
                    response.remove("generation_rate");
                    if (ms > 0) response.put("generation_rate", Math.max(0, tokens - round - 1) * 1000 / ms);
                }
                return response;
            }
            if (round == maxToolRounds || enabled.isEmpty()) throw new IOException("Достигнут лимит вызовов инструментов.");
            JSONObject pending = message("assistant", response.optString("content"), response.optString("reasoning_content"));
            pending.put("tool_calls", calls);
            chat.put(pending);
            for (int i = 0; i < calls.length(); i++) {
                generation.check();
                JSONObject call = calls.getJSONObject(i);
                JSONObject function = call.getJSONObject("function");
                String name = function.getString("name");
                String title = ChatTools.title(name);
                engine.diagnostics().event("Вызов инструмента · " + title);
                runOnUiThread(() -> { if (!unloading) status.setText("Инструмент · " + title); });
                JSONObject result = ChatTools.execute(name, function.getString("arguments"), enabled, this, history);
                chat.put(new JSONObject().put("role", "tool").put("tool_call_id", call.getString("id"))
                        .put("content", result.toString()));
                used.put(title);
            }
        }
        throw new IOException("Достигнут лимит вызовов инструментов.");
    }

    private JSONObject completeRound(JSONObject body, ReplyView assistant, boolean hasImage,
                                     Generation generation, int preparedTokens) throws Exception {
        generation.resetRound();
        String generationStatus;
        if (hasImage) {
            generationStatus = "Генерация · с изображением";
            // llama-server counts vision tokens with the loaded projector and enforces the context limit.
        } else {
            int used = preparedTokens >= 0 ? preparedTokens : promptTokens(body);
            int budget = engine.activeWindow() - used - 1;
            if (budget <= 0) throw new IOException("Окно заполнено. Начните новый диалог.");
            body.put("max_tokens", budget);
            generationStatus = "Генерация · " + used + " токенов на входе";
        }
        generation.check();
        body.put("stream", true).put("stream_options", new JSONObject().put("include_usage", true));
        HttpURLConnection conn = engine.open("/v1/chat/completions", body, 900_000, generation::attach);
        StringBuilder text = generation.text;
        StringBuilder reasoning = generation.reasoning;
        String finish = "";
        int generatedTokens = -1;
        double generationMs = -1;
        double generationRate = -1;
        long lastUpdate = 0;
        ToolCalls toolCalls = new ToolCalls();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                generation.check();
                if (!line.startsWith("data: ")) continue;
                String data = line.substring(6).trim();
                if (data.equals("[DONE]")) break;
                JSONObject event = new JSONObject(data);
                if (event.has("error")) throw new IOException(event.getString("error"));
                JSONObject usage = event.optJSONObject("usage");
                if (usage != null) generatedTokens = usage.optInt("completion_tokens", generatedTokens);
                JSONObject timings = event.optJSONObject("timings");
                if (timings != null) {
                    if (generatedTokens < 0) generatedTokens = timings.optInt("predicted_n", -1);
                    generationMs = timings.optDouble("predicted_ms", generationMs);
                    generationRate = timings.optDouble("predicted_per_second", generationRate);
                }
                JSONArray choices = event.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject choice = choices.getJSONObject(0);
                if (!choice.isNull("finish_reason")) finish = choice.getString("finish_reason");
                JSONObject delta = choice.optJSONObject("delta");
                if (delta == null) continue;
                JSONArray fragments = delta.optJSONArray("tool_calls");
                toolCalls.merge(fragments);
                if (generation.firstTokenMs < 0 && (fragments != null && fragments.length() > 0
                        || !delta.optString("content", "").isEmpty()
                        || !delta.optString("reasoning_content", "").isEmpty())) {
                    generation.firstTokenMs = SystemClock.elapsedRealtime() - generation.sentAt;
                    engine.diagnostics().event("Первый токен · " + generation.firstTokenMs + " мс");
                }
                if (delta.isNull("content") && delta.isNull("reasoning_content")) continue;
                append(text, delta, "content");
                append(reasoning, delta, "reasoning_content");
                long checkpointTime = SystemClock.elapsedRealtime();
                if (checkpointTime - generation.lastCheckpoint >= 2000) {
                    history.saveReply(generation.chat, generation.replyPosition, generation.partial());
                    generation.lastCheckpoint = checkpointTime;
                }
                long now = SystemClock.uptimeMillis();
                if (now - lastUpdate >= 300) {
                    String display = text.length() == 0 ? "Модель рассуждает…" : text.toString();
                    String thoughts = reasoning.toString();
                    runOnUiThread(() -> {
                        if (closing || activeGeneration != generation) return;
                        assistant.update(display, thoughts);
                        if (!unloading && !generation.cancelled) status.setText(generationStatus);
                    });
                    lastUpdate = now;
                }
            }
        } finally {
            generation.detach();
            conn.disconnect();
        }
        generation.check();
        if (finish.isEmpty()) throw new IOException("Ответ прерван.");
        JSONObject response = message("assistant", text.toString(), reasoning.toString())
                .put("finish_reason", finish);
        if (generatedTokens >= 0) response.put("generated_tokens", generatedTokens);
        if (generationMs >= 0) response.put("generation_ms", generationMs);
        if (generationRate > 0) response.put("generation_rate", generationRate);
        if ("tool_calls".equals(finish)) {
            JSONArray calls = toolCalls.completed();
            if (calls.length() == 0) throw new IOException("Движок не вернул данные инструмента.");
            response.put("tool_calls", calls);
        }
        return response;
    }

    private static void append(StringBuilder out, JSONObject delta, String field) {
        if (!delta.isNull(field)) out.append(delta.optString(field, ""));
    }

    private static JSONObject message(String role, String content, String reasoning) throws Exception {
        JSONObject item = new JSONObject().put("role", role).put("content", content);
        if (!reasoning.isEmpty()) item.put("reasoning_content", reasoning);
        return item;
    }

    private void controls() {
        filesButton.setEnabled(!ready && !switching && !generating);
        load.setVisibility(ready || unloading ? View.GONE : View.VISIBLE);
        unload.setVisibility(ready || unloading ? View.VISIBLE : View.GONE);
        load.setEnabled(!ready && !switching && !generating);
        unload.setEnabled(ready && !switching && !preparingVision);
        pickImage.setEnabled(chatId > 0 && !switching && !generating && !decodingImage);
        removeImage.setEnabled(!decodingImage && !generating);
        historyButton.setEnabled(!switching && !generating && !decodingImage);
        toolsButton.setEnabled(!switching && !generating && !decodingImage);
        send.setEnabled(chatId > 0 && ready && !switching && !generating && !decodingImage);
        send.setVisibility(generating ? View.GONE : View.VISIBLE);
        stop.setVisibility(generating ? View.VISIBLE : View.GONE);
        stop.setEnabled(activeGeneration != null && !activeGeneration.cancelled && !unloading);
        refreshBudget();
    }

    private boolean nearBottom() {
        return transcript.getHeight() - scroll.getHeight() - scroll.getScrollY() <= dp(36);
    }

    private boolean followsOutput() {
        return !reading && !touchingTranscript && (pendingBottom != null || nearBottom());
    }

    private void updateJump() {
        jump.setVisibility(scroll.canScrollVertically(1) && !nearBottom() ? View.VISIBLE : View.GONE);
    }

    private void cancelBottom() {
        if (pendingBottom != null) {
            scroll.getViewTreeObserver().removeOnPreDrawListener(pendingBottom);
            pendingBottom = null;
        }
    }

    private void bottom() {
        reading = false;
        if (pendingBottom != null) return;
        pendingBottom = () -> {
            scroll.scrollTo(0, Math.max(0, transcript.getHeight() - scroll.getHeight()));
            cancelBottom();
            updateJump();
            return true;
        };
        scroll.getViewTreeObserver().addOnPreDrawListener(pendingBottom);
        scroll.invalidate();
    }

    private void renderChat() {
        transcript.removeAllViews();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject entry = messages.optJSONObject(i);
            if (entry == null) continue;
            if ("user".equals(entry.optString("role"))) userBubble(entry.optString("content"), entry.optString("image_jpeg"));
            else new ReplyView().finish(entry);
        }
        transcript.requestFocus();
        bottom();
    }

    private final class ReplyView {
        final LinearLayout card = new LinearLayout(ChatActivity.this);
        private final Button toggle = new Button(ChatActivity.this);
        private final TextView thoughts = label("", 14, SOFT);
        private final TextView answer = label("Обрабатываю контекст…", 16, INK);
        private final TextView stats = label("", 13, SOFT);
        private final Button copy = button("Копировать", false);
        private boolean expanded;
        private String latestThoughts = "";
        private String latestAnswer;

        ReplyView() {
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(13), dp(6), dp(13), dp(10));
            card.setBackground(shape(PANEL));
            toggle.setAllCaps(false);
            toggle.setTextSize(13);
            toggle.setTextColor(SOFT);
            toggle.setMinWidth(0);
            toggle.setPadding(dp(6), dp(4), dp(6), dp(4));
            toggle.setMinHeight(dp(48));
            android.util.TypedValue ripple = new android.util.TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                toggle.setBackgroundResource(ripple.resourceId);
            }
            updateToggle();
            card.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
            toggle.setVisibility(View.GONE);
            toggle.setOnClickListener(v -> {
                boolean follow = generating && card == transcript.getChildAt(transcript.getChildCount() - 1)
                        && nearBottom();
                cancelBottom();
                int[] anchor = new int[2];
                toggle.getLocationInWindow(anchor);
                int before = anchor[1];
                expanded = !expanded;
                if (expanded) thoughts.setText(MarkdownText.render(latestThoughts));
                updateToggle();
                thoughts.setVisibility(expanded ? View.VISIBLE : View.GONE);
                if (follow) {
                    bottom();
                    return;
                }
                reading = true;
                scroll.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                        toggle.getLocationInWindow(anchor);
                        scroll.scrollTo(0, scroll.getScrollY() + anchor[1] - before);
                        updateJump();
                        return true;
                    }
                });
            });
            thoughts.setTextIsSelectable(true);
            thoughts.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            thoughts.setPadding(dp(10), dp(8), dp(10), dp(8));
            thoughts.setBackground(shape(PAPER));
            thoughts.setVisibility(View.GONE);
            card.addView(thoughts);
            answer.setPadding(0, dp(6), 0, 0);
            answer.setTextIsSelectable(true);
            answer.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            card.addView(answer);
            stats.setPadding(0, dp(8), 0, 0);
            stats.setVisibility(View.GONE);
            card.addView(stats);
            copy.setTextSize(13);
            copy.setContentDescription("Копировать ответ");
            copy.setVisibility(View.GONE);
            LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(-2, -2);
            copyParams.gravity = Gravity.END;
            copyParams.topMargin = dp(4);
            card.addView(copy, copyParams);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(8);
            params.rightMargin = dp(20);
            transcript.addView(card, params);
        }

        private void updateToggle() {
            toggle.setText(expanded ? "Рассуждения ▴" : "Рассуждения ▾");
            toggle.setContentDescription(expanded ? "Свернуть рассуждения" : "Развернуть рассуждения");
        }

        void update(String text, String reasoning) {
            boolean follow = followsOutput();
            if (!text.equals(latestAnswer)) {
                latestAnswer = text;
                answer.setText(MarkdownText.render(text, ChatActivity.this::copyCode));
            }
            if (!reasoning.isEmpty() && !reasoning.equals(latestThoughts)) {
                latestThoughts = reasoning;
                if (expanded) thoughts.setText(MarkdownText.render(reasoning));
                toggle.setVisibility(View.VISIBLE);
            }
            if (follow) bottom();
        }

        void finish(JSONObject entry) {
            String content = entry.optString("content");
            copy.setVisibility(content.isEmpty() ? View.GONE : View.VISIBLE);
            copy.setOnClickListener(v -> copyToClipboard("Ответ Bonsai", content));
            String text = content;
            String finish = entry.optString("finish_reason");
            if ("length".equals(finish) || "interrupted".equals(finish)) {
                String notice = "length".equals(finish) ? "Достигнут лимит контекста." : "Ответ прерван.";
                text = text.isEmpty() ? notice : text + "\n\n" + notice;
            }
            update(text, entry.optString("reasoning_content"));
            int tokens = entry.optInt("generated_tokens", -1);
            double ms = entry.optDouble("generation_ms", -1);
            String details = tokens >= 0 ? "Токенов " + tokens : "";
            if (ms >= 0) {
                if (!details.isEmpty()) details += "  ·  ";
                details += String.format(Locale.forLanguageTag("ru"), "Генерация %.2f с", ms / 1_000);
            }
            double rate = entry.optDouble("generation_rate", ms > 0 && tokens > 1 ? 1000.0 * (tokens - 1) / ms : -1);
            if (rate > 0) {
                if (!details.isEmpty()) details += "  ·  ";
                details += String.format(Locale.forLanguageTag("ru"), "%.2f токена/с", rate);
            }
            double firstTokenMs = entry.optDouble("first_token_ms", -1);
            if (firstTokenMs >= 0) {
                if (!details.isEmpty()) details += "  ·  ";
                details += String.format(Locale.forLanguageTag("ru"), "До первого токена %.2f с", firstTokenMs / 1000);
            }
            JSONArray used = entry.optJSONArray("used_tools");
            if (used != null && used.length() > 0) {
                java.util.Set<String> names = new java.util.LinkedHashSet<>();
                for (int i = 0; i < used.length(); i++) names.add(used.optString(i));
                if (!details.isEmpty()) details += "\n";
                details += "Инструменты · " + android.text.TextUtils.join(", ", names);
            }
            stats.setText(details);
            stats.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
            if (followsOutput()) bottom();
        }
    }

    private LinearLayout buildToolsPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAPER);
        page.setPadding(dp(18), dp(12), dp(18), dp(12));
        Button back = button("Назад", false);
        back.setOnClickListener(v -> hideTools());
        page.addView(back, new LinearLayout.LayoutParams(-2, -2));
        TextView title = label("Инструменты", 25, INK);
        title.setPadding(0, dp(12), 0, dp(6));
        page.addView(title);
        page.addView(label("Модель может вызывать включённые функции. Они выполняются на телефоне.", 14, SOFT));
        ScrollView scroll = new ScrollView(this);
        LinearLayout entries = new LinearLayout(this);
        entries.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(entries);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        for (ChatTools.Tool tool : ChatTools.Tool.values()) {
            Switch toggle = new Switch(this);
            toggle.setText(tool.title);
            toggle.setTextColor(INK);
            toggle.setMinHeight(dp(44));
            toggle.setChecked(toolSettings.getBoolean(tool.id, false));
            toggle.setOnCheckedChangeListener((view, checked) -> toolSettings.edit().putBoolean(tool.id, checked).apply());
            entries.addView(toggle);
            TextView detail = label(tool.description, 14, SOFT);
            detail.setPadding(0, 0, 0, dp(10));
            entries.addView(detail);
        }
        return page;
    }

    private void hideTools() {
        toolsPage.setVisibility(View.GONE);
        chatPage.setVisibility(View.VISIBLE);
        refreshBudget();
    }

    private LinearLayout buildHistoryPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAPER);
        page.setPadding(dp(18), dp(12), dp(18), dp(12));
        page.addView(label("История чатов", 22, INK));
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(8), 0, dp(8));
        Button back = button("Назад", false);
        back.setOnClickListener(v -> hideHistory());
        addAction(actions, back);
        Button create = button("Новый чат", true);
        create.setOnClickListener(v -> {
            try { openChat(history.create()); }
            catch (Exception e) { Toast.makeText(this, error(e), Toast.LENGTH_LONG).show(); }
        });
        addAction(actions, create);
        page.addView(actions);
        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextColor(INK);
        search.setHintTextColor(SOFT);
        search.setHint("Поиск по сообщениям");
        page.addView(search);
        ScrollView listScroll = new ScrollView(this);
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(chatList);
        page.addView(listScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                int revision = ++searchRevision;
                search.postDelayed(() -> {
                    if (!closing && revision == searchRevision && historyPage.getVisibility() == View.VISIBLE) refreshHistory();
                }, 180);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        return page;
    }

    private void refreshHistory() {
        int revision = ++searchRevision;
        String query = search.getText().toString().trim();
        worker.execute(() -> {
            try {
                java.util.List<ChatHistory.Chat> matches = history.list(query);
                runOnUiThread(() -> {
                    if (closing || revision != searchRevision) return;
                    chatList.removeAllViews();
                    if (matches.isEmpty()) chatList.addView(label("Чаты не найдены", 15, SOFT));
                    for (ChatHistory.Chat chat : matches) {
                        Button item = button(chat.snippet.isEmpty() ? chat.title : chat.title + "\n" + chat.snippet,
                                chat.id == chatId);
                        item.setSingleLine(false);
                        item.setMaxLines(5);
                        item.setMinHeight(dp(50));
                        item.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                        params.topMargin = dp(6);
                        chatList.addView(item, params);
                        item.setOnClickListener(v -> openChat(chat.id, chat.position));
                        item.setOnLongClickListener(v -> {
                            confirmDelete(chat);
                            return true;
                        });
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, error(e), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showHistory() {
        hideKeyboard(input);
        cancelBottom();
        chatPage.setVisibility(View.GONE);
        historyPage.setVisibility(View.VISIBLE);
        historyPage.setFocusableInTouchMode(true);
        historyPage.requestFocus();
        refreshHistory();
    }

    private void hideHistory() {
        ++searchRevision;
        hideKeyboard(search);
        historyPage.setVisibility(View.GONE);
        chatPage.setVisibility(View.VISIBLE);
    }

    private void hideKeyboard(View view) {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(view.getWindowToken(), 0);
        view.clearFocus();
    }

    private void openChat(long id) {
        openChat(id, -1);
    }

    private void openChat(long id, int position) {
        try {
            JSONArray saved = history.read(id);
            if (id != chatId) {
                input.setText("");
                setAttachment("");
            }
            chatId = id;
            messages = saved;
            getPreferences(0).edit().putLong("active_chat", id).apply();
            hideHistory();
            renderChat();
            if (position >= 0 && position < transcript.getChildCount()) {
                cancelBottom();
                reading = true;
                View target = transcript.getChildAt(position);
                target.setBackground(shape(Color.rgb(59, 78, 66)));
                pendingBottom = () -> {
                    cancelBottom();
                    if (target.getParent() == transcript) scroll.scrollTo(0, target.getTop());
                    updateJump();
                    return true;
                };
                scroll.getViewTreeObserver().addOnPreDrawListener(pendingBottom);
                scroll.invalidate();
            }
            controls();
        } catch (Exception e) {
            Toast.makeText(this, error(e), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete(ChatHistory.Chat chat) {
        new android.app.AlertDialog.Builder(this).setMessage("Удалить чат «" + chat.title + "»?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (dialog, which) -> {
                    try {
                        long next = history.delete(chat.id);
                        if (chat.id == chatId) openChat(next);
                        else refreshHistory();
                    } catch (Exception e) {
                        Toast.makeText(this, error(e), Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    private LinearLayout buildLogsPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PAPER);
        page.setPadding(dp(18), dp(12), dp(18), dp(12));
        page.addView(label("Логи", 22, INK));

        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(8), 0, dp(8));
        Button back = button("Назад", false);
        back.setOnClickListener(v -> hideLogs());
        copyLogs = button("Копировать", true);
        copyLogs.setContentDescription("Копировать журнал");
        copyLogs.setEnabled(false);
        copyLogs.setOnClickListener(v -> copyToClipboard("Логи Bonsai", displayedLogs));
        addAction(actions, back);
        addAction(actions, copyLogs);
        page.addView(actions);
        page.addView(label("Последние записи · обновление раз в секунду", 13, SOFT));

        logScroll = new ScrollView(this);
        logText = label("Записей пока нет", 12, INK);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        logText.setPadding(dp(8), dp(10), dp(8), dp(10));
        logScroll.addView(logText, new ScrollView.LayoutParams(-1, -2));
        page.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return page;
    }

    private void showLogs() {
        hideKeyboard(input);
        cancelBottom();
        chatPage.setVisibility(View.GONE);
        logsPage.setVisibility(View.VISIBLE);
        refreshLogPage();
    }

    private void hideLogs() {
        logsPage.removeCallbacks(refreshLogs);
        logsPage.setVisibility(View.GONE);
        chatPage.setVisibility(View.VISIBLE);
        if (!reading && !touchingTranscript) bottom();
    }

    private void refreshLogPage() {
        if (!resumed || logsPage.getVisibility() != View.VISIBLE || readingLogs) return;
        logsPage.removeCallbacks(refreshLogs);
        readingLogs = true;
        logReader.execute(() -> {
            String snapshot = engine.logSnapshot();
            runOnUiThread(() -> {
                readingLogs = false;
                if (!resumed || logsPage.getVisibility() != View.VISIBLE) return;
                if (!snapshot.equals(displayedLogs) && !logText.hasSelection()) {
                    boolean follow = displayedLogs.isEmpty() || !logScroll.canScrollVertically(1);
                    displayedLogs = snapshot;
                    logText.setText(snapshot.isEmpty() ? "Записей пока нет" : snapshot);
                    copyLogs.setEnabled(!snapshot.isEmpty());
                    if (follow) logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                }
                logsPage.postDelayed(refreshLogs, 1000);
            });
        });
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (ready && !engine.isRunning() && !switching) {
            ready = false;
            status.setText("Движок остановлен. Загрузите модель заново.");
            controls();
        }
        syncBackgroundSession();
        refreshLogPage();
    }

    @Override protected void onPause() {
        resumed = false;
        logsPage.removeCallbacks(refreshLogs);
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (logsPage.getVisibility() == View.VISIBLE) hideLogs();
        else if (toolsPage.getVisibility() == View.VISIBLE) hideTools();
        else if (historyPage.getVisibility() == View.VISIBLE) hideHistory();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        destroying = true;
        ForegroundSessionService.stopIfNeeded(this);
        stopApi();
        logReader.shutdown();
        if (isFinishing() && !worker.isShutdown()) {
            closing = true;
            if (pendingBudget != null) contextBudget.removeCallbacks(pendingBudget);
            if (activeGeneration != null) activeGeneration.cancel();
            new Thread(() -> {
                try { engine.unload(); } catch (Exception ignored) { }
            }, "model-close").start();
            worker.execute(history::close);
            worker.shutdown();
        }
        super.onDestroy();
    }

    private View userBubble(String text, String image) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(10), dp(13), dp(10));
        card.setBackground(shape(Color.rgb(39, 61, 49)));
        if (!image.isEmpty()) {
            ImageView photo = new ImageView(this);
            photo.setImageBitmap(thumbnail(image));
            photo.setScaleType(ImageView.ScaleType.FIT_START);
            photo.setContentDescription("Фото из сообщения");
            card.addView(photo, new LinearLayout.LayoutParams(-1, dp(128)));
        }
        TextView view = label(text, 16, INK);
        view.setTextIsSelectable(true);
        view.setContentDescription("Вы. " + text);
        card.addView(view);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        params.leftMargin = dp(32);
        transcript.addView(card, params);
        return card;
    }

    private void copyCode(String code) {
        copyToClipboard("Код Bonsai", code);
    }

    private void copyToClipboard(String label, String text) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show();
        }
    }

    private void addAction(LinearLayout row, Button action) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() != 0) params.setMarginStart(dp(6));
        row.addView(action, params);
    }

    private void addModelAction(LinearLayout row, Button action) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(8));
        row.addView(action, params);
    }

    private Button button(String text, boolean primary) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setPadding(dp(8), dp(6), dp(8), dp(6));
        view.setMinimumWidth(0);
        view.setMinWidth(0);
        view.setMinHeight(dp(48));
        view.setTextColor(primary ? PAPER : INK);
        view.setBackground(shape(primary ? ACCENT : PANEL));
        view.setBackgroundTintList(new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{Color.rgb(89, 107, 98), primary ? ACCENT : PANEL}));
        return view;
    }

    private TextView label(String text, int sp, int color) {
        TextView view = new TextView(this);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setText(text);
        return view;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(12));
        return bg;
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private static String error(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.toString() : message;
    }
}
