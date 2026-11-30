package com.wrmndfzzy.atomize;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.wrmndfzzy.atomize.engine.CompressionConfig;
import com.wrmndfzzy.atomize.engine.CompressionSession;
import com.wrmndfzzy.atomize.engine.NativePngQuant;
import com.wrmndfzzy.atomize.engine.PngFormatUtils;
import com.wrmndfzzy.atomize.locale.AppLocaleHelper;
import com.wrmndfzzy.atomize.locale.BaseLocalizedActivity;
import com.wrmndfzzy.atomize.model.PngTaskItem;
import com.wrmndfzzy.atomize.storage.PngStorageManager;
import com.wrmndfzzy.atomize.storage.QueueDatabase;
import com.wrmndfzzy.atomize.ui.CheckerboardDrawable;
import com.wrmndfzzy.atomize.ui.CompareImageView;
import com.wrmndfzzy.atomize.ui.OpticalViewfinderOverlay;
import com.wrmndfzzy.atomize.ui.PaletteSwatchBarView;
import com.wrmndfzzy.atomize.ui.QueueAdapter;
import com.wrmndfzzy.atomize.ui.TactileSegmentedControl;
import com.wrmndfzzy.atomize.updates.HaokeUpdateController;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends BaseLocalizedActivity implements CompressionSession.Listener {

    private static final String PREFS_NAME = "atomize_prefs";
    private static final String KEY_CUSTOM_TREE_URI = "custom_tree_uri";
    private static final String KEY_IMPORT_TREE_URIS = "import_tree_uris";
    private static final String KEY_ASK_FILENAME = "ask_filename_single";
    private static final String KEY_PRESET = "compression_preset";
    private static final String KEY_CUSTOM_MAX_Q = "custom_max_q";
    private static final String KEY_CUSTOM_MIN_Q = "custom_min_q";
    private static final String KEY_CUSTOM_COLORS = "custom_colors";
    private static final String KEY_CUSTOM_DITHER = "custom_dither";

    private static final String KEY_TARGET_KB = "toolbox_target_kb";
    private static final String KEY_OUTPUT_FORMAT = "toolbox_output_format";
    private static final String KEY_MAX_EDGE = "toolbox_max_edge";
    private static final String KEY_TRIM_TRANSPARENT = "toolbox_trim_transparent";
    private static final String KEY_TRIM_MARGIN = "toolbox_trim_margin";
    private static final String KEY_ULTRA_COMPRESS = "toolbox_ultra_compress";
    private static final String KEY_STRIP_METADATA = "toolbox_strip_metadata";

    private static final int BACKDROP_CHECKER = 0;
    private static final int BACKDROP_DARK = 1;
    private static final int BACKDROP_LIGHT = 2;
    private static final int MAX_DIRECT_SHARE_URIS = 50;

    private static final int[] COLOR_OPTIONS = new int[]{32, 64, 128, 256};
    private static final int[] TARGET_KB_PRESETS = new int[]{0, 200, 500, 1024};
    private static final int[] RESIZE_OPTIONS = new int[]{0, 1920, 1280, 800};
    private static final int[] TRIM_MARGIN_OPTIONS = new int[]{0, 4, 8};

    private final CompressionSession session = CompressionSession.getInstance();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private QueueAdapter queueAdapter;

    private View rootContainer;
    private ViewGroup workspaceContent;
    private ImageButton btnHistory;
    private ImageButton btnAbout;

    private MaterialCardView cardResult;
    private TextView tvResultTitle;
    private TextView tvResultSavings;
    private PaletteSwatchBarView resultSwatchBar;
    private TextView tvResultTelemetry;
    private TextView tvResultDetail;
    private MaterialButton btnResultCompare;
    private MaterialButton btnResultZipShare;
    private MaterialButton btnResultShare;
    private MaterialButton btnResultReset;

    private View emptyStageContainer;
    private View emptyViewfinderTap;
    private OpticalViewfinderOverlay emptyViewfinderOverlay;
    private View singleStageContainer;
    private View batchStageContainer;
    private FrameLayout singlePreviewFrame;
    private ImageView imgSinglePreview;
    private OpticalViewfinderOverlay singleViewfinderOverlay;
    private View btnBackdropToggle;
    private View viewBackdropDot;
    private TextView tvBackdropLabel;
    private View viewAlphaDot;
    private TextView tvSingleName;
    private TextView tvSingleMeta;
    private TextView tvBatchSummary;
    private RecyclerView rvQueue;

    private TextView tvPresetBadge;
    private TactileSegmentedControl presetSegmentedControl;
    private TextView tvPresetDescription;
    private View customControlsContainer;
    private TextView tvMaxQualityLabel;
    private Slider sliderMaxQuality;
    private TextView tvMinQualityLabel;
    private Slider sliderMinQuality;
    private TextView tvMaxColorsLabel;
    private TactileSegmentedControl colorSegmentedControl;
    private MaterialSwitch switchDithering;

    // Collapsible Braun Optical Toolbox
    private View rowToolboxToggle;
    private TextView tvToolboxSummary;
    private ImageView ivToolboxChevron;
    private View toolboxControlsContainer;
    private TactileSegmentedControl targetSizeSegmentedControl;
    private MaterialButton btnTargetCustomKb;
    private TactileSegmentedControl formatSegmentedControl;
    private TactileSegmentedControl resizeSegmentedControl;
    private MaterialSwitch switchTrimTransparent;
    private View trimMarginContainer;
    private TactileSegmentedControl trimMarginSegmentedControl;
    private MaterialSwitch switchUltraCompress;
    private MaterialSwitch switchStripMetadata;

    private TextView tvOutputFolder;
    private MaterialButton btnChangeFolder;
    private MaterialButton btnResetFolder;
    private MaterialSwitch switchAskFilename;

    private Button btnPrimaryAction;
    private View runningBarContainer;
    private TextView tvProgressLabel;
    private LinearProgressIndicator progressLinear;
    private MaterialButton btnCancelRun;

    private int backdropMode = BACKDROP_CHECKER;
    private long loadedSinglePreviewId = -1L;
    private long lastSubmittedQueueVersion = -1L;
    private boolean lastSubmittedLocked = false;
    private boolean zipPacking = false;
    private boolean resultCardWasVisible = false;
    private boolean customPanelWasVisible = false;
    private boolean toolboxExpanded = false;
    private int customTargetKb = 0; // >0 when active (preset or custom)
    @Nullable
    private String pendingSingleOverrideName = null;
    private boolean pendingResumeUnfinished = false;
    private boolean notifPermPromptedThisSession = false;

    private final ActivityResultLauncher<String[]> pickImagesLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenMultipleDocuments(),
            uris -> {
                if (uris != null && !uris.isEmpty()) {
                    importSelectedUris(uris);
                }
            }
    );

    private final ActivityResultLauncher<Uri> pickImportFolderLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(),
            treeUri -> {
                if (treeUri != null) {
                    importFromFolderTree(treeUri);
                }
            }
    );

    private final ActivityResultLauncher<Uri> pickOutputFolderLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(),
            treeUri -> {
                if (treeUri != null) {
                    try {
                        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                        getContentResolver().takePersistableUriPermission(treeUri, flags);
                        prefs.edit().putString(KEY_CUSTOM_TREE_URI, treeUri.toString()).apply();
                        updateOutputFolderUi();
                        String label = PngStorageManager.resolveCustomFolderLabel(this, treeUri);
                        showSnackbar(getString(R.string.msg_custom_folder_set, label));
                    } catch (SecurityException e) {
                        showSnackbar(getString(R.string.msg_custom_folder_failed));
                    }
                }
            }
    );

    private final ActivityResultLauncher<String> notifPermLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> checkLegacyPermissionAndStart(pendingSingleOverrideName, pendingResumeUnfinished)
    );

    private final ActivityResultLauncher<String> legacyWritePermLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            granted -> {
                if (Boolean.TRUE.equals(granted)) {
                    proceedCompressionAfterPermission(pendingSingleOverrideName, pendingResumeUnfinished);
                } else {
                    pendingSingleOverrideName = null;
                    pendingResumeUnfinished = false;
                    showSnackbar(getString(R.string.msg_permission_denied));
                }
            }
    );

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        session.ensureInitialized(getApplicationContext());

        bindViews();
        setupEdgeToEdgeInsets();
        setupListeners();
        restorePreferencesToUi();

        handleIncomingIntent(getIntent());
        renderSessionState();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        session.addListener(this);
        renderSessionState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        HaokeUpdateController.getInstance().checkOnForeground(this);
    }

    @Override
    protected void onPause() {
        HaokeUpdateController.getInstance().onHostPaused(this);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        HaokeUpdateController.getInstance().onHostWindowFocusChanged(this, hasFocus);
    }

    @Override
    protected void onStop() {
        session.removeListener(this);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        queueAdapter.release();
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    private void bindViews() {
        rootContainer = findViewById(R.id.rootContainer);
        workspaceContent = findViewById(R.id.workspaceContent);
        btnHistory = findViewById(R.id.btnHistory);
        btnAbout = findViewById(R.id.btnAbout);

        cardResult = findViewById(R.id.cardResult);
        tvResultTitle = findViewById(R.id.tvResultTitle);
        tvResultSavings = findViewById(R.id.tvResultSavings);
        resultSwatchBar = findViewById(R.id.resultSwatchBar);
        tvResultTelemetry = findViewById(R.id.tvResultTelemetry);
        tvResultDetail = findViewById(R.id.tvResultDetail);
        btnResultCompare = findViewById(R.id.btnResultCompare);
        btnResultZipShare = findViewById(R.id.btnResultZipShare);
        btnResultShare = findViewById(R.id.btnResultShare);
        btnResultReset = findViewById(R.id.btnResultReset);

        emptyStageContainer = findViewById(R.id.emptyStageContainer);
        emptyViewfinderTap = findViewById(R.id.emptyViewfinderTap);
        emptyViewfinderOverlay = findViewById(R.id.emptyViewfinderOverlay);
        emptyViewfinderOverlay.setOmitTopRight(false);

        singleStageContainer = findViewById(R.id.singleStageContainer);
        batchStageContainer = findViewById(R.id.batchStageContainer);
        singlePreviewFrame = findViewById(R.id.singlePreviewFrame);
        imgSinglePreview = findViewById(R.id.imgSinglePreview);
        singleViewfinderOverlay = findViewById(R.id.singleViewfinderOverlay);
        singleViewfinderOverlay.setOmitTopRight(true);
        btnBackdropToggle = findViewById(R.id.btnBackdropToggle);
        viewBackdropDot = findViewById(R.id.viewBackdropDot);
        tvBackdropLabel = findViewById(R.id.tvBackdropLabel);
        viewAlphaDot = findViewById(R.id.viewAlphaDot);
        tvSingleName = findViewById(R.id.tvSingleName);
        tvSingleMeta = findViewById(R.id.tvSingleMeta);
        tvBatchSummary = findViewById(R.id.tvBatchSummary);
        rvQueue = findViewById(R.id.rvQueue);

        tvPresetBadge = findViewById(R.id.tvPresetBadge);
        presetSegmentedControl = findViewById(R.id.presetSegmentedControl);
        presetSegmentedControl.setShowLedDot(true);
        presetSegmentedControl.setSegments(new String[]{
                getString(R.string.preset_high),
                getString(R.string.preset_balanced),
                getString(R.string.preset_compact),
                getString(R.string.preset_custom)
        });
        tvPresetDescription = findViewById(R.id.tvPresetDescription);
        customControlsContainer = findViewById(R.id.customControlsContainer);
        tvMaxQualityLabel = findViewById(R.id.tvMaxQualityLabel);
        sliderMaxQuality = findViewById(R.id.sliderMaxQuality);
        tvMinQualityLabel = findViewById(R.id.tvMinQualityLabel);
        sliderMinQuality = findViewById(R.id.sliderMinQuality);
        tvMaxColorsLabel = findViewById(R.id.tvMaxColorsLabel);
        colorSegmentedControl = findViewById(R.id.colorSegmentedControl);
        colorSegmentedControl.setShowLedDot(false);
        colorSegmentedControl.setSegments(new String[]{"32", "64", "128", "256"});
        switchDithering = findViewById(R.id.switchDithering);

        rowToolboxToggle = findViewById(R.id.rowToolboxToggle);
        tvToolboxSummary = findViewById(R.id.tvToolboxSummary);
        ivToolboxChevron = findViewById(R.id.ivToolboxChevron);
        toolboxControlsContainer = findViewById(R.id.toolboxControlsContainer);
        targetSizeSegmentedControl = findViewById(R.id.targetSizeSegmentedControl);
        targetSizeSegmentedControl.setShowLedDot(false);
        targetSizeSegmentedControl.setSegments(new String[]{
                getString(R.string.toolbox_target_off), "200KB", "500KB", "1MB"
        });
        btnTargetCustomKb = findViewById(R.id.btnTargetCustomKb);

        formatSegmentedControl = findViewById(R.id.formatSegmentedControl);
        formatSegmentedControl.setShowLedDot(false);
        formatSegmentedControl.setSegments(new String[]{
                getString(R.string.toolbox_format_png),
                getString(R.string.toolbox_format_webp_lossy),
                getString(R.string.toolbox_format_webp_lossless)
        });

        resizeSegmentedControl = findViewById(R.id.resizeSegmentedControl);
        resizeSegmentedControl.setShowLedDot(false);
        resizeSegmentedControl.setSegments(new String[]{
                getString(R.string.toolbox_resize_orig), "1920", "1280", "800"
        });

        switchTrimTransparent = findViewById(R.id.switchTrimTransparent);
        trimMarginContainer = findViewById(R.id.trimMarginContainer);
        trimMarginSegmentedControl = findViewById(R.id.trimMarginSegmentedControl);
        trimMarginSegmentedControl.setShowLedDot(false);
        trimMarginSegmentedControl.setSegments(new String[]{"0px", "4px", "8px"});
        switchUltraCompress = findViewById(R.id.switchUltraCompress);
        switchStripMetadata = findViewById(R.id.switchStripMetadata);

        tvOutputFolder = findViewById(R.id.tvOutputFolder);
        btnChangeFolder = findViewById(R.id.btnChangeFolder);
        btnResetFolder = findViewById(R.id.btnResetFolder);
        switchAskFilename = findViewById(R.id.switchAskFilename);

        btnPrimaryAction = findViewById(R.id.btnPrimaryAction);
        runningBarContainer = findViewById(R.id.runningBarContainer);
        tvProgressLabel = findViewById(R.id.tvProgressLabel);
        progressLinear = findViewById(R.id.progressLinear);
        btnCancelRun = findViewById(R.id.btnCancelRun);

        queueAdapter = new QueueAdapter(this, new QueueAdapter.Callbacks() {
            @Override
            public void onRemoveItem(PngTaskItem item) {
                session.removeItem(MainActivity.this, item.id);
            }

            @Override
            public void onCompareItem(PngTaskItem item) {
                showCompareDialog(item);
            }
        });
        rvQueue.setLayoutManager(new LinearLayoutManager(this));
        rvQueue.setHasFixedSize(true);
        rvQueue.setItemAnimator(null);
        rvQueue.setAdapter(queueAdapter);
        rvQueue.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    if (rv.canScrollVertically(-1) || rv.canScrollVertically(1)) {
                        rv.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                return false;
            }
        });
    }

    private void setupEdgeToEdgeInsets() {
        View topBar = findViewById(R.id.topBarContainer);
        View bottomBar = findViewById(R.id.bottomActionBar);

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            topBar.setPadding(bars.left, bars.top, bars.right, 0);
            bottomBar.setPadding(bars.left, 0, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupListeners() {
        btnHistory.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        btnAbout.setOnClickListener(v -> startActivity(new Intent(this, AboutActivity.class)));

        emptyViewfinderTap.setOnClickListener(v -> launchImagePicker());
        findViewById(R.id.btnEmptyFolder).setOnClickListener(v -> launchImportFolderPicker());
        findViewById(R.id.btnSingleAddMore).setOnClickListener(v -> launchImagePicker());
        findViewById(R.id.btnBatchAddMore).setOnClickListener(v -> launchImagePicker());
        findViewById(R.id.btnBatchFolder).setOnClickListener(v -> launchImportFolderPicker());

        View.OnClickListener clearAction = v -> {
            if (session.isBusy()) {
                return;
            }
            loadedSinglePreviewId = -1L;
            lastSubmittedQueueVersion = -1L;
            imgSinglePreview.setImageDrawable(null);
            queueAdapter.clearCache();
            releaseTrackedImportGrants();
            session.clear(this);
        };
        findViewById(R.id.btnSingleClear).setOnClickListener(clearAction);
        findViewById(R.id.btnBatchClear).setOnClickListener(clearAction);

        btnBackdropToggle.setOnClickListener(v -> {
            backdropMode = (backdropMode + 1) % 3;
            applyPreviewBackdrop(true);
        });

        presetSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            CompressionConfig.Preset p = presetForIndex(index);
            prefs.edit().putString(KEY_PRESET, p.name()).apply();
            if (p == CompressionConfig.Preset.COMPACT && !prefs.contains(KEY_ULTRA_COMPRESS)) {
                switchUltraCompress.setChecked(true);
            }
            updatePresetUi(true);
        });

        sliderMaxQuality.addOnChangeListener((slider, value, fromUser) -> {
            int maxQ = Math.round(value);
            if (sliderMinQuality.getValue() > maxQ) {
                sliderMinQuality.setValue(maxQ);
            }
            if (fromUser) {
                prefs.edit().putInt(KEY_CUSTOM_MAX_Q, maxQ).apply();
            }
            updatePresetUi(false);
        });

        sliderMinQuality.addOnChangeListener((slider, value, fromUser) -> {
            int minQ = Math.round(value);
            if (minQ > sliderMaxQuality.getValue()) {
                sliderMaxQuality.setValue(minQ);
            }
            if (fromUser) {
                prefs.edit().putInt(KEY_CUSTOM_MIN_Q, minQ).apply();
            }
            updatePresetUi(false);
        });

        colorSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            prefs.edit().putInt(KEY_CUSTOM_COLORS, COLOR_OPTIONS[index]).apply();
            updatePresetUi(false);
        });

        switchDithering.setOnCheckedChangeListener((btn, isChecked) -> {
            prefs.edit().putBoolean(KEY_CUSTOM_DITHER, isChecked).apply();
            updatePresetUi(false);
        });

        // Collapsible Braun Optical Toolbox listeners
        rowToolboxToggle.setOnClickListener(v -> {
            toolboxExpanded = !toolboxExpanded;
            if (isAnimationsEnabled()) {
                AutoTransition t = new AutoTransition();
                t.setDuration(200L);
                TransitionManager.beginDelayedTransition(workspaceContent, t);
            }
            toolboxControlsContainer.setVisibility(toolboxExpanded ? View.VISIBLE : View.GONE);
            ivToolboxChevron.setRotation(toolboxExpanded ? 270f : 90f);
        });

        targetSizeSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            customTargetKb = TARGET_KB_PRESETS[index];
            prefs.edit().putInt(KEY_TARGET_KB, customTargetKb).apply();
            updateToolboxSummaryUi();
        });

        btnTargetCustomKb.setOnClickListener(v -> showCustomTargetKbDialog());

        formatSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            prefs.edit().putString(KEY_OUTPUT_FORMAT, formatForIndex(index).name()).apply();
            updateToolboxSummaryUi();
            renderSessionState();
        });

        resizeSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            prefs.edit().putInt(KEY_MAX_EDGE, RESIZE_OPTIONS[index]).apply();
            updateToolboxSummaryUi();
        });

        switchTrimTransparent.setOnCheckedChangeListener((btn, isChecked) -> {
            prefs.edit().putBoolean(KEY_TRIM_TRANSPARENT, isChecked).apply();
            trimMarginContainer.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            updateToolboxSummaryUi();
        });

        trimMarginSegmentedControl.setOnSegmentSelectedListener((index, fromUser) -> {
            prefs.edit().putInt(KEY_TRIM_MARGIN, TRIM_MARGIN_OPTIONS[index]).apply();
            updateToolboxSummaryUi();
        });

        switchUltraCompress.setOnCheckedChangeListener((btn, isChecked) -> {
            prefs.edit().putBoolean(KEY_ULTRA_COMPRESS, isChecked).apply();
            updateToolboxSummaryUi();
        });

        switchStripMetadata.setOnCheckedChangeListener((btn, isChecked) -> {
            prefs.edit().putBoolean(KEY_STRIP_METADATA, isChecked).apply();
            updateToolboxSummaryUi();
        });

        btnChangeFolder.setOnClickListener(v -> pickOutputFolderLauncher.launch(getCustomTreeUri()));
        btnResetFolder.setOnClickListener(v -> {
            prefs.edit().remove(KEY_CUSTOM_TREE_URI).apply();
            updateOutputFolderUi();
        });

        switchAskFilename.setOnCheckedChangeListener((btn, isChecked) ->
                prefs.edit().putBoolean(KEY_ASK_FILENAME, isChecked).apply());

        btnPrimaryAction.setOnTouchListener((v, event) -> {
            if (!isAnimationsEnabled()) {
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90L).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start();
            }
            return false;
        });

        btnPrimaryAction.setOnClickListener(v -> {
            if (session.isBusy()) {
                return;
            }
            if (session.getItemCount() == 0) {
                launchImagePicker();
            } else {
                triggerCompressionStart(session.hasResumableWork());
            }
        });

        btnCancelRun.setOnClickListener(v -> {
            btnCancelRun.setEnabled(false);
            btnCancelRun.setText(R.string.cancelling_text);
            if (session.isImporting()) {
                session.requestCancelImport();
            } else {
                session.requestCancel();
            }
        });

        btnResultCompare.setOnClickListener(v -> {
            PngTaskItem firstDone = session.getFirstDoneItem();
            if (firstDone != null && firstDone.canCompare()) {
                showCompareDialog(firstDone);
            }
        });

        btnResultZipShare.setOnClickListener(v -> shareBatchAsZip());
        btnResultShare.setOnClickListener(v -> shareCompletedResults());

        btnResultReset.setOnClickListener(v -> {
            if (session.isBusy()) {
                return;
            }
            loadedSinglePreviewId = -1L;
            lastSubmittedQueueVersion = -1L;
            imgSinglePreview.setImageDrawable(null);
            queueAdapter.clearCache();
            releaseTrackedImportGrants();
            session.clear(this);
            launchImagePicker();
        });
    }

    private void restorePreferencesToUi() {
        String savedPreset = prefs.getString(KEY_PRESET, CompressionConfig.Preset.BALANCED.name());
        int presetIdx = 1;
        if (CompressionConfig.Preset.HIGH.name().equals(savedPreset)) presetIdx = 0;
        else if (CompressionConfig.Preset.COMPACT.name().equals(savedPreset)) presetIdx = 2;
        else if (CompressionConfig.Preset.CUSTOM.name().equals(savedPreset)) presetIdx = 3;
        presetSegmentedControl.setSelectedIndex(presetIdx, false, false);

        int savedMaxQ = prefs.getInt(KEY_CUSTOM_MAX_Q, 85);
        int savedMinQ = Math.min(savedMaxQ, prefs.getInt(KEY_CUSTOM_MIN_Q, 0));
        sliderMaxQuality.setValue(Math.max(30, Math.min(100, savedMaxQ)));
        sliderMinQuality.setValue(Math.max(0, Math.min(95, savedMinQ)));

        int savedColors = prefs.getInt(KEY_CUSTOM_COLORS, 256);
        int colorIdx = 3;
        for (int i = 0; i < COLOR_OPTIONS.length; i++) {
            if (COLOR_OPTIONS[i] == savedColors) {
                colorIdx = i;
                break;
            }
        }
        colorSegmentedControl.setSelectedIndex(colorIdx, false, false);
        switchDithering.setChecked(prefs.getBoolean(KEY_CUSTOM_DITHER, true));

        // Restore Optical Toolbox preferences
        customTargetKb = Math.max(0, prefs.getInt(KEY_TARGET_KB, 0));
        int targetIdx = 0;
        for (int i = 0; i < TARGET_KB_PRESETS.length; i++) {
            if (TARGET_KB_PRESETS[i] == customTargetKb) {
                targetIdx = i;
                break;
            }
        }
        targetSizeSegmentedControl.setSelectedIndex(targetIdx, false, false);

        String savedFmt = prefs.getString(KEY_OUTPUT_FORMAT, CompressionConfig.OutputFormat.PNG.name());
        int fmtIdx = 0;
        if (CompressionConfig.OutputFormat.WEBP_LOSSY.name().equals(savedFmt)) fmtIdx = 1;
        else if (CompressionConfig.OutputFormat.WEBP_LOSSLESS.name().equals(savedFmt)) fmtIdx = 2;
        formatSegmentedControl.setSelectedIndex(fmtIdx, false, false);

        int savedMaxEdge = prefs.getInt(KEY_MAX_EDGE, 0);
        int resizeIdx = 0;
        for (int i = 0; i < RESIZE_OPTIONS.length; i++) {
            if (RESIZE_OPTIONS[i] == savedMaxEdge) {
                resizeIdx = i;
                break;
            }
        }
        resizeSegmentedControl.setSelectedIndex(resizeIdx, false, false);

        boolean trimOn = prefs.getBoolean(KEY_TRIM_TRANSPARENT, false);
        switchTrimTransparent.setChecked(trimOn);
        trimMarginContainer.setVisibility(trimOn ? View.VISIBLE : View.GONE);
        int savedMargin = prefs.getInt(KEY_TRIM_MARGIN, 0);
        int marginIdx = 0;
        for (int i = 0; i < TRIM_MARGIN_OPTIONS.length; i++) {
            if (TRIM_MARGIN_OPTIONS[i] == savedMargin) {
                marginIdx = i;
                break;
            }
        }
        trimMarginSegmentedControl.setSelectedIndex(marginIdx, false, false);

        switchUltraCompress.setChecked(prefs.getBoolean(KEY_ULTRA_COMPRESS, false));
        switchStripMetadata.setChecked(prefs.getBoolean(KEY_STRIP_METADATA, true));
        switchAskFilename.setChecked(prefs.getBoolean(KEY_ASK_FILENAME, false));

        applyPreviewBackdrop(false);
        updatePresetUi(false);
        updateToolboxSummaryUi();
        updateOutputFolderUi();
    }

    private void showCustomTargetKbDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_target_kb, null);
        TextInputLayout til = view.findViewById(R.id.tilTargetKb);
        TextInputEditText et = view.findViewById(R.id.etTargetKb);
        if (customTargetKb > 0) {
            et.setText(String.valueOf(customTargetKb));
            et.setSelection(et.getText().length());
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.toolbox_target_custom_title)
                .setView(view)
                .setNegativeButton(R.string.cancelText, null)
                .setPositiveButton(R.string.confirmText, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(btn -> {
            String raw = et.getText() != null ? et.getText().toString().trim() : "";
            int kb;
            try {
                kb = Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                kb = -1;
            }
            if (kb < 10 || kb > 51200) {
                til.setError(getString(R.string.toolbox_target_custom_error));
                return;
            }
            til.setError(null);
            customTargetKb = kb;
            prefs.edit().putInt(KEY_TARGET_KB, kb).apply();
            int matchIdx = 0;
            for (int i = 0; i < TARGET_KB_PRESETS.length; i++) {
                if (TARGET_KB_PRESETS[i] == kb) {
                    matchIdx = i;
                    break;
                }
            }
            targetSizeSegmentedControl.setSelectedIndex(matchIdx, true, false);
            updateToolboxSummaryUi();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void updateToolboxSummaryUi() {
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();
        List<String> tags = new ArrayList<>();
        if (customTargetKb > 0) {
            String sizeLabel = PngFormatUtils.formatFileSize((long) customTargetKb * 1024L, loc);
            tags.add(getString(R.string.toolbox_target_badge, sizeLabel));
            btnTargetCustomKb.setText(sizeLabel);
        } else {
            btnTargetCustomKb.setText(R.string.toolbox_target_custom_btn);
        }
        CompressionConfig.OutputFormat fmt = getSelectedOutputFormat();
        if (fmt == CompressionConfig.OutputFormat.WEBP_LOSSY) {
            tags.add(getString(R.string.toolbox_format_webp_lossy));
        } else if (fmt == CompressionConfig.OutputFormat.WEBP_LOSSLESS) {
            tags.add(getString(R.string.toolbox_format_webp_lossless));
        }
        int maxEdge = RESIZE_OPTIONS[resizeSegmentedControl.getSelectedIndex()];
        if (maxEdge > 0) {
            tags.add(maxEdge + "px");
        }
        if (switchTrimTransparent.isChecked()) {
            tags.add(getString(R.string.toolbox_tag_trim));
        }
        if (switchUltraCompress.isChecked()) {
            tags.add(getString(R.string.toolbox_tag_ultra));
        }
        if (tags.isEmpty()) {
            tvToolboxSummary.setText(R.string.toolbox_summary_default);
            tvToolboxSummary.setTextColor(ContextCompat.getColor(this, R.color.atom_text_secondary));
        } else {
            if (switchStripMetadata.isChecked()) {
                tags.add(getString(R.string.toolbox_tag_strip));
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tags.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(tags.get(i));
            }
            tvToolboxSummary.setText(sb.toString());
            tvToolboxSummary.setTextColor(ContextCompat.getColor(this, R.color.atom_accent));
        }
    }

    private void applyPreviewBackdrop(boolean animate) {
        if (backdropMode == BACKDROP_CHECKER) {
            int light = ContextCompat.getColor(this, R.color.atom_checker_light);
            int dark = ContextCompat.getColor(this, R.color.atom_checker_dark);
            int cell = Math.max(12, Math.round(10 * getResources().getDisplayMetrics().density));
            singlePreviewFrame.setBackground(new CheckerboardDrawable(cell, light, dark));
            singleViewfinderOverlay.setTickColor(ContextCompat.getColor(this, R.color.atom_viewfinder_tick));
            tvBackdropLabel.setText(R.string.preview_backdrop_checker);
            ViewCompat.setBackgroundTintList(viewBackdropDot, ColorStateList.valueOf(Color.parseColor("#A8A79F")));
        } else if (backdropMode == BACKDROP_DARK) {
            singlePreviewFrame.setBackgroundColor(Color.parseColor("#181816"));
            singleViewfinderOverlay.setTickColor(Color.parseColor("#D4D3CC"));
            tvBackdropLabel.setText(R.string.preview_backdrop_dark);
            ViewCompat.setBackgroundTintList(viewBackdropDot, ColorStateList.valueOf(Color.parseColor("#181816")));
        } else {
            singlePreviewFrame.setBackgroundColor(Color.parseColor("#FAFAF6"));
            singleViewfinderOverlay.setTickColor(Color.parseColor("#262622"));
            tvBackdropLabel.setText(R.string.preview_backdrop_light);
            ViewCompat.setBackgroundTintList(viewBackdropDot,
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.atom_accent)));
        }

        if (animate && isAnimationsEnabled()) {
            imgSinglePreview.setAlpha(0.72f);
            imgSinglePreview.animate().alpha(1f).setDuration(150L).start();
        }
    }

    private CompressionConfig.Preset presetForIndex(int idx) {
        switch (idx) {
            case 0: return CompressionConfig.Preset.HIGH;
            case 2: return CompressionConfig.Preset.COMPACT;
            case 3: return CompressionConfig.Preset.CUSTOM;
            case 1:
            default: return CompressionConfig.Preset.BALANCED;
        }
    }

    private CompressionConfig.OutputFormat formatForIndex(int idx) {
        switch (idx) {
            case 1: return CompressionConfig.OutputFormat.WEBP_LOSSY;
            case 2: return CompressionConfig.OutputFormat.WEBP_LOSSLESS;
            case 0:
            default: return CompressionConfig.OutputFormat.PNG;
        }
    }

    private CompressionConfig.Preset getSelectedPreset() {
        return presetForIndex(presetSegmentedControl.getSelectedIndex());
    }

    private CompressionConfig.OutputFormat getSelectedOutputFormat() {
        return formatForIndex(formatSegmentedControl.getSelectedIndex());
    }

    private int getSelectedCustomColors() {
        int idx = colorSegmentedControl.getSelectedIndex();
        return (idx >= 0 && idx < COLOR_OPTIONS.length) ? COLOR_OPTIONS[idx] : 256;
    }

    private CompressionConfig buildCurrentConfig() {
        CompressionConfig.Preset p = getSelectedPreset();
        CompressionConfig base = (p == CompressionConfig.Preset.CUSTOM)
                ? CompressionConfig.custom(
                Math.round(sliderMinQuality.getValue()),
                Math.round(sliderMaxQuality.getValue()),
                getSelectedCustomColors(),
                switchDithering.isChecked())
                : CompressionConfig.forPreset(p);

        return base.withToolbox(
                getSelectedOutputFormat(),
                customTargetKb > 0 ? customTargetKb * 1024 : 0,
                RESIZE_OPTIONS[resizeSegmentedControl.getSelectedIndex()],
                switchTrimTransparent.isChecked(),
                TRIM_MARGIN_OPTIONS[trimMarginSegmentedControl.getSelectedIndex()],
                switchUltraCompress.isChecked(),
                switchStripMetadata.isChecked()
        );
    }

    private void updatePresetUi(boolean animate) {
        CompressionConfig.Preset p = getSelectedPreset();
        boolean isCustom = (p == CompressionConfig.Preset.CUSTOM);

        if (isCustom != customPanelWasVisible) {
            customPanelWasVisible = isCustom;
            if (animate && isAnimationsEnabled()) {
                AutoTransition transition = new AutoTransition();
                transition.setDuration(200L);
                TransitionManager.beginDelayedTransition(workspaceContent, transition);
            }
            customControlsContainer.setVisibility(isCustom ? View.VISIBLE : View.GONE);
        }

        int maxQ = Math.round(sliderMaxQuality.getValue());
        int minQ = Math.round(sliderMinQuality.getValue());
        int colors = getSelectedCustomColors();
        boolean dither = switchDithering.isChecked();

        tvMaxQualityLabel.setText(getString(R.string.label_max_quality, maxQ));
        tvMinQualityLabel.setText(getString(R.string.label_min_quality, minQ));
        tvMaxColorsLabel.setText(getString(R.string.label_max_colors, colors));

        if (p == CompressionConfig.Preset.HIGH) {
            tvPresetBadge.setText(R.string.preset_badge_high);
            tvPresetDescription.setText(R.string.preset_desc_high);
        } else if (p == CompressionConfig.Preset.COMPACT) {
            tvPresetBadge.setText(R.string.preset_badge_compact);
            tvPresetDescription.setText(R.string.preset_desc_compact);
        } else if (p == CompressionConfig.Preset.CUSTOM) {
            tvPresetBadge.setText(getString(R.string.preset_badge_custom, maxQ, colors));
            String ditherLabel = getString(dither ? R.string.dither_on : R.string.dither_off);
            tvPresetDescription.setText(getString(R.string.preset_desc_custom, minQ, maxQ, colors, ditherLabel));
        } else {
            tvPresetBadge.setText(R.string.preset_badge_balanced);
            tvPresetDescription.setText(R.string.preset_desc_balanced);
        }
    }

    @Nullable
    private Uri getCustomTreeUri() {
        String raw = prefs.getString(KEY_CUSTOM_TREE_URI, null);
        return raw != null ? Uri.parse(raw) : null;
    }

    private void updateOutputFolderUi() {
        Uri treeUri = getCustomTreeUri();
        if (treeUri == null) {
            tvOutputFolder.setText(R.string.output_folder_default);
            btnResetFolder.setVisibility(View.GONE);
        } else {
            String label = PngStorageManager.resolveCustomFolderLabel(this, treeUri);
            tvOutputFolder.setText(getString(R.string.output_folder_custom, label));
            btnResetFolder.setVisibility(View.VISIBLE);
        }
    }

    private void launchImagePicker() {
        if (session.isBusy()) {
            return;
        }
        pickImagesLauncher.launch(new String[]{"image/png", "image/jpeg", "image/webp", "image/*"});
    }

    private void launchImportFolderPicker() {
        if (session.isBusy()) {
            return;
        }
        pickImportFolderLauncher.launch(null);
    }

    private void importFromFolderTree(Uri treeUri) {
        if (session.isBusy()) {
            return;
        }
        persistReadGrantIfSupported(treeUri);
        session.startImportFolder(getApplicationContext(), treeUri);
    }

    private void persistReadGrantIfSupported(@Nullable Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Set<String> tracked = new HashSet<>(prefs.getStringSet(KEY_IMPORT_TREE_URIS, Collections.emptySet()));
            if (tracked.add(uri.toString())) {
                prefs.edit().putStringSet(KEY_IMPORT_TREE_URIS, tracked).apply();
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
            // Some third-party providers do not grant persistable flags; session still works in-process
        }
    }

    private void releaseTrackedImportGrants() {
        Set<String> tracked = prefs.getStringSet(KEY_IMPORT_TREE_URIS, Collections.emptySet());
        if (tracked == null || tracked.isEmpty()) {
            return;
        }
        String outputTree = prefs.getString(KEY_CUSTOM_TREE_URI, null);
        for (String raw : new HashSet<>(tracked)) {
            if (raw == null || raw.equals(outputTree)) {
                continue;
            }
            try {
                getContentResolver().releasePersistableUriPermission(
                        Uri.parse(raw), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().remove(KEY_IMPORT_TREE_URIS).apply();
    }

    private void handleIncomingIntent(@Nullable Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        List<Uri> sharedUris = new ArrayList<>();
        try {
            if (Intent.ACTION_SEND.equals(action)) {
                Uri single = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (single != null) {
                    sharedUris.add(single);
                }
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) {
                    sharedUris.addAll(list);
                } else if (intent.getClipData() != null) {
                    ClipData cd = intent.getClipData();
                    for (int i = 0; i < cd.getItemCount(); i++) {
                        Uri u = cd.getItemAt(i).getUri();
                        if (u != null) {
                            sharedUris.add(u);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            showSnackbar(getString(R.string.msg_read_failed));
            return;
        }
        if (!sharedUris.isEmpty()) {
            importSelectedUris(sharedUris);
            intent.setAction(null);
        }
    }

    private void importSelectedUris(List<Uri> uris) {
        if (session.isBusy() || uris == null || uris.isEmpty()) {
            return;
        }
        if (uris.size() <= 64) {
            for (Uri u : uris) {
                persistReadGrantIfSupported(u);
            }
        }
        session.startImportUris(getApplicationContext(), uris);
    }

    private void triggerCompressionStart(boolean resumeUnfinished) {
        int count = session.getItemCount();
        if (count == 0) {
            showSnackbar(getString(R.string.msg_select_image_first));
            return;
        }
        if (count == 1 && !resumeUnfinished && switchAskFilename.isChecked()) {
            PngTaskItem only = session.getSingleItem();
            if (only != null) {
                showFilenameDialog(only);
                return;
            }
        }
        requestOptionalNotifAndStart(null, resumeUnfinished);
    }

    private void showFilenameDialog(PngTaskItem item) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_filename, null);
        TextInputLayout til = view.findViewById(R.id.tilFilename);
        TextInputEditText et = view.findViewById(R.id.etFilename);
        String ext = getSelectedOutputFormat().extension;
        String suggested = PngFormatUtils.normalizeOutputFileName(item.originalName, "atomized", ext);
        et.setText(suggested);
        if (suggested.endsWith(ext) && suggested.length() > ext.length()) {
            et.setSelection(0, suggested.length() - ext.length());
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.nameFile)
                .setView(view)
                .setNegativeButton(R.string.cancelText, null)
                .setPositiveButton(R.string.confirmText, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(btn -> {
            String entered = et.getText() != null ? et.getText().toString().trim() : "";
            if (entered.isEmpty()) {
                til.setError(getString(R.string.name_empty_error));
                return;
            }
            if (PngFormatUtils.hasIllegalPathChars(entered)) {
                til.setError(getString(R.string.name_invalid_error));
                return;
            }
            til.setError(null);
            dialog.dismiss();
            requestOptionalNotifAndStart(
                    PngFormatUtils.normalizeOutputFileName(entered, item.originalName, ext),
                    false
            );
        }));
        dialog.show();
    }

    private void requestOptionalNotifAndStart(@Nullable String singleOverrideName, boolean resumeUnfinished) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && session.getItemCount() >= 2
                && !notifPermPromptedThisSession
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notifPermPromptedThisSession = true;
            pendingSingleOverrideName = singleOverrideName;
            pendingResumeUnfinished = resumeUnfinished;
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        checkLegacyPermissionAndStart(singleOverrideName, resumeUnfinished);
    }

    private void checkLegacyPermissionAndStart(@Nullable String singleOverrideName, boolean resumeUnfinished) {
        Uri customTree = getCustomTreeUri();
        if (customTree == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                pendingSingleOverrideName = singleOverrideName;
                pendingResumeUnfinished = resumeUnfinished;
                showSnackbar(getString(R.string.msg_permission_storage_needed));
                legacyWritePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
                return;
            }
        }
        proceedCompressionAfterPermission(singleOverrideName, resumeUnfinished);
    }

    private void proceedCompressionAfterPermission(@Nullable String singleOverrideName, boolean resumeUnfinished) {
        pendingSingleOverrideName = null;
        pendingResumeUnfinished = false;
        CompressionConfig config = buildCurrentConfig();
        session.startCompression(
                getApplicationContext(),
                config,
                singleOverrideName,
                getCustomTreeUri(),
                resumeUnfinished
        );
    }

    @Override
    public void onSessionChanged() {
        renderSessionState();
    }

    @Override
    public void onProgressUpdated() {
        updateRunningBarOnly();
        if (session.getItemCount() > 1) {
            RecyclerView.LayoutManager lm = rvQueue.getLayoutManager();
            if (lm instanceof LinearLayoutManager) {
                LinearLayoutManager llm = (LinearLayoutManager) lm;
                int first = llm.findFirstVisibleItemPosition();
                int last = llm.findLastVisibleItemPosition();
                if (first >= 0 && last >= first) {
                    queueAdapter.refreshVisiblePages(first, last, session.isBusy());
                }
            }
        }
    }

    @Override
    public void onImportFinished(CompressionSession.ImportSummary summary) {
        if (summary == null) {
            return;
        }
        if (summary.cancelled) {
            showSnackbar(getString(R.string.msg_import_cancelled, summary.addedCount));
        } else if (summary.hitLimit) {
            showSnackbar(getString(R.string.msg_import_limit_reached,
                    CompressionSession.MAX_QUEUE_ITEMS, summary.addedCount));
        } else if (summary.addedCount > 0) {
            int skippedTotal = summary.skippedUnsupported + summary.skippedDuplicate;
            if (skippedTotal > 0) {
                showSnackbar(getString(R.string.msg_import_dupes_skipped, summary.addedCount, skippedTotal));
            } else if (summary.fromFolder || summary.addedCount >= 10) {
                showSnackbar(getString(R.string.msg_import_done_count, summary.addedCount));
            }
        } else if (summary.skippedDuplicate > 0 && summary.skippedUnsupported == 0) {
            showSnackbar(getString(R.string.msg_import_all_duplicate));
        } else if (summary.fromFolder) {
            showSnackbar(getString(R.string.msg_folder_empty));
        } else if (summary.skippedUnsupported > 0) {
            showSnackbar(getString(R.string.msg_not_png_single));
        } else {
            showSnackbar(getString(R.string.msg_read_failed));
        }
    }

    @Override
    public void onBatchFinished(CompressionSession.RunSummary summary) {
        // onSessionChanged() already renders final state immediately before onBatchFinished()
        if (summary.cancelled) {
            showSnackbar(getString(R.string.result_cancelled, summary.doneCount));
        } else if (summary.doneCount == 0 && summary.skippedCount > 0 && summary.failedCount == 0) {
            PngTaskItem first = session.getSingleItem();
            long bytes = first != null ? first.originalBytes : session.getTotalOriginalBytes();
            showSnackbar(getString(R.string.result_skipped_larger,
                    PngFormatUtils.formatFileSize(bytes, AppLocaleHelper.getSystemResolvedLocale())));
        } else if (summary.doneCount == 0 && summary.failedCount > 0) {
            PngTaskItem first = session.getFirstFailedItem();
            if (first != null) {
                if (first.errorCode == NativePngQuant.ERR_QUALITY_TOO_LOW) {
                    showSnackbar(getString(R.string.msg_quality_too_low, buildCurrentConfig().minQuality));
                } else if (first.errorCode == NativePngQuant.ERR_OOM) {
                    showSnackbar(getString(R.string.msg_oom_skipped));
                } else {
                    showSnackbar(getString(R.string.msg_native_failed, first.errorCode,
                            first.errorDetail != null ? first.errorDetail : ""));
                }
            }
        }
    }

    private void updateQueueViewportHeight(int itemCount) {
        float density = getResources().getDisplayMetrics().density;
        int visibleRows = Math.max(2, Math.min(itemCount, 5));
        int targetHeightPx = Math.round((visibleRows == 5 ? 312 : visibleRows * 64) * density);
        ViewGroup.LayoutParams lp = rvQueue.getLayoutParams();
        if (lp != null && lp.height != targetHeightPx) {
            lp.height = targetHeightPx;
            rvQueue.setLayoutParams(lp);
        }
    }

    private void updateRunningBarOnly() {
        boolean running = session.isRunning();
        boolean importing = session.isImporting();
        if (!running && !importing) {
            return;
        }
        btnPrimaryAction.setVisibility(View.GONE);
        runningBarContainer.setVisibility(View.VISIBLE);

        if (importing) {
            int processed = session.getImportProcessedCount();
            int total = session.getImportTotalCount();
            if (session.isImportScanningFolder() || total <= 0) {
                progressLinear.setIndeterminate(true);
                tvProgressLabel.setText(getString(R.string.progress_import_folder, processed));
            } else {
                progressLinear.setIndeterminate(false);
                int pct = Math.max(0, Math.min(100, (int) ((processed * 100L) / total)));
                progressLinear.setProgress(pct);
                tvProgressLabel.setText(getString(R.string.progress_import_uris, processed, total));
            }
            boolean cancelling = session.isImportCancelRequested();
            btnCancelRun.setEnabled(!cancelling);
            btnCancelRun.setText(cancelling ? R.string.cancelling_text : R.string.cancelText);
            return;
        }

        progressLinear.setIndeterminate(false);
        int total = Math.max(1, session.getLiveTotalCount() > 0 ? session.getLiveTotalCount() : session.getItemCount());
        int processed = Math.max(0, Math.min(total, session.getLiveProcessedCount()));
        int pct = session.getLiveSingleItemPercent();
        int workers = session.getLiveWorkerCount();
        String currentName = session.getLiveCurrentName();
        if (total <= 1) {
            tvProgressLabel.setText(getString(R.string.progress_single, currentName, pct));
            progressLinear.setProgress(pct);
        } else if (workers > 1) {
            tvProgressLabel.setText(getString(R.string.progress_batch_parallel, processed, total, workers, currentName));
            int overall = (int) ((processed * 100L) / total);
            progressLinear.setProgress(Math.max(0, Math.min(100, overall)));
        } else {
            int displayIdx = Math.min(total, processed + 1);
            tvProgressLabel.setText(getString(R.string.progress_batch, displayIdx, total, currentName, pct));
            int overall = (int) ((((long) processed * 100L) + pct) / total);
            progressLinear.setProgress(Math.max(0, Math.min(100, overall)));
        }
        boolean cancelling = session.isCancelRequested();
        btnCancelRun.setEnabled(!cancelling);
        btnCancelRun.setText(cancelling ? R.string.cancelling_text : R.string.cancelText);
    }

    private void renderSessionState() {
        QueueDatabase.QueueStats stats = session.getStats();
        int itemCount = stats.totalCount;
        boolean running = session.isRunning();
        boolean importing = session.isImporting();
        boolean busy = running || importing;
        Locale loc = AppLocaleHelper.getSystemResolvedLocale();
        CompressionConfig.OutputFormat selectedOutFmt = getSelectedOutputFormat();

        // 1. Stage visibility (empty / single / batch)
        if (itemCount == 0) {
            emptyStageContainer.setVisibility(View.VISIBLE);
            singleStageContainer.setVisibility(View.GONE);
            batchStageContainer.setVisibility(View.GONE);
            loadedSinglePreviewId = -1L;
            lastSubmittedQueueVersion = -1L;
            findViewById(R.id.btnEmptyFolder).setEnabled(!busy);
            emptyViewfinderTap.setEnabled(!busy);
        } else if (itemCount == 1) {
            emptyStageContainer.setVisibility(View.GONE);
            singleStageContainer.setVisibility(View.VISIBLE);
            batchStageContainer.setVisibility(View.GONE);

            PngTaskItem only = session.getSingleItem();
            if (only != null) {
                tvSingleName.setText(only.originalName);
                String sizeStr = PngFormatUtils.formatFileSize(only.originalBytes, loc);
                String targetFmtBadge = selectedOutFmt == CompressionConfig.OutputFormat.PNG ? "PNG" : "WebP";
                if (!only.metadataLoaded || only.width <= 0 || only.height <= 0) {
                    tvSingleMeta.setText(only.sourceFormat.badge + " | " + sizeStr);
                } else if (only.sourceFormat != PngFormatUtils.SourceFormat.PNG || selectedOutFmt != CompressionConfig.OutputFormat.PNG) {
                    tvSingleMeta.setText(getString(R.string.selected_single_meta_convert,
                            only.sourceFormat.badge, targetFmtBadge, only.width, only.height, sizeStr));
                } else {
                    String alphaLabel = getString(only.hasAlpha ? R.string.badge_has_alpha : R.string.badge_opaque);
                    tvSingleMeta.setText(getString(R.string.selected_single_meta, only.width, only.height, sizeStr, alphaLabel));
                }

                int dotColor = ContextCompat.getColor(this,
                        only.hasAlpha ? R.color.atom_success : R.color.atom_text_muted);
                ViewCompat.setBackgroundTintList(viewAlphaDot, ColorStateList.valueOf(dotColor));

                if (loadedSinglePreviewId != only.id) {
                    loadedSinglePreviewId = only.id;
                    final long targetId = only.id;
                    final String path = only.cachedInputPath;
                    final Uri uri = only.sourceUri;
                    ioExecutor.execute(() -> {
                        Bitmap bmp = PngStorageManager.decodePreviewBitmap(getApplicationContext(), path, uri, 1080, 720);
                        runOnUiThread(() -> {
                            if (loadedSinglePreviewId == targetId && bmp != null) {
                                imgSinglePreview.setImageBitmap(bmp);
                            }
                        });
                    });
                }
            }
            findViewById(R.id.btnSingleAddMore).setEnabled(!busy);
            findViewById(R.id.btnSingleClear).setEnabled(!busy);
        } else {
            emptyStageContainer.setVisibility(View.GONE);
            singleStageContainer.setVisibility(View.GONE);
            batchStageContainer.setVisibility(View.VISIBLE);

            String totalSizeLabel = PngFormatUtils.formatFileSize(stats.totalOriginalBytes, loc);
            if (session.hasResumableWork()) {
                tvBatchSummary.setText(getString(R.string.selected_batch_summary_resumable,
                        itemCount, stats.doneCount, totalSizeLabel));
            } else {
                tvBatchSummary.setText(getString(R.string.selected_batch_summary,
                        itemCount, totalSizeLabel));
            }
            updateQueueViewportHeight(itemCount);

            long ver = session.getQueueVersion();
            if (ver != lastSubmittedQueueVersion) {
                lastSubmittedQueueVersion = ver;
                lastSubmittedLocked = busy;
                queueAdapter.updateVirtualList(itemCount, busy, true);
            } else if (lastSubmittedLocked != busy) {
                lastSubmittedLocked = busy;
                queueAdapter.setLocked(busy);
            }
            findViewById(R.id.btnBatchFolder).setEnabled(!busy);
            findViewById(R.id.btnBatchAddMore).setEnabled(!busy);
            findViewById(R.id.btnBatchClear).setEnabled(!busy);
        }

        // 2. Result summary & palette telemetry card
        CompressionSession.RunSummary summary = session.getLastSummary();
        boolean showResult = (!busy && summary != null);
        if (showResult) {
            boolean newlyShown = !resultCardWasVisible;
            resultCardWasVisible = true;
            cardResult.setVisibility(View.VISIBLE);
            if (newlyShown && isAnimationsEnabled()) {
                cardResult.animate().cancel();
                cardResult.setAlpha(0f);
                cardResult.setTranslationY(-8f * getResources().getDisplayMetrics().density);
                cardResult.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220L)
                        .setInterpolator(new DecelerateInterpolator(1.5f))
                        .start();
            } else if (!isAnimationsEnabled()) {
                cardResult.animate().cancel();
                cardResult.setAlpha(1f);
                cardResult.setTranslationY(0f);
            }

            boolean resumable = session.hasResumableWork();
            if (summary.doneCount > 0) {
                int headerColor = ContextCompat.getColor(this,
                        resumable ? R.color.atom_accent : R.color.atom_success);
                cardResult.setStrokeColor(headerColor);
                tvResultTitle.setTextColor(headerColor);

                String origStr = PngFormatUtils.formatFileSize(summary.totalOriginalBytes, loc);
                String compStr = PngFormatUtils.formatFileSize(summary.totalCompressedBytes, loc);
                long savedBytes = Math.max(0L, summary.totalOriginalBytes - summary.totalCompressedBytes);
                String savedStr = PngFormatUtils.formatFileSize(savedBytes, loc);
                double pct = PngFormatUtils.calculateSavingsPercent(summary.totalOriginalBytes, summary.totalCompressedBytes);

                PngTaskItem firstDone = session.getFirstDoneItem();

                if (summary.totalCount == 1 && firstDone != null) {
                    tvResultTitle.setText(R.string.result_card_title);
                    tvResultSavings.setText(getString(R.string.result_saved_bytes, origStr, compStr, savedStr, pct));

                    resultSwatchBar.setSwatchColors(firstDone.topSwatchColors);
                    StringBuilder tele = new StringBuilder();
                    if (firstDone.outputFormat == CompressionConfig.OutputFormat.PNG && firstDone.actualColorCount > 0) {
                        tele.append(getString(R.string.result_telemetry_png,
                                firstDone.actualColorCount, firstDone.quantizationQuality, firstDone.durationMs));
                    } else {
                        tele.append(getString(R.string.result_telemetry_webp,
                                firstDone.quantizationQuality, firstDone.durationMs));
                    }
                    if (firstDone.outputWidth > 0 && (firstDone.outputWidth != firstDone.width || firstDone.outputHeight != firstDone.height)) {
                        tele.append(getString(R.string.result_telemetry_dims,
                                firstDone.width, firstDone.height, firstDone.outputWidth, firstDone.outputHeight));
                    }
                    tvResultTelemetry.setText(tele.toString());
                    tvResultTelemetry.setVisibility(View.VISIBLE);

                    String savedLine = getString(R.string.result_saved_to,
                            summary.lastLocationLabel != null ? summary.lastLocationLabel : "Pictures/Atomize");
                    if (firstDone.targetUnreachable && customTargetKb > 0) {
                        String cap = PngFormatUtils.formatFileSize((long) customTargetKb * 1024L, loc);
                        savedLine = savedLine + "\n" + getString(R.string.result_target_unreachable, cap);
                    }
                    tvResultDetail.setText(savedLine);
                } else {
                    tvResultTitle.setText(getString(
                            resumable ? R.string.result_card_paused_title : R.string.result_card_batch_title,
                            summary.doneCount));
                    tvResultSavings.setText(getString(R.string.result_batch_totals, origStr, compStr, savedStr, pct));
                    if (firstDone != null && firstDone.topSwatchColors != null && firstDone.topSwatchColors.length > 0) {
                        resultSwatchBar.setSwatchColors(firstDone.topSwatchColors);
                    } else {
                        resultSwatchBar.setVisibility(View.GONE);
                    }
                    if (summary.totalDurationMs > 1L) {
                        tvResultTelemetry.setText(summary.totalDurationMs + " ms");
                        tvResultTelemetry.setVisibility(View.VISIBLE);
                    } else {
                        tvResultTelemetry.setVisibility(View.GONE);
                    }

                    String breakdown = getString(R.string.result_batch_extra,
                            summary.doneCount, summary.skippedCount, summary.failedCount);
                    String folder = summary.lastLocationLabel != null
                            ? getString(R.string.result_saved_to, summary.lastLocationLabel)
                            : "";
                    String detail = folder.isEmpty() ? breakdown : breakdown + "\n" + folder;
                    if (summary.hasTargetUnreachable && customTargetKb > 0) {
                        String cap = PngFormatUtils.formatFileSize((long) customTargetKb * 1024L, loc);
                        detail = detail + "\n" + getString(R.string.result_target_unreachable, cap);
                    }
                    tvResultDetail.setText(detail);
                }

                boolean hasComparable = firstDone != null && firstDone.canCompare();
                tvResultSavings.setVisibility(View.VISIBLE);
                btnResultCompare.setVisibility(hasComparable ? View.VISIBLE : View.GONE);
                btnResultZipShare.setVisibility(
                        summary.doneCount >= 2 && summary.doneCount <= PngStorageManager.MAX_ZIP_ITEMS
                                ? View.VISIBLE : View.GONE);
                btnResultShare.setVisibility(View.VISIBLE);
                btnResultReset.setVisibility(resumable ? View.GONE : View.VISIBLE);
            } else if (summary.cancelled) {
                int warnColor = ContextCompat.getColor(this, R.color.atom_warning);
                cardResult.setStrokeColor(warnColor);
                tvResultTitle.setTextColor(warnColor);
                tvResultTitle.setText(R.string.result_card_cancelled_title);
                tvResultSavings.setVisibility(View.GONE);
                resultSwatchBar.setVisibility(View.GONE);
                tvResultTelemetry.setVisibility(View.GONE);
                tvResultDetail.setText(getString(R.string.result_cancelled, summary.doneCount));
                btnResultCompare.setVisibility(View.GONE);
                btnResultZipShare.setVisibility(View.GONE);
                btnResultShare.setVisibility(View.GONE);
                btnResultReset.setVisibility(View.VISIBLE);
            } else if (summary.skippedCount > 0 && summary.failedCount == 0) {
                int warnColor = ContextCompat.getColor(this, R.color.atom_warning);
                cardResult.setStrokeColor(warnColor);
                tvResultTitle.setTextColor(warnColor);
                tvResultTitle.setText(R.string.result_card_skipped_title);
                tvResultSavings.setVisibility(View.GONE);
                resultSwatchBar.setVisibility(View.GONE);
                tvResultTelemetry.setVisibility(View.GONE);
                PngTaskItem first = session.getSingleItem();
                long bytes = first != null ? first.originalBytes : stats.totalOriginalBytes;
                tvResultDetail.setText(getString(R.string.result_skipped_larger,
                        PngFormatUtils.formatFileSize(bytes, loc)));
                btnResultCompare.setVisibility(View.GONE);
                btnResultZipShare.setVisibility(View.GONE);
                btnResultShare.setVisibility(View.GONE);
                btnResultReset.setVisibility(View.VISIBLE);
            } else {
                int errColor = ContextCompat.getColor(this, R.color.atom_error);
                cardResult.setStrokeColor(errColor);
                tvResultTitle.setTextColor(errColor);
                tvResultTitle.setText(R.string.result_card_failed_title);
                tvResultSavings.setVisibility(View.GONE);
                resultSwatchBar.setVisibility(View.GONE);
                tvResultTelemetry.setVisibility(View.GONE);
                String reason = "";
                PngTaskItem first = session.getFirstFailedItem();
                if (first != null) {
                    if (first.errorCode == NativePngQuant.ERR_QUALITY_TOO_LOW) {
                        reason = getString(R.string.msg_quality_too_low, buildCurrentConfig().minQuality);
                    } else if (first.errorCode == NativePngQuant.ERR_OOM) {
                        reason = getString(R.string.msg_oom_skipped);
                    } else {
                        reason = getString(R.string.msg_native_failed, first.errorCode,
                                first.errorDetail != null ? first.errorDetail : "");
                    }
                }
                tvResultDetail.setText(reason);
                btnResultCompare.setVisibility(View.GONE);
                btnResultZipShare.setVisibility(View.GONE);
                btnResultShare.setVisibility(View.GONE);
                btnResultReset.setVisibility(View.VISIBLE);
            }
        } else {
            resultCardWasVisible = false;
            cardResult.animate().cancel();
            cardResult.setAlpha(1f);
            cardResult.setTranslationY(0f);
            cardResult.setVisibility(View.GONE);
        }

        // 3. Controls enabled state while running/importing
        setControlsEnabled(!busy);

        // 4. Bottom primary action vs running/importing progress bar
        if (busy) {
            updateRunningBarOnly();
        } else {
            runningBarContainer.setVisibility(View.GONE);
            btnPrimaryAction.setVisibility(View.VISIBLE);
            if (itemCount == 0) {
                btnPrimaryAction.setText(R.string.select_photo);
            } else if (session.hasResumableWork()) {
                btnPrimaryAction.setText(getString(R.string.atomize_resume_cta, session.getRemainingCount()));
            } else if (itemCount == 1) {
                if (selectedOutFmt == CompressionConfig.OutputFormat.PNG) {
                    btnPrimaryAction.setText(R.string.atomize_single_cta_png);
                } else {
                    btnPrimaryAction.setText(R.string.atomize_single_cta_webp);
                }
            } else {
                btnPrimaryAction.setText(getString(R.string.atomize_batch_cta, itemCount));
            }
        }
    }

    private void setControlsEnabled(boolean enabled) {
        presetSegmentedControl.setEnabled(enabled);
        sliderMaxQuality.setEnabled(enabled);
        sliderMinQuality.setEnabled(enabled);
        colorSegmentedControl.setEnabled(enabled);
        switchDithering.setEnabled(enabled);
        targetSizeSegmentedControl.setEnabled(enabled);
        btnTargetCustomKb.setEnabled(enabled);
        formatSegmentedControl.setEnabled(enabled);
        resizeSegmentedControl.setEnabled(enabled);
        switchTrimTransparent.setEnabled(enabled);
        trimMarginSegmentedControl.setEnabled(enabled);
        switchUltraCompress.setEnabled(enabled);
        switchStripMetadata.setEnabled(enabled);
        btnChangeFolder.setEnabled(enabled);
        btnResetFolder.setEnabled(enabled);
        switchAskFilename.setEnabled(enabled);
    }

    private boolean isAnimationsEnabled() {
        try {
            float scale = Settings.Global.getFloat(
                    getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
            );
            return scale > 0f;
        } catch (Exception e) {
            return true;
        }
    }

    private void showCompareDialog(PngTaskItem item) {
        if (!item.canCompare()) {
            return;
        }
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_compare, null);
        TextView tvOrig = dialogView.findViewById(R.id.tvCompareOriginal);
        TextView tvComp = dialogView.findViewById(R.id.tvCompareCompressed);
        CompareImageView compareView = dialogView.findViewById(R.id.compareImageView);
        TactileSegmentedControl backdropCtrl = dialogView.findViewById(R.id.compareBackdropControl);
        MaterialButton btnResetZoom = dialogView.findViewById(R.id.btnCompareResetZoom);

        backdropCtrl.setShowLedDot(false);
        backdropCtrl.setSegments(new String[]{
                getString(R.string.preview_backdrop_checker),
                getString(R.string.preview_backdrop_dark),
                getString(R.string.preview_backdrop_light)
        });
        backdropCtrl.setSelectedIndex(backdropMode, false, false);
        compareView.setBackdropMode(backdropMode);
        backdropCtrl.setOnSegmentSelectedListener((idx, fromUser) -> compareView.setBackdropMode(idx));
        btnResetZoom.setOnClickListener(v -> compareView.resetZoom());

        Locale loc = AppLocaleHelper.getSystemResolvedLocale();
        String origStr = PngFormatUtils.formatFileSize(item.originalBytes, loc);
        String compStr = PngFormatUtils.formatFileSize(item.compressedBytes, loc);
        double pct = PngFormatUtils.calculateSavingsPercent(item.originalBytes, item.compressedBytes);

        tvOrig.setText(getString(R.string.compare_original_label, origStr));
        tvComp.setText(getString(R.string.compare_compressed_label, compStr, pct));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.compare_dialog_title)
                .setView(dialogView)
                .setPositiveButton(R.string.confirmText, null)
                .create();
        dialog.show();

        ioExecutor.execute(() -> {
            // Higher resolution decode so 5x pinch loupe stays razor sharp; falls back to content URIs on large batches
            Bitmap before = PngStorageManager.decodePreviewBitmap(
                    getApplicationContext(), item.cachedInputPath, item.sourceUri, 2048, 2048);
            Bitmap after = PngStorageManager.decodePreviewBitmap(
                    getApplicationContext(), item.cachedOutputPath, item.savedUri, 2048, 2048);
            runOnUiThread(() -> {
                if (dialog.isShowing()) {
                    compareView.setBitmaps(before, after, item.trimmedNormalizedRect);
                }
            });
        });
    }

    private void shareBatchAsZip() {
        if (zipPacking) {
            return;
        }
        int doneCount = session.getStats().doneCount;
        if (doneCount == 0) {
            return;
        }
        if (doneCount > PngStorageManager.MAX_ZIP_ITEMS) {
            showSnackbar(getString(R.string.msg_zip_too_many, doneCount, PngStorageManager.MAX_ZIP_ITEMS));
            return;
        }
        zipPacking = true;
        btnResultZipShare.setEnabled(false);
        showSnackbar(getString(R.string.msg_zip_packing, doneCount));
        ioExecutor.execute(() -> {
            try {
                List<PngTaskItem> doneItems = session.queryDoneItems(
                        getApplicationContext(),
                        PngStorageManager.MAX_ZIP_ITEMS
                );
                Uri zipUri = PngStorageManager.createBatchZipShareUri(getApplicationContext(), doneItems, null, null);
                runOnUiThread(() -> {
                    zipPacking = false;
                    btnResultZipShare.setEnabled(true);
                    if (zipUri == null) {
                        showSnackbar(getString(R.string.msg_share_no_app));
                        return;
                    }
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType("application/zip");
                    intent.putExtra(Intent.EXTRA_STREAM, zipUri);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(Intent.createChooser(intent, getString(R.string.msg_share_zip_title)));
                    } catch (Exception e) {
                        showSnackbar(getString(R.string.msg_share_no_app));
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    zipPacking = false;
                    btnResultZipShare.setEnabled(true);
                    showSnackbar(getString(R.string.msg_zip_failed,
                            e.getMessage() != null ? e.getMessage() : ""));
                });
            }
        });
    }

    private void shareCompletedResults() {
        int doneCount = session.getStats().doneCount;
        if (doneCount == 0) {
            return;
        }
        if (doneCount > PngStorageManager.MAX_ZIP_ITEMS) {
            showSnackbar(getString(R.string.msg_share_saved_in_folder, doneCount));
            return;
        }
        if (doneCount > MAX_DIRECT_SHARE_URIS) {
            Snackbar.make(rootContainer, getString(R.string.msg_share_too_many_use_zip, doneCount), Snackbar.LENGTH_LONG)
                    .setAnchorView(R.id.bottomActionBar)
                    .setAction(R.string.action_share_zip, v -> shareBatchAsZip())
                    .show();
            return;
        }
        ioExecutor.execute(() -> {
            List<PngTaskItem> doneItems = session.queryDoneItems(getApplicationContext(), MAX_DIRECT_SHARE_URIS);
            ArrayList<Uri> uris = new ArrayList<>();
            boolean anyWebp = false;
            boolean anyPng = false;
            for (PngTaskItem item : doneItems) {
                Uri shareUri = PngStorageManager.getShareableUri(getApplicationContext(), item);
                if (shareUri != null) {
                    uris.add(shareUri);
                    if (item.outputFormat == CompressionConfig.OutputFormat.PNG) anyPng = true;
                    else anyWebp = true;
                }
            }
            final String mime = (anyPng && anyWebp) ? "image/*" : (anyWebp ? "image/webp" : "image/png");
            runOnUiThread(() -> {
                if (uris.isEmpty()) {
                    showSnackbar(getString(R.string.msg_share_no_app));
                    return;
                }
                Intent shareIntent;
                if (uris.size() == 1) {
                    shareIntent = new Intent(Intent.ACTION_SEND);
                    shareIntent.setType(mime);
                    shareIntent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                } else {
                    shareIntent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                    shareIntent.setType(mime);
                    shareIntent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                }
                shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    startActivity(Intent.createChooser(shareIntent, getString(R.string.msg_share_chooser_title)));
                } catch (RuntimeException e) {
                    // Defends against Binder TransactionTooLargeException on OEM devices with tight IPC limits
                    Snackbar.make(rootContainer, getString(R.string.msg_share_too_many_use_zip, doneCount), Snackbar.LENGTH_LONG)
                            .setAnchorView(R.id.bottomActionBar)
                            .setAction(R.string.action_share_zip, v -> shareBatchAsZip())
                            .show();
                }
            });
        });
    }

    private void showSnackbar(String message) {
        Snackbar.make(rootContainer, message, Snackbar.LENGTH_LONG)
                .setAnchorView(R.id.bottomActionBar)
                .show();
    }
}
