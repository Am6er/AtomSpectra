package org.fe57.atomspectra;

import android.annotation.SuppressLint;
import android.app.ActionBar;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.widget.ImageButton;
import android.view.SubMenu;
import android.view.View;
import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot.Average;
import android.view.WindowManager;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class AtomSpectraSpectrogram extends Activity implements GestureDetector.OnDoubleTapListener, GestureDetector.OnGestureListener {
    private boolean isActive;

    // exporting state
    private static volatile boolean isExportingSpectrum = false;
    private static CancellationToken exportSpectrumCancellationToken = null;
    private static AlertDialog spectrumExportingDialog = null;

    private static final int CBIN_MENU_ID_BASE = 1000; // item id = base + channel binning value

    private SharedPreferences sharedPreferences;
    private GestureDetector gestureDetector;

    private Menu optionsMenu;
    final SpectrogramDialogs dialogs = new SpectrogramDialogs();
    SpectrogramIntervals intervals;
    private SpectrogramColors colors;
    private SpectrogramColors.Draft restoreColors;
    private SpectrogramLoader loader;
    private SpectrogramPicker picker;
    private SpectrogramArchive titledSource;
    private SpectrogramSearchDialog search;
    private SpectrogramSearchDialog.State restoreSearch;
    private boolean ignoreTap;

    @Override
    protected void attachBaseContext(Context newBase) {
        String lang = PrefHelper.getLocale(newBase);
        super.attachBaseContext(LocaleContextWrapper.wrap(newBase, lang));
    }

    @SuppressLint({"SetTextI18n", "ClickableViewAccessibility"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_atom_spectra_spectrogram);
        // The plot and its neighbours cover the content. Keep the theme's launch
        // background only until the layout is installed.
        getWindow().setBackgroundDrawable(null);
        sharedPreferences = PrefHelper.getASSharedPreferences(this);
        SpectrogramUIViewState.instance.loadFromPreferences(sharedPreferences);

        ActionBar bar = getActionBar();
        if (bar != null) bar.hide();
        getWindow().setStatusBarColor(0xff000000);
        bindHeader(findViewById(android.R.id.content), () -> {});
        picker = SpectrogramPicker.restore(this, savedInstanceState, this::openFiles);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // intents
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(Constants.ACTION.ACTION_CLOSE_SPECTROGRAM);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_UPDATED);
        intentFilter.addAction(Constants.ACTION.ACTION_UPDATE_MENU);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED);
        androidx.core.content.ContextCompat.registerReceiver(this, mDataUpdateReceiver, intentFilter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);

        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leaveOrCancel);
        display = new SpectrogramDisplay(this, spgView, rangePreview, () -> {
            updateBackgroundMenu();
            updateSpectrogram(false);
        });
        for (int id : new int[]{R.id.spgSelect, R.id.spgBackground}) {
            boolean bg = id == R.id.spgBackground;
            View button = findViewById(id);
            button.setOnClickListener(v -> {
                if (spgView.sliceArmed() || spgView.regionEdge(bg, true) < 0) display.chooseRegion(bg);
                else editRegion(bg);
            });
            button.setOnLongClickListener(v -> { display.regionOptions(bg); return true; });
        }
        findViewById(R.id.eventCurrent).setOnClickListener(v -> openSearch());
        findViewById(R.id.eventPrevious).setOnClickListener(v -> moveEvent(-1));
        findViewById(R.id.eventNext).setOnClickListener(v -> moveEvent(1));
        findViewById(R.id.recordHint).setOnClickListener(v -> chooseRecordingInterval());
        findViewById(R.id.recordInterval).setOnClickListener(v -> chooseRecordingInterval());
        findViewById(R.id.spgScaleInfo).setOnClickListener(v -> showDisplayOptions());
        findViewById(R.id.buttonPreviewToggle).setOnClickListener(this::onClick_previewToggle);
        findViewById(R.id.buttonExportSpectrum).setOnClickListener(v -> savePreview());

        // gestures
        gestureDetector = new GestureDetector(this, this);
        gestureDetector.setOnDoubleTapListener(this);

        spgView.setOnTouchListener((v, event) -> {
            // A second pinch can start before the previous page has arrived.
            // Keep automatic contrast suspended even for buffered events.
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) colors.touch(true);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) colors.touch(false);
            if (navigator.deferTouch(event)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                AtomSpectraSpectrogramView.SelectionBound hit = spgView.rowAt(event.getY());
                ignoreTap = spgView.sliceTarget(event);
                if (ignoreTap) {
                    // The detector will not receive this DOWN to cancel a pending single tap.
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { gestureDetector.onTouchEvent(cancel); } finally { cancel.recycle(); }
                    spgView.rates().clearPoint();
                    return false;
                }
                probeDown = event.getDownTime();
                probeRow = -1;
                if (hit != null) {
                    AtomSpectraSpectrogramData.Snapshot page = spgView.getSnapshot();
                    probeArchive = new java.lang.ref.WeakReference<>(page.source);
                    probeRow = page.globalRow(hit);
                    probeColumn = spgView.probeColumnAt(event.getX(), hit);
                }
                repeatProbe = hit != null && spgView.rates().inspecting()
                        && spgView.rates().matches(probeRow, probeColumn);
                spgView.rates().clearPoint();
            }
            if (!ignoreTap) {
                if (action == MotionEvent.ACTION_UP && !spgView.isTapRelease(event)) {
                    // Without a MOVE the platform can still report a tap after a full drag.
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { gestureDetector.onTouchEvent(cancel); } finally { cancel.recycle(); }
                } else gestureDetector.onTouchEvent(event);
            }
            return false;
        });

        // wire region handles + preview
        if (spgView != null) {
            navigator = new SpectrogramNavigator(this, spgView, () -> {
                updateSpectrogram(false);
                updateMapMenu();
            });
            intervals = new SpectrogramIntervals(this, navigator);
            colors = new SpectrogramColors(this, spgView, navigator);
            spgView.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onColorChanged() { colors.showScale(); }
                @Override public void onTimeAxisTap(float x, float y) {
                    spgView.inspectPause(x, y, display);
                }
                @Override public void onEnergyAxisTap() { energyRange(); }
                @Override public void onSliceChanged() {
                    if (!spgView.drawingSlice()) updateSlice();
                    else if (!sliceUpdatePosted) {
                        sliceUpdatePosted = true;
                        // The handles track every MOVE. Limit TextView relayouts
                        // while dragging, with an immediate first and final label.
                        long delay = Math.max(0, nextSliceLabel - android.os.SystemClock.uptimeMillis());
                        spgView.postOnAnimationDelayed(drawSliceLabels, delay);
                    }
                }
                @Override public void onStopPan() { navigator.interruptPan(); }
                @Override public void onTimePinch(int group, long focus, boolean overview,
                                                  AtomSpectraSpectrogramView.TimeAnchor point) {
                    if (overview) navigator.fitRecording(point);
                    else applySpectrumBin(group, focus, point);
                }
                @Override public void onLivePageExpanded() {
                    if (AtomSpectraSpectrogramData.instance.releaseShortPage(spgView.getSnapshot())) {
                        // Keep the first row fixed. The refreshed viewport decides
                        // whether the newest row is visible, including any gaps.
                        SpectrogramUIViewState.instance.autoScroll = false;
                        updateSpectrogram(false);
                    }
                }
                @Override public void onChannelPinch(int group, int offset, SpectrogramUIViewState.EnergyRequest request) {
                    changeChannels(group, offset, request);
                }
                @Override public void onTimePan(int dy, int overflow) {
                    navigator.pan(dy, overflow);
                }
                @Override public void onViewportChanged() {
                    navigator.viewportChanged();
                    colors.viewportChanged();
                }
                @Override
                public void onRowSelectionChanged() {
                    updateSlice();
                    syncRegionsToPreview();
                    display.selectionChanged();
                }
                @Override public void onRateSelection(long first, long last) { display.select(first, last); }
                @Override public void onRateAxis(boolean peak) { display.editAxis(peak); }

                @Override
                public void onVisibleChannelsChanged(int startChannel, int endChannel) {
                    colors.viewportChanged();
                    AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
                    if (preview != null && SpectrogramUIViewState.instance.previewVisible) {
                        setPreviewChannelRange(preview, spgView, startChannel, endChannel);
                    }
                }
            });
        }

        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        spgView.rates().bind(this::chooseCharts, this::chooseBand);
        // preview visibility
        AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
        if (preview != null) {
            findViewById(R.id.spgPreviewPanel).setVisibility(state.previewVisible ? View.VISIBLE : View.GONE);
            preview.setCurveColors(0xff70baff, 0xffffcc66);
            bindPreviewStyle(findViewById(R.id.spgPreviewActions), preview);
            findViewById(R.id.spvExpand).setOnClickListener(v -> {
                dialogs.pending = null;
                display.compare(null);
            });
            preview.setOnClickListener(v -> preview.inspectPoint());
            preview.setContentDescription(getString(R.string.spg_ui_preview));
            SpectrogramComparison modes = findViewById(R.id.spgComparison);
            modes.bind(state.comparison, chosen -> {
                state.comparison = chosen;
                preview.setMode(chosen);
            });
        }
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        if (archive != null && !archive.live && savedInstanceState != null
                && archive.id.equals(savedInstanceState.getString("viewportArchive"))) {
            spgView.restoreOnLayout(savedInstanceState.getLong("viewportCenter", -1),
                    savedInstanceState.getBoolean("viewportSlice"));
        }
        Object savedDialog = getLastNonConfigurationInstance();
        if (savedDialog instanceof SpectrogramDialogs.State) {
            dialogs.pending = (SpectrogramDialogs.State) savedDialog;
            savedDialog = dialogs.pending.underlying;
        }
        if (savedDialog instanceof SpectrogramColors.Draft)
            restoreColors = (SpectrogramColors.Draft) savedDialog;
        if (savedDialog instanceof SpectrogramLoader) {
            loader = (SpectrogramLoader) savedDialog;
            loader.attach(this, this::opened, () -> loader = null);
        }
        if (savedDialog instanceof SpectrogramSearchDialog.State) {
            restoreSearch = (SpectrogramSearchDialog.State) savedDialog;
        }
        if (savedDialog instanceof SpectrogramCompareDialog.State)
            display.compare((SpectrogramCompareDialog.State) savedDialog);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (picker != null) picker.save(out);
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
        if (page == null || page.source == null || page.source.live) return;
        out.putString("viewportArchive", page.source.id);
        out.putLong("viewportCenter", page.globalRow(plot.captureViewportCenterAnchor()));
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        long start = page.globalRow(state.fgSelected ? state.fgLeftBound : state.bgLeftBound);
        long end = page.globalRow(state.fgSelected ? state.fgRightBound : state.bgRightBound);
        out.putBoolean("viewportSlice", (state.previewVisible || findViewById(R.id.eventNav).isShown())
                && (state.fgSelected || state.bgSelected)
                && start >= 0 && start >= navigator.visibleFirst() && end <= navigator.visibleLast());
    }

    @Override public Object onRetainNonConfigurationInstance() {
        if (loader != null) return loader;
        if (dialogs.pending != null) return dialogs.pending;
        SpectrogramColors.Draft draft = colors.retain();
        if (draft != null) return draft;
        intervals.savePicker();
        return dialogs.retain(search != null && search.visible() ? search.retain() : display.retain());
    }

    private static final String PREVIEW_SMOOTH = "spg-preview-smooth", PREVIEW_BARS = "spg-preview-bars";

    void bindPreviewStyle(View actions, AtomSpectraSpectrogramPreviewView preview) {
        actions.findViewById(R.id.spvSmooth).setOnClickListener(v -> toggleStyle(PREVIEW_SMOOTH, actions, preview));
        actions.findViewById(R.id.spvBars).setOnClickListener(v -> toggleStyle(PREVIEW_BARS, actions, preview));
        showPreviewStyle(actions, preview);
    }

    private void toggleStyle(String key, View actions, AtomSpectraSpectrogramPreviewView preview) {
        sharedPreferences.edit().putBoolean(key, !sharedPreferences.getBoolean(key, false)).apply();
        showPreviewStyle(actions, preview);
        // Keep the inline view in sync when the expanded comparison changes.
        if (actions != findViewById(R.id.spgPreviewActions))
            showPreviewStyle(findViewById(R.id.spgPreviewActions), findViewById(R.id.viewSpectrogramPreview));
    }

    private void showPreviewStyle(View actions, AtomSpectraSpectrogramPreviewView preview) {
        boolean smooth = sharedPreferences.getBoolean(PREVIEW_SMOOTH, false);
        boolean bars = sharedPreferences.getBoolean(PREVIEW_BARS, false);
        ImageButton filter = actions.findViewById(R.id.spvSmooth);
        filter.setSelected(smooth);
        filter.setColorFilter(smooth ? 0xff68e0ea : 0xffe1e8eb);
        filter.setContentDescription(getString(smooth ? R.string.spv_unsmooth : R.string.spv_smooth));
        ImageButton style = actions.findViewById(R.id.spvBars);
        style.setImageResource(bars ? R.drawable.spv_bars : R.drawable.spv_line);
        style.setContentDescription(getString(bars ? R.string.spv_show_line : R.string.spv_show_bars));
        preview.setStyle(smooth, bars);
    }

    private void syncRegionsToPreview() {
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
        if (spgView == null || spgView.drawingSlice()) {
            return;
        }
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.setSelection(
                spgView.getBgLeftHandleRow(),
                spgView.getBgRightHandleRow(),
                spgView.getFgLeftHandleRow(),
                spgView.getFgRightHandleRow());
        if (preview == null || !state.previewVisible) {
            rangePreview.cancel();
            return;
        }
        if (state.bgLeftBound == null || state.bgRightBound == null || state.fgLeftBound == null || state.fgRightBound == null) {
            preview.setSpectra(null, null, null, null);
            return;
        }
        // the selection refers to the rendered snapshot, so the preview is computed from it too
        AtomSpectraSpectrogramData.Snapshot snapshot = spgView.getSnapshot();
        if (snapshot == null) {
            return;
        }
        boolean signal = state.fgSelected && !state.fgLost;
        boolean background = state.backgroundVisible && state.bgSelected && !state.bgLost;
        preview.hideLastRawChannel(snapshot.source != null && state.hideLast);
        SpectrogramComparison modes = findViewById(R.id.spgComparison);
        boolean both = signal && background;
        modes.setVisibility(both ? View.VISIBLE : View.GONE);
        findViewById(R.id.spgPreviewActions).setVisibility(signal || background ? View.VISIBLE : View.GONE);
        TextView name = findViewById(R.id.spgPreviewName);
        name.setVisibility(both ? View.GONE : View.VISIBLE);
        String title = getString(signal ? R.string.event_sliced : R.string.event_bg);
        if (!title.contentEquals(name.getText())) name.setText(title);
        int color = signal ? 0xffffcc66 : 0xff70baff;
        if (name.getCurrentTextColor() != color) name.setTextColor(color);
        modes.select(state.comparison);
        preview.setMode(signal && background ? state.comparison : SpectrogramComparison.Mode.OVERLAY);
        if (!signal && !background) {
            rangePreview.cancel();
            preview.showStatus(getString(R.string.spg_select_prompt));
            return;
        }
        // Even a native-time snapshot stores reduced energy channels. Read the
        // selected source rows before filtering or comparing either preview.
        if (snapshot.source != null) {
            if (signal && snapshot.noExposure(state.fgLeftBound, state.fgRightBound)) {
                rangePreview.cancel();
                updateExportButton();
                preview.showStatus(getString(R.string.event_no_data));
                return;
            }
            setPreviewChannelRange(preview, spgView, spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
            rangePreview.load(this, preview, snapshot.source,
                    signal ? snapshot.range(state.fgLeftBound, state.fgRightBound) : null,
                    background ? snapshot.range(state.bgLeftBound, state.bgRightBound) : null);
            return;
        }
        rangePreview.cancel();
        updateExportButton();
        Average bg = background ? snapshot.average(state.bgLeftBound.segmentIndex, state.bgLeftBound.rowIndex,
                state.bgRightBound.segmentIndex, state.bgRightBound.rowIndex) : null;
        Average fg = signal ? snapshot.average(state.fgLeftBound.segmentIndex, state.fgLeftBound.rowIndex,
                state.fgRightBound.segmentIndex, state.fgRightBound.rowIndex) : null;
        // Zero-duration rows do not determine the scale of a selection.
        Average scale = fg != null ? fg : bg;
        if (signal && fg == null) {
            preview.showStatus(getString(R.string.event_no_data));
            return;
        }
        boolean incompatible = signal && background && !snapshot.comparable(fg, bg);
        if (incompatible) bg = null;
        int[] channels = null;
        double[] energies = null;
        if (scale != null) {
            if (snapshot.hasCalibration(scale.segment, scale.row)) {
                energies = new double[scale.rates.length];
                for (int i = 0; i < energies.length; i++)
                    energies[i] = snapshot.channelToEnergy(scale.segment, scale.row, i);
            } else {
                channels = new int[scale.rates.length];
                for (int i = 0; i < channels.length; i++)
                    channels[i] = snapshot.originalChannel(scale.segment, scale.row, i);
            }
        }
        preview.setSpectra(bg == null ? null : bg.rates, fg == null ? null : fg.rates, energies, channels);
        if (incompatible) preview.setReferenceUnavailable();
        setPreviewChannelRange(preview, spgView, spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
    }

    // The heatmap uses reduced bins. The preview uses original channels.
    static void setPreviewChannelRange(AtomSpectraSpectrogramPreviewView preview,
                                       AtomSpectraSpectrogramView plot, int first, int last) {
        AtomSpectraSpectrogramData.Snapshot snapshot = plot.getSnapshot();
        if (snapshot == null || first < 0 || last < first || first >= snapshot.channelCount()) {
            preview.setVisibleChannelRange(-1, -1);
            return;
        }
        preview.setVisibleChannelRange(first, Math.min(last, snapshot.channelCount() - 1), snapshot.source != null);
    }

    @Override
    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
        AtomSpectraSpectrogramView plot=findViewById(R.id.viewSpectrogram);
        if (plot.consumedSliceTouch(e)) return false;
        if (!plot.isTouchInContentArea(e.getX(), e.getY())) return false;
        AtomSpectraSpectrogramView.SelectionBound b=plot.rowAt(e.getY());
        AtomSpectraSpectrogramData.Snapshot snap=plot.getSnapshot();
        if(b==null || snap==null) return false;
        int column = plot.probeColumnAt(e.getX(), b);
        // GestureDetector waits for a possible double tap. A different page can
        // take the same screen coordinates while that confirmation is pending.
        if (probeDown == e.getDownTime() && (probeRow != snap.globalRow(b)
                || probeArchive.get() != snap.source || probeColumn != column)) return false;
        if (!repeatProbe) showProbe(plot, b, column);
        repeatProbe = false;
        return true;
    }

    private boolean repeatProbe;
    private long probeDown = Long.MIN_VALUE, probeRow;
    private int probeColumn;
    private java.lang.ref.WeakReference<SpectrogramArchive> probeArchive = new java.lang.ref.WeakReference<>(null);

    private void showProbe(AtomSpectraSpectrogramView plot, AtomSpectraSpectrogramView.SelectionBound row, int column) {
        if (plot.holdingDifference()) return;
        AtomSpectraSpectrogramData.Snapshot page = plot.getSnapshot();
        SpectrogramProbe reading = plot.inspectPoint(row, column);
        View bar = findViewById(R.id.probeBar), controls = findViewById(R.id.spgControlPanel);
        TextView probe = findViewById(R.id.spgProbe);
        plot.rates().markCell(row, column, hit -> showProbe(plot, hit, column), () -> {
            bar.setVisibility(View.GONE);
            controls.setVisibility(View.VISIBLE);
            probe.setOnClickListener(null);
            findViewById(R.id.probeUp).setOnClickListener(null);
            findViewById(R.id.probeDown).setOnClickListener(null);
        });
        controls.setVisibility(View.INVISIBLE);
        bar.setVisibility(View.VISIBLE);
        probe.setText(getString(R.string.probe_caption, reading.stamp, reading.band, reading.rates));
        probe.setContentDescription(probe.getText() + " · " + getString(R.string.spg_row));
        for (int direction : new int[]{-1, 1}) {
            View button = findViewById(direction < 0 ? R.id.probeUp : R.id.probeDown);
            boolean enabled = plot.adjacentRow(row, direction) != null;
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : .35f);
            button.setOnClickListener(v -> {
                AtomSpectraSpectrogramData.Snapshot current = plot.getSnapshot();
                if (current == null || current.source != page.source) return;
                AtomSpectraSpectrogramView.SelectionBound hit = current.atRow(reading.first);
                if (hit == null) return;
                AtomSpectraSpectrogramView.SelectionBound next = plot.adjacentRow(hit, direction);
                if (next != null) showProbe(plot, next, column);
            });
        }
        probe.setOnClickListener(v -> {
            SpectrogramSheet sheet = new SpectrogramSheet(this, R.string.spg_row);
            reading.describe(sheet);
            if (page.source != null) {
                if (reading.last > reading.first) sheet.option(R.string.spg_at_row, () -> {
                    if (AtomSpectraSpectrogramData.instance.archive() == page.source) navigator.detail(reading.first);
                }).setText(getString(R.string.spg_at_row, reading.first + 1));
                sheet.accept(R.string.probe_select, () -> {
                    sheet.dismiss();
                    AtomSpectraSpectrogramData.Snapshot current = renderedSnapshot();
                    if (current == null || current.source != page.source || current.atRow(reading.first) == null
                            || current.atRow(reading.last) == null) {
                        ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
                        return;
                    }
                    plot.rates().clearPoint();
                    SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                    state.selectRegion(false);
                    state.fgLeftBound = current.project(reading.first);
                    state.fgRightBound = current.project(reading.last);
                    updateSpectrogram(false);
                });
            }
            sheet.cancelButton();
            sheet.show();
            long first = reading.first;
            dialogs.track(sheet, a -> {
                AtomSpectraSpectrogramView next = a.findViewById(R.id.viewSpectrogram);
                AtomSpectraSpectrogramData.Snapshot snapshot = next.getSnapshot();
                if (snapshot != null && snapshot.atRow(first) != null) {
                    a.showProbe(next, snapshot.atRow(first), column);
                    a.findViewById(R.id.spgProbe).performClick();
                }
            });
        });
    }

    @Override
    public boolean onDoubleTap(MotionEvent e) {
        switch (SpectrogramUIViewState.instance.scale) {
            case AtomSpectraSpectrogramView.SCALE_LIN:
                applyScale(AtomSpectraSpectrogramView.SCALE_SQRT);
                break;
            case AtomSpectraSpectrogramView.SCALE_SQRT:
                applyScale(AtomSpectraSpectrogramView.SCALE_LOG);
                break;
            case AtomSpectraSpectrogramView.SCALE_LOG:
                applyScale(AtomSpectraSpectrogramView.SCALE_LIN);
                break;
            default:
                applyScale(AtomSpectraSpectrogramView.SCALE_SQRT);
        }

        return true;
    }

    @Override
    public boolean onDoubleTapEvent(@NonNull MotionEvent e) {
        return false;
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.atom_spectra_spectrogram, menu);
        MenuHelper.showOverflowIcons(menu);
        optionsMenu = menu;
        buildChannelBinMenu();
        updateMapMenu();
        updateScalePaletteMenu();
        updateChannelBinMenu();
        updateBackgroundMenu();
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        updateMapMenu();
        updateScalePaletteMenu();
        updateChannelBinMenu();
        updateBackgroundMenu();
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        boolean available = archive != null && archive.total > 0;
        menu.findItem(R.id.action_spg_range).setEnabled(available);
        menu.findItem(R.id.action_spg_follow).setEnabled(available);
        menu.findItem(R.id.action_spectrogram_clear).setTitle(AtomSpectraService.isSpectrogramRecordingActive()
                ? R.string.spectrogram_clear : R.string.spg_close_view);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.spgPeaks) { showDisplayOptions(); return true; }
        if (item.getItemId() == R.id.spgTime) { timeOptions(); return true; }
        if (item.getItemId() == R.id.action_spg_range) { selectRows(); return true; }
        if (item.getItemId() == R.id.action_spg_follow) { navigator.follow(); return true; }
        if (item.getItemId() == R.id.action_spg_charts) {
            chooseCharts(); return true;
        }
        if (item.getItemId() == android.R.id.home) {
            leaveOrCancel();
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_view_map) {
            AtomSpectraMap.openSpectrogramMap(this);
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_settings) {
            startActivity(new Intent(this, AtomSpectraSpectrogramSettings.class));
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_spectrum_bin) {
            showSpectrumBinDialog();
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_clear) {
            clearSpectrogram();
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_show_background) {
            boolean next = !SpectrogramUIViewState.instance.backgroundVisible;
            SpectrogramUIViewState.instance.setBackgroundVisible(next, sharedPreferences);
            item.setChecked(next);
            updateSpectrogram(false);
            return true;
        }
        if (item.getItemId() == R.id.action_spectrogram_compact_gaps) {
            boolean next = !SpectrogramUIViewState.instance.compactGaps;
            SpectrogramUIViewState.instance.setCompactGaps(next, sharedPreferences);
            item.setChecked(next);
            updateSpectrogram(false);
            return true;
        }

        int id = item.getItemId();
        if (id == CBIN_MENU_ID_BASE) {
            fitAllChannels();
            return true;
        }
        if (id > CBIN_MENU_ID_BASE && id <= CBIN_MENU_ID_BASE + SpectrogramUIViewState.MAX_CBIN) {
            applyChannelBin(id - CBIN_MENU_ID_BASE);
            return true;
        }
        if (id == R.id.action_palette_iron) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_IRON);
            return true;
        }
        if (id == R.id.action_palette_lime) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_LIME);
            return true;
        }
        if (id == R.id.action_palette_yellow) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_YELLOW);
            return true;
        }
        if (id == R.id.action_palette_glow) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_GLOW);
            return true;
        }
        if (id == R.id.action_palette_gray) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_GRAY);
            return true;
        }
        if (id == R.id.action_palette_ocean) {
            applyPalette(AtomSpectraSpectrogramView.PALETTE_OCEAN);
            return true;
        }
        if (id == R.id.action_scale_lin) {
            applyScale(AtomSpectraSpectrogramView.SCALE_LIN);
            return true;
        }
        if (id == R.id.action_scale_sqrt) {
            applyScale(AtomSpectraSpectrogramView.SCALE_SQRT);
            return true;
        }
        if (id == R.id.action_scale_log) {
            applyScale(AtomSpectraSpectrogramView.SCALE_LOG);
            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    // Retain the identity of the displayed part, without keeping the whole page in the dialog.
    private Runnable closeAction(SpectrogramArchive source, SpectrogramArchive.Part tail) {
        return () -> closeCompleted(source, tail);
    }

    private void closeCompleted(SpectrogramArchive source, SpectrogramArchive.Part tail) {
        AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData.Snapshot page = renderedSnapshot();
        if (page == null || page.source != source || tail == null) return;
        long fg = page.globalRow(state.fgLeftBound), fgEnd = page.globalRow(state.fgRightBound);
        long bg = page.globalRow(state.bgLeftBound), bgEnd = page.globalRow(state.bgRightBound);
        boolean signal = state.fgSelected, background = state.bgSelected;
        if (!data.closeCompleted(source, tail)) {
            ToastHelper.showToastOnly(this, getString(R.string.close_changed));
            return;
        }
        navigator.cancel();
        rangePreview.cancel();
        if (search != null) { search.close(false); search = null; }
        AtomSpectraSpectrogramData.Snapshot next = data.takeSnapshot();
        resetRecording(data.getRecordingId(), next.source);
        if (signal && Math.min(fg, fgEnd) >= tail.first) {
            state.fgLeftBound = next.project(fg - tail.first);
            state.fgRightBound = next.project(fgEnd - tail.first);
            state.selectRegion(false);
        }
        if (background && Math.min(bg, bgEnd) >= tail.first) {
            state.bgLeftBound = next.project(bg - tail.first);
            state.bgRightBound = next.project(bgEnd - tail.first);
            state.selectRegion(true);
        }
        if (signal != state.fgSelected || background != state.bgSelected)
            ToastHelper.showToastOnly(this, getString(R.string.close_lost));
        updateSpectrogram(true);
        AtomSpectraSpectrogramData.notifyUpdated(this);
    }

    private void clearSpectrogram() {
        if (!AtomSpectraService.isSpectrogramRecordingActive() && !SpectrogramRecorder.hasPendingWork()) {
            AtomSpectraSpectrogramData.instance.clear();
            SpectrogramUIViewState.instance.clearSelection();
            AtomSpectraSpectrogramData.notifyUpdated(this);
            finish();
            return;
        }

        confirmClear();
    }

    private void confirmClear() {
        List<DialogHelper.StackedAction> actions = new ArrayList<>();
        AtomSpectraSpectrogramData.Snapshot shown = renderedSnapshot();
        if (AtomSpectraSpectrogramData.instance.canCloseCompleted(shown)) {
            actions.add(new DialogHelper.StackedAction(getString(R.string.close_completed),
                    closeAction(shown.source, shown.tail)));
        }
        actions.add(new DialogHelper.StackedAction(getString(R.string.spectrogram_clear_restart_button), () -> {
            SpectrogramUIViewState.instance.clearSelection();
            sendBroadcast(new Intent(Constants.ACTION.ACTION_RESTART_SPECTROGRAM).setPackage(Constants.PACKAGE_NAME));
        }));
        actions.add(new DialogHelper.StackedAction(getString(R.string.dialog_cancel_button), null));

        AlertDialog confirm = DialogHelper.showStackedActions(this,
                getString(R.string.spectrogram_clear_title),
                getString(R.string.spectrogram_clear_text),
                true,
                actions.toArray(new DialogHelper.StackedAction[0]));
        // Never replay Clear if recording has stopped during rotation.
        dialogs.track(confirm, a -> {
            if (AtomSpectraService.isSpectrogramRecordingActive() || SpectrogramRecorder.hasPendingWork())
                a.confirmClear();
        });
    }

    private void applyPalette(String newPalette) {
        if (newPalette.equals(SpectrogramUIViewState.instance.palette)) {
            return;
        }
        SpectrogramUIViewState.instance.setPalette(newPalette, sharedPreferences);
        updateControlPanel();
        updateScalePaletteMenu();
        updateSpectrogram(false);
    }

    private void applyScale(String newScale) {
        if (newScale.equals(SpectrogramUIViewState.instance.scale)) {
            return;
        }
        SpectrogramUIViewState.instance.setScale(newScale, sharedPreferences);
        updateControlPanel();
        updateScalePaletteMenu();
        updateSpectrogram(false);
    }

    private void applyChannelBin(int newCbin) {
        int orientation = getResources().getConfiguration().orientation;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (!state.fitChannels && newCbin == state.getCbin(orientation)) {
            // The displayed group can still have a different replacement in flight.
            navigator.cancelChannels();
            return;
        }
        changeChannels(newCbin, state.horizontalOffsetPx);
    }

    private void changeChannels(int group, int offset) {
        changeChannels(group, offset, null);
    }

    private void changeChannels(int group, int offset, SpectrogramUIViewState.EnergyRequest request) {
        int orientation = getResources().getConfiguration().orientation;
        Runnable commit = () -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.energyRequest = request;
            state.fitChannels = group == 0;
            if (group > 0) state.setCbin(orientation, group, sharedPreferences);
            state.horizontalOffsetPx = offset;
            updateChannelBinMenu();

        };
        if (!navigator.prepareChannels(Math.max(1, group), group == 0, offset, commit)) {
            ((AtomSpectraSpectrogramView)findViewById(R.id.viewSpectrogram)).endPinch();
            commit.run();
            updateSpectrogram(false);
            colors.zoomReady();
        }
    }

    private void buildChannelBinMenu() {
        MenuItem parent = optionsMenu.findItem(R.id.action_spectrogram_channel_bin);
        if (parent == null || parent.getSubMenu() == null) {
            return;
        }
        SubMenu subMenu = parent.getSubMenu();
        int order = 0;
        subMenu.add(R.id.group_spectrogram_channel_bin, CBIN_MENU_ID_BASE, order++, R.string.spg_fit_channels)
                .setIcon(R.drawable.ic_spg_fit);
        for (int cbin : SpectrogramUIViewState.cbinValues()) {
            subMenu.add(R.id.group_spectrogram_channel_bin, CBIN_MENU_ID_BASE + cbin, order++,
                    getString(R.string.spectrogram_channel_bin_value, cbin));
        }
        subMenu.setGroupCheckable(R.id.group_spectrogram_channel_bin, true, true);
    }

    private void updateChannelBinMenu() {
        if (optionsMenu == null) {
            return;
        }
        int cbin = SpectrogramUIViewState.instance.getCbin(getResources().getConfiguration().orientation);
        MenuItem item = optionsMenu.findItem(CBIN_MENU_ID_BASE + (SpectrogramUIViewState.instance.fitChannels ? 0 : cbin));
        if (item != null) {
            item.setChecked(true);
        }
    }

    private void updateMapMenu() {
        if (optionsMenu == null) {
            return;
        }
        MenuItem mapItem = optionsMenu.findItem(R.id.action_spectrogram_view_map);
        if (mapItem != null) {
            mapItem.setEnabled(AtomSpectraSpectrogramData.instance.hasLocatedRows());
        }
    }

    private void updateBackgroundMenu() {
        if (optionsMenu == null) {
            return;
        }
        MenuItem backgroundItem = optionsMenu.findItem(R.id.action_spectrogram_show_background);
        if (backgroundItem != null) {
            backgroundItem.setChecked(SpectrogramUIViewState.instance.backgroundVisible);
        }
        MenuItem compactGapsItem = optionsMenu.findItem(R.id.action_spectrogram_compact_gaps);
        if (compactGapsItem != null) {
            compactGapsItem.setChecked(SpectrogramUIViewState.instance.compactGaps);
        }
    }

    private void updateScalePaletteMenu() {
        if (optionsMenu == null) {
            return;
        }

        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int paletteItemId;
        switch (state.palette) {
            case AtomSpectraSpectrogramView.PALETTE_LIME:
                paletteItemId = R.id.action_palette_lime;
                break;
            case AtomSpectraSpectrogramView.PALETTE_YELLOW:
                paletteItemId = R.id.action_palette_yellow;
                break;
            case AtomSpectraSpectrogramView.PALETTE_GLOW:
                paletteItemId = R.id.action_palette_glow;
                break;
            case AtomSpectraSpectrogramView.PALETTE_GRAY:
                paletteItemId = R.id.action_palette_gray;
                break;
            case AtomSpectraSpectrogramView.PALETTE_OCEAN:
                paletteItemId = R.id.action_palette_ocean;
                break;
            case AtomSpectraSpectrogramView.PALETTE_IRON:
            default:
                paletteItemId = R.id.action_palette_iron;
                break;
        }
        MenuItem paletteItem = optionsMenu.findItem(paletteItemId);
        if (paletteItem != null) {
            paletteItem.setChecked(true);
        }

        int scaleItemId;
        switch (state.scale) {
            case AtomSpectraSpectrogramView.SCALE_LIN:
                scaleItemId = R.id.action_scale_lin;
                break;
            case AtomSpectraSpectrogramView.SCALE_LOG:
                scaleItemId = R.id.action_scale_log;
                break;
            case AtomSpectraSpectrogramView.SCALE_SQRT:
            default:
                scaleItemId = R.id.action_scale_sqrt;
                break;
        }
        MenuItem scaleItem = optionsMenu.findItem(scaleItemId);
        if (scaleItem != null) {
            scaleItem.setChecked(true);
        }
    }

    private final BroadcastReceiver mDataUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final String action = intent.getAction();
            if (Constants.ACTION.ACTION_CLOSE_SPECTROGRAM.equals(action)) {
                finish();
            }

            if (Constants.ACTION.ACTION_SPECTROGRAM_UPDATED.equals(action)) {
                if (!isActive) return;
                AtomSpectraSpectrogramData.Snapshot current = AtomSpectraSpectrogramData.instance.takeSnapshot();
                if (current.source != null && current == renderedSnapshot()) {
                    updateRecordingState();
                    navigator.bind(current);
                    navigator.viewportChanged();
                    colors.viewportChanged();
                    // Deferred validation can fail without replacing the displayed page.
                    if (current.source.failure != null) syncRegionsToPreview();
                } else updateSpectrogram(false);
                updateMapMenu();
            } else if (Constants.ACTION.ACTION_UPDATE_MENU.equals(action)) {
                updateRecordingState();
                updateMapMenu();
            } else if (Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED.equals(action)) {
                updateControlPanel();
                restorePendingForm();
            }
        }

    };

    private void resetRecording(String id, SpectrogramArchive source) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.onNewRecording(id, source);
        // Activity recreation reloads this preference even when the ID is unchanged.
        state.setSbin(1, sharedPreferences);
    }

    @Override
    protected void onStart() {
        super.onStart();
        isActive = true;
        SpectrogramMemory.configure(this);

        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        String currentRecordingId = AtomSpectraSpectrogramData.instance.getRecordingId();
        if (!Objects.equals(state.recordingId, currentRecordingId)) {
            SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
            resetRecording(currentRecordingId, source);
            if (source != null && !source.live) state.resetVerticalScroll(false);
        }

        updateControlPanel();
        // scroll to bottom at first render if recording is in progress
        boolean scrollToBottom = AtomSpectraService.isRecording() && state.autoScroll && AtomSpectraSpectrogramData.instance.followsTail();
        updateSpectrogram(scrollToBottom);
        if (restoreSearch != null) {
            SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
            if (source != null && restoreSearch == source.search) showSearch();
            restoreSearch = null;
        }
        navigator.resume();
        if (restoreColors != null) {
            SpectrogramColors.Draft draft = restoreColors;
            restoreColors = null;
            findViewById(R.id.viewSpectrogram).post(() -> {
                if (!isDestroyed() && !isFinishing()) colors.colorOptions(draft);
            });
        }
        if (dialogs.pending != null) findViewById(R.id.viewSpectrogram).post(this::restorePendingForm);
    }

    private void restorePendingForm() {
        // Another viewer may be saving while this one is recreated. Keep the draft
        // through further rotations until the progress dialog releases the screen.
        if (dialogs.pending == null || isDestroyed() || isFinishing() || !isActive || isExportingSpectrum) return;
        SpectrogramDialogs.State form = dialogs.pending;
        dialogs.pending = null;
        form.restore(this);
    }

    @Override
    protected void onStop() {
        ((AtomSpectraSpectrogramView) findViewById(R.id.viewSpectrogram)).cancelSlice();
        cancelSliceLabels();
        super.onStop();
        isActive = false;
        navigator.pause();
        rangePreview.cancel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateRecordingState();
        if (SpectrogramUIViewState.instance.readChannelVisibility(sharedPreferences)) {
            rangePreview.cancel();
            updateSpectrogram(false);
        }
        checkSpectrumIsExporting();
    }

    @Override
    protected void onDestroy() {
        if (picker != null) picker.destroy();
        if (loader != null) {
            if (isChangingConfigurations()) loader.detach();
            else loader.cancel();
        }
        dialogs.close();
        intervals.close();
        colors.close();
        if (search != null) search.close(isChangingConfigurations());
        display.close();
        rangePreview.close();
        navigator.close();
        super.onDestroy();
        unregisterReceiver(mDataUpdateReceiver);
        if (spectrumExportingDialog != null && spectrumExportingDialog.getOwnerActivity() == this)
            dismissSpectrumExportingDialog();
    }

    private void chooseRecordingInterval() {
        dialogs.track(SpectrogramIntervalSetting.choose(this, this::updateRecordingState),
                AtomSpectraSpectrogram::chooseRecordingInterval);
    }

    private void updateRecordingState() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        int interval = SpectrogramIntervalSetting.read(sharedPreferences);
        boolean active = AtomSpectraService.isSpectrogramRecordingActive();
        SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
        boolean live = source == null || source.live;
        boolean empty = source == null || source.total == 0;
        boolean failed = interval > 0 && AtomSpectraService.spectrogramWriteFailed;
        plot.setRecordingState(active, interval, live && failed);
        TextView hint = findViewById(R.id.recordHint);
        View footer = findViewById(R.id.recordInterval);
        String label = failed ? getString(R.string.delta_error)
                : SpectrogramIntervalSetting.label(this, interval, active);
        SpectrogramArchive.Part tail = source == null ? null : source.tail();
        boolean collecting = live && interval > 0 && !failed && AtomSpectraService.isRecording()
                && !AtomSpectraService.isRecordingSuspended
                && AtomSpectraService.deviceState() == AtomSpectraService.DeviceState.RECORDING;
        boolean waiting = collecting && active && tail != null && tail.count == 0;
        View panel = findViewById(R.id.recordPanel);
        int visibility = (live && empty) || waiting ? View.VISIBLE : View.GONE;
        panel.setVisibility(visibility);
        hint.setVisibility(visibility);
        android.widget.ProgressBar progress = findViewById(R.id.firstRowProgress);
        progress.setVisibility(waiting ? View.VISIBLE : View.GONE);
        if (visibility == View.VISIBLE) {
            android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) panel.getLayoutParams();
            int gravity = empty ? android.view.Gravity.CENTER : android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
            if (params.gravity != gravity) {
                params.gravity = gravity;
                panel.setLayoutParams(params);
            }
            if (waiting) {
                int elapsed = Math.min(interval, AtomSpectraService.firstIntervalSeconds);
                progress.setMax(interval);
                progress.setProgress(elapsed);
                hint.setText(empty ? getString(R.string.spg_first_progress, interval - elapsed, elapsed, interval)
                        : getString(R.string.spg_first_compact, interval - elapsed));
            } else if (collecting) hint.setText(R.string.spg_first_start);
            else hint.setText(getString(R.string.delta_caption, label, getString(R.string.delta_edit)));
        }
        footer.setVisibility(live && !empty ? View.VISIBLE : View.GONE);
        footer.setContentDescription(label + " · " + getString(R.string.delta_edit));
    }

    private void moveEvent(int step) {
        SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
        if (source == null || source.search == null || renderedSnapshot() == null
                || renderedSnapshot().source != source) return;
        SpectrogramEventSearch.Hit hit = source.search.move(step);
        if (hit != null) navigator.openEvent(source, hit);
    }

    void updateEventNavigation() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramArchive source = plot.getSnapshot() == null ? null : plot.getSnapshot().source;
        SpectrogramSearchDialog.State state = source == null ? null : source.search;
        SpectrogramEventSearch.Hit hit = state == null ? null : state.current();
        boolean active = hit != null && plot.sliceFirst() == hit.range.first && plot.sliceLast() == hit.range.last;
        View eventNav = findViewById(R.id.eventNav);
        if (active != (eventNav.getVisibility() == View.VISIBLE)) {
            eventNav.setVisibility(active ? View.VISIBLE : View.GONE);
        }
        if (!active) return;
        View prev = findViewById(R.id.eventPrevious), next = findViewById(R.id.eventNext);
        prev.setEnabled(state.index() > 0);
        next.setEnabled(state.index() + 1 < state.count());
        prev.setAlpha(prev.isEnabled() ? 1f : .3f);
        next.setAlpha(next.isEnabled() ? 1f : .3f);
        TextView current = findViewById(R.id.eventCurrent);
        String title = getString(hit.drift ? R.string.search_drift :
                hit.growth ? R.string.search_line : R.string.search_burst);
        String label = getString(R.string.search_index, title, state.index() + 1, state.count());
        String band = hit.low == 0 && hit.high == hit.channels - 1 ? getString(R.string.event_rate_total)
                : getString(R.string.event_band, hit.low, hit.high);
        current.setText(getString(R.string.spg_event_navigation, label, band, getString(R.string.search_time_order)));
        current.setContentDescription(getString(R.string.spg_event_description, label, band, getString(R.string.search_return)));
    }

    private void openSearch() {
        dialogs.pending = null;
        showSearch();
    }

    private void showSearch() {
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        if (archive == null || archive.total == 0) return;
        if (search != null) search.close(false);
        search = new SpectrogramSearchDialog(this, archive, navigator);
        search.show();
    }


    void openPeak(long row) {
        navigator.openSlice(renderedSnapshot().source, row, row);
    }

    void bindHeader(View root, Runnable dismiss) {
        updateTitle(root);
        root.findViewById(R.id.spgTitle).setOnClickListener(v -> showInfo());
        root.findViewById(R.id.spgOpen).setOnClickListener(v -> { dismiss.run(); openPicker(); });
        root.findViewById(R.id.spgSearch).setOnClickListener(v -> { dismiss.run(); openSearch(); });
        root.findViewById(R.id.spgMore).setOnClickListener(v -> { dismiss.run(); showControls(); });
    }

    private SpectrogramName recordingName() {
        SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
        if (source != null) {
            for (SpectrogramArchive.Part part : source.snapshot()) {
                return SpectrogramName.parse(part.displayName == null ? part.file.getName() : part.displayName,
                        part.bounds.hasStart ? part.bounds.start / 10000 : 0);
            }
        }
        return SpectrogramName.parse("", 0);
    }

    private void updateTitle(View root) {
        SpectrogramName name = recordingName();
        String title = name.title.isEmpty() ? getString(R.string.spectrogram_menu) : name.title;
        String date = name.time == 0 ? "" : new java.text.SimpleDateFormat("dd.MM.yyyy",
                java.util.Locale.getDefault()).format(new java.util.Date(name.time));
        TextView subtitle = root.findViewById(R.id.spgSubtitle);
        subtitle.setVisibility(name.title.isEmpty() && date.isEmpty() ? View.GONE : View.VISIBLE);
        subtitle.setText(date.isEmpty() ? title : getString(R.string.water_details, title, date));
    }

    private void showInfo() {
        SpectrogramSheet sheet = new SpectrogramSheet(this, R.string.water_info);
        SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
        if (source != null) {
            for (SpectrogramArchive.Part part : source.snapshot()) {
                sheet.add(sheet.text(part.displayName == null ? part.file.getName() : part.displayName, 15));
                sheet.note(part.detector);
                if (part.bounds.hasStart && part.bounds.hasEnd) {
                    java.text.DateFormat fmt = java.text.DateFormat.getDateTimeInstance();
                    sheet.note(getString(R.string.water_range,fmt.format(new java.util.Date(part.bounds.start/10000)),
                            fmt.format(new java.util.Date(part.bounds.end/10000))));
                }
            }
        }
        sheet.accept(android.R.string.ok, sheet::dismiss);
        sheet.show();
        dialogs.track(sheet, AtomSpectraSpectrogram::showInfo);
    }

    void showDisplayOptions() {
        colors.colorOptions();
    }

    private void showControls() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        boolean available = archive != null && archive.total > 0;
        SpectrogramMenu menu = new SpectrogramMenu(this);
        menu.action(R.drawable.ic_smenu_folder, R.string.water_open, null, this::openPicker);
        menu.row(R.drawable.ic_smenu_search, R.string.smenu_search, null, null, available, this::openSearch);
        String time = available ? SpectrogramIntervals.format(plot.sliceTime(navigator.visibleFirst(), true),
                plot.sliceTime(navigator.visibleLast(), false)) : null;
        menu.row(R.drawable.ic_smenu_time, R.string.water_time, time, null, available, this::viewTime);
        String energy = available && plot.visibleEnergyMax() > plot.visibleEnergyMin()
                ? getString(R.string.smenu_energy_value, Long.toString(Math.round(plot.visibleEnergyMin())),
                        Long.toString(Math.round(plot.visibleEnergyMax()))) : null;
        menu.action(R.drawable.ic_smenu_energy, R.string.smenu_energy, energy, this::energyRange);
        menu.action(R.drawable.ic_smenu_chart, R.string.side_title,
                SpectrogramChartsView.selectionLabel(this), this::chooseCharts);
        menu.action(R.drawable.ic_smenu_palette, R.string.display_group,
                getString(display.modeLabel()), this::showDisplayOptions);
        menu.action(R.drawable.ic_smenu_rows, R.string.smenu_rows, "×" + navigator.requestedBin(), this::timeOptions);
        menu.action(R.drawable.ic_smenu_cols, R.string.spectrogram_channel_bin,
                state.fitChannels ? getString(R.string.spg_fit_channels)
                        : "×" + state.getCbin(getResources().getConfiguration().orientation), this::channelOptions);
        menu.row(R.drawable.ic_smenu_range, R.string.smenu_slice, null, null, available, this::selectRows);
        menu.toggle(R.drawable.ic_smenu_bg, R.string.smenu_background, state.backgroundVisible, () -> {
            state.setBackgroundVisible(!state.backgroundVisible, sharedPreferences);
            updateSpectrogram(false);
        });
        menu.toggle(R.drawable.ic_smenu_gap, R.string.smenu_gaps, state.compactGaps, () -> {
            state.setCompactGaps(!state.compactGaps, sharedPreferences);
            updateSpectrogram(false);
        });
        menu.row(R.drawable.ic_smenu_end, R.string.smenu_follow, null, null, available, navigator::follow);
        menu.row(R.drawable.ic_smenu_map, R.string.smenu_map, null, null,
                AtomSpectraSpectrogramData.instance.hasLocatedRows(), () -> AtomSpectraMap.openSpectrogramMap(this));
        menu.action(R.drawable.ic_smenu_info, R.string.water_info, null, this::showInfo);
        menu.action(R.drawable.ic_smenu_reset, R.string.water_reset, null, () -> {
            plot.rates().resetWidth();
            state.energyRequest = null;
            state.fitChannels = true;
            state.horizontalOffsetPx = 0;
            updateSpectrogram(false);
            navigator.fitRecording();
        });
        menu.action(R.drawable.ic_smenu_time, R.string.delta_title,
                SpectrogramIntervalSetting.label(this, SpectrogramIntervalSetting.read(sharedPreferences),
                        AtomSpectraService.isSpectrogramRecordingActive()), this::chooseRecordingInterval);
        menu.action(R.drawable.ic_smenu_settings, R.string.spectrogram_settings, null,
                () -> startActivity(new Intent(this, AtomSpectraSpectrogramSettings.class)));
        if (AtomSpectraService.isSpectrogramRecordingActive() || SpectrogramRecorder.hasPendingWork()) {
            menu.action(R.drawable.ic_smenu_trash, R.string.spectrogram_clear, null, this::clearSpectrogram);
        }
        AtomSpectraSpectrogramData.Snapshot shown = plot.getSnapshot();
        if (AtomSpectraSpectrogramData.instance.canCloseCompleted(shown)) {
            menu.action(R.drawable.ic_smenu_close, R.string.close_completed, null,
                    closeAction(shown.source, shown.tail));
        }
        menu.action(R.drawable.ic_smenu_trash, R.string.smenu_close, null, this::confirmCloseRecording);
        menu.show();
        dialogs.track(menu, AtomSpectraSpectrogram::showControls);
    }

    private void confirmCloseRecording() {
        SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
        if (source == null || source.live && (AtomSpectraService.isRecording()
                || AtomSpectraService.isSpectrogramRecordingActive() || SpectrogramRecorder.hasPendingWork())) {
            leaveOrCancel();
            return;
        }
        SpectrogramSheet sheet = new SpectrogramSheet(this, R.string.smenu_close_question);
        sheet.note(getString(R.string.smenu_close_note));
        sheet.cancelButton();
        sheet.accept(R.string.smenu_confirm, () -> {
            sheet.dismiss();
            AtomSpectraSpectrogramData data = AtomSpectraSpectrogramData.instance;
            if (data.archive() != source || AtomSpectraService.isRecording()
                    || AtomSpectraService.isSpectrogramRecordingActive() || SpectrogramRecorder.hasPendingWork()) {
                leaveOrCancel();
                return;
            }
            navigator.cancel();
            data.clear();
            SpectrogramUIViewState.instance.clearSelection();
            AtomSpectraSpectrogramData.notifyUpdated(this);
            openPicker();
        });
        sheet.show();
        dialogs.track(sheet, AtomSpectraSpectrogram::confirmCloseRecording);
    }

    private static String energyText(double value) {
        return new java.text.DecimalFormat("0.##").format(value);
    }

    private static String energyFieldText(double value) {
        return java.math.BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    private Double energyInput(EditText field, double original) {
        field.setError(null);
        // Rounding is for display only. Preserve each unedited channel boundary.
        if (energyFieldText(original).contentEquals(field.getText())) return original;
        try {
            double value = SpectrogramDialogs.decimal(field);
            if (!Double.isNaN(value) && !Double.isInfinite(value)) return value;
        } catch (NumberFormatException ignored) { /* Report on this field. */ }
        field.setError(getString(R.string.spg_invalid));
        return null;
    }

    private void energyRange() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        double min = plot.visibleEnergyMin(), max = plot.visibleEnergyMax();
        if (!(max > min) || Double.isInfinite(min) || Double.isInfinite(max)) { channelOptions(); return; }
        SpectrogramSheet sheet = new SpectrogramSheet(this,R.string.water_range_title);
        int type = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramUIViewState.EnergyRequest request = state.energyRequest;
        double[] calibration = plot.visibleCalibration();
        if (request != null && !java.util.Arrays.equals(request.calibration, calibration))
            request = state.energyRequest = null;
        double low = request == null ? min : request.low, high = request == null ? max : request.high;
        EditText lo = sheet.field(R.string.water_low, energyFieldText(low), type);
        EditText hi = sheet.field(R.string.water_high, energyFieldText(high), type);
        if (request != null && (Math.abs(request.low - min) >= .005 || Math.abs(request.high - max) >= .005))
            sheet.note(getString(R.string.energy_actual, energyText(min), energyText(max)));
        TextView error = sheet.note("");
        error.setTextColor(0xffff9a90);
        error.setVisibility(View.GONE);
        sheet.cancelButton();
        sheet.action(R.string.water_all_energy, () -> { sheet.dismiss(); fitAllChannels(); });
        sheet.accept(android.R.string.ok, () -> {
            error.setVisibility(View.GONE);
            Double left = energyInput(lo, low), right = energyInput(hi, high);
            if (left == null || right == null) {
                (left == null ? lo : hi).requestFocus();
                return;
            }
            if (left >= right || !plot.setVisibleEnergyRange(left, right)) {
                error.setText(left >= right ? R.string.energy_order : R.string.energy_outside);
                error.setVisibility(View.VISIBLE);
                return;
            }
            sheet.dismiss();
        });
        sheet.show();
        dialogs.track(sheet, AtomSpectraSpectrogram::energyRange, lo, hi);
    }

    private void openPicker() {
        if (loader != null || isExportingSpectrum) return;
        if (AtomSpectraService.isRecording() || AtomSpectraService.isSpectrogramRecordingActive()
                || SpectrogramRecorder.hasPendingWork()) {
            ToastHelper.showToastOnly(this,getString(R.string.water_busy));
            return;
        }
        if (picker != null) picker.destroy();
        picker = new SpectrogramPicker(this,this::openFiles);
        if (AppPermissions.isStorageAllowed(this)) picker.show();
        else picker.showDeviceFiles();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if (requestCode == SpectrogramPicker.TREE_REQUEST && picker != null)
            picker.onTreeResult(resultCode,data);
    }

    private void openFiles(List<android.net.Uri> files) {
        if (loader != null || files.isEmpty()) return;
        loader = new SpectrogramLoader(this);
        loader.open(files, this::opened, () -> loader = null);
    }

    private void opened() {
        rangePreview.cancel();
        if (search != null) { search.close(false); search = null; }
        updateSpectrogram(false);
    }

    private void timeOptions() {
        int bin = navigator.requestedBin();
        String[] actions = {getString(R.string.spg_view_all), getString(R.string.spg_zoom_in),
                getString(R.string.spg_zoom_out), getString(R.string.spg_detail), getString(R.string.spg_custom)};
        AlertDialog dialogShown = new AlertDialog.Builder(this).setTitle(getString(R.string.spg_group, bin))
                .setItems(actions, (d, index) -> {
                    switch (index) {
                        case 0: navigator.fitRecording(); break;
                        case 1: reduceSpectrumBin(); break;
                        case 2: increaseSpectrumBin(); break;
                        case 3: applySpectrumBin(1); break;
                        case 4: showSpectrumBinDialog(); break;
                    }
                }).show();
        dialogs.track(dialogShown, AtomSpectraSpectrogram::timeOptions);
    }

    private void fitAllChannels() {
        changeChannels(0, 0);
    }

    private void channelOptions() {
        int[] bins = SpectrogramUIViewState.cbinValues();
        String[] labels = new String[bins.length + 1];
        labels[0] = getString(R.string.spg_fit_channels);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int selected = 0;
        for (int i = 0; i < bins.length; i++) {
            labels[i + 1] = getString(R.string.spectrogram_channel_bin_value, bins[i]);
            if (!state.fitChannels && bins[i] == state.getCbin(getResources().getConfiguration().orientation))
                selected = i + 1;
        }
        AlertDialog dialogShown = new AlertDialog.Builder(this).setTitle(R.string.spectrogram_channel_bin)
                .setSingleChoiceItems(labels, selected, (d, i) -> {
                    d.dismiss();
                    if (i == 0) fitAllChannels();
                    else applyChannelBin(bins[i - 1]);
                }).show();
        dialogs.track(dialogShown, AtomSpectraSpectrogram::channelOptions);
    }

    private static String rate(double value) {
        java.text.NumberFormat fmt = java.text.NumberFormat.getNumberInstance();
        fmt.setGroupingUsed(false);
        fmt.setMaximumFractionDigits(value < 0.1 ? 6 : 2);
        return fmt.format(value);
    }

    void chooseCharts() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        plot.rates().charts.choose(this, this::chooseBand);
    }

    void chooseBand() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramBandDialog.show(this, renderedSnapshot(), plot.rates().charts);
    }

    private SpectrogramNavigator navigator;
    private final SpectrogramSelectionPreview rangePreview = new SpectrogramSelectionPreview();
    SpectrogramDisplay display;

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level != TRIM_MEMORY_UI_HIDDEN && level >= TRIM_MEMORY_RUNNING_LOW) {
            SpectrogramMemory.trim();
            if (navigator != null && isActive) navigator.trim();
            else if (navigator != null) navigator.releaseCache();
        }
    }

    private boolean cancelDrawing() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        if (!plot.sliceArmed() && !plot.drawingSlice()) return false;
        plot.cancelSlice();
        return true;
    }

    private void leaveOrCancel() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        if (plot.rates().inspecting()) plot.rates().clearPoint();
        else if (!cancelDrawing()) finish();
    }

    @Override public void onBackPressed() { leaveOrCancel(); }

    void clearRegion(boolean background) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (background) state.bgSelected = state.bgLost = false;
        else state.fgSelected = state.fgLost = false;
        if (state.previewVisible && !state.fgSelected && !(state.backgroundVisible && state.bgSelected))
            togglePreview(false);
        else updateSpectrogram(false);
    }

    private void selectRows() { editRegion(false); }
    void editRegion(boolean background) { intervals.show(false, background); }

    void viewTime() { intervals.show(true, false); }

    void applyRegion(boolean bg, long lo, long hi) {
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        if (snapshot == null || snapshot.source == null || hi >= snapshot.totalRows()) return;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        state.selectRegion(bg);
        if (bg) {
            if (!state.backgroundVisible) state.setBackgroundVisible(true, sharedPreferences);
            state.bgLeftBound = snapshot.project(lo);
            state.bgRightBound = snapshot.project(hi);
        } else {
            state.fgLeftBound = snapshot.project(lo);
            state.fgRightBound = snapshot.project(hi);
        }
        if (!state.previewVisible) togglePreview(true);
        else updateSpectrogram(false);
    }

    private void updateSpectrogram(boolean scrollToBottom) {
        updateSpectrogram(scrollToBottom, -1, 0, null);
    }

    void showLiveTail() {
        updateSpectrogram(true);
        updateMapMenu();
    }

    void publishPage(long center, int carry) {
        publishPage(center, carry, null);
    }

    void publishPage(long center, int carry, AtomSpectraSpectrogramView.TimeAnchor point) {
        updateSpectrogram(false, center, carry, point);
        updateMapMenu();
    }

    void pageColorsReady() {
        if (isActive) colors.pageReady();
    }

    private void updateSpectrogram(boolean scrollToBottom, long center, int carry,
                                   AtomSpectraSpectrogramView.TimeAnchor point) {
        if (isActive) {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            String recording = AtomSpectraSpectrogramData.instance.getRecordingId();
            if (!Objects.equals(recording, state.recordingId))
                resetRecording(recording, AtomSpectraSpectrogramData.instance.archive());
            AtomSpectraSpectrogramData.Snapshot snapshot = navigator.displayPage(scrollToBottom);
            if (snapshot == null) {
                updateRecordingState();
                return;
            }
            navigator.bind(snapshot);
            if (snapshot.stride() > 1 && snapshot.stride() != state.sbin) {
                state.setSbin(snapshot.stride(), sharedPreferences);
            } else if (!snapshot.canBinRows(state.sbin)) {
                state.sbin = 1;
            }
            if (snapshot.source != null) state.project(snapshot);
            else if (state.applySelectionShifts(snapshot.getSelectionShifts()))
                ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
            if (snapshot.rowCount() == 0) {
                state.clearSelection();
                state.resetVerticalScroll(true);
            } else if (state.bgLeftBound == null || state.bgRightBound == null
                    || state.fgLeftBound == null || state.fgRightBound == null) {
                AtomSpectraSpectrogramView.SelectionBound zero = AtomSpectraSpectrogramView.SelectionBound.zeroIndex();
                state.setSelection(zero, zero, zero, zero);
            }

            AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
            if (spgView != null) {
                updateRecordingState();
                display.sync(snapshot);
                spgView.renderSpectrogram(snapshot, state, scrollToBottom,
                        center < 0 ? null : snapshot.atRow(center), carry, point);
                if (snapshot.rowCount() == 0) spgView.rates().charts.releasePage();
                if (center < 0) navigator.viewportChanged();
            }
            updateControlPanel();
            if (center >= 0) pageColorsReady();
            else {
                colors.showScale();
                colors.viewportChanged();
            }
            syncRegionsToPreview();
        }
    }

    private void updateControlPanel() {
        updateSlice();
        AtomSpectraSpectrogramData.Snapshot page = renderedSnapshot();
        boolean archive = page != null && page.source != null && page.totalRows() > 0;
        if (titledSource != (archive ? page.source : null)) {
            titledSource = archive ? page.source : null;
            updateTitle(findViewById(android.R.id.content));
        }
        for (int id : new int[]{R.id.spgSelect, R.id.spgBackground, R.id.spgSearch, R.id.buttonPreviewToggle}) {
            View button = findViewById(id);
            button.setEnabled(archive);
            button.setAlpha(archive ? 1f : .4f);
        }
        updateExportButton();
    }

    private boolean sliceUpdatePosted;
    private long nextSliceLabel;
    private final Runnable drawSliceLabels = () -> {
        sliceUpdatePosted = false;
        updateSlice();
        nextSliceLabel = android.os.SystemClock.uptimeMillis() + 50;
    };

    private void cancelSliceLabels() {
        nextSliceLabel = 0;
        if (!sliceUpdatePosted) return;
        findViewById(R.id.viewSpectrogram).removeCallbacks(drawSliceLabels);
        sliceUpdatePosted = false;
    }

    private Boolean previewIconVisible;

    private void updateSlice() {
        if (intervals == null) return;
        cancelSliceLabels();
        updateEventNavigation();
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (previewIconVisible == null || previewIconVisible != state.previewVisible) {
            previewIconVisible = state.previewVisible;
            ImageButton preview = findViewById(R.id.buttonPreviewToggle);
            preview.setImageResource(state.previewVisible ? R.drawable.ic_water_close : R.drawable.ic_water_chart);
            preview.setContentDescription(getString(state.previewVisible ? R.string.water_preview_hide : R.string.spg_ui_preview));
        }
        long fg = plot.regionEdge(false,true), end = plot.regionEdge(false,false);
        long bg = plot.regionEdge(true,true), stop = plot.regionEdge(true,false);
        intervals.label(findViewById(R.id.spgSelect), false, fg, end, plot.sliceArmed() && !plot.pickingBackground());
        intervals.label(findViewById(R.id.spgBackground), true, bg, stop, plot.sliceArmed() && plot.pickingBackground());
        ((SpectrogramPositionView)findViewById(R.id.spgLocation)).selections(fg,end,bg,stop);
    }

    // export works on the rendered snapshot, so its availability is decided by it too
    void updateExportButton() {
        View exportButton = findViewById(R.id.buttonExportSpectrum);
        if (exportButton != null) {
            AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
            boolean available = snapshot != null && snapshot.rowCount() > 0 && (snapshot.source != null
                    || AtomSpectraSpectrogramData.instance.getSpectrogramFileName() != null);
            exportButton.setEnabled(!isExportingSpectrum && !rangePreview.loading() && available);
            exportButton.setAlpha(exportButton.isEnabled() ? 1f : .45f);
        }
    }

    @Override
    public boolean onDown(@NonNull MotionEvent e) {
        return false;
    }

    @Override
    public void onShowPress(@NonNull MotionEvent e) {

    }

    @Override
    public boolean onSingleTapUp(@NonNull MotionEvent e) {
        return false;
    }

    @Override
    public boolean onScroll(@Nullable MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
        return false;
    }

    @Override
    public void onLongPress(@NonNull MotionEvent e) {
        // The plot handles the 350 ms hold and edge scrolling.
    }

    @Override
    public boolean onFling(@Nullable MotionEvent e1, @NonNull MotionEvent e2, float velocityX, float velocityY) {
        return false;
    }

    public void onClick_previewToggle(View v) {
        ((AtomSpectraSpectrogramView) findViewById(R.id.viewSpectrogram)).cancelSlice();
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (!state.previewVisible && !state.fgSelected && !(state.bgSelected && state.backgroundVisible)) {
            selectRows();
            return;
        }
        togglePreview(!state.previewVisible);
    }

    private void togglePreview(boolean next) {
        navigator.interruptPan();
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        plot.previewVisibilityChanged(next);
        SpectrogramUIViewState.instance.setPreviewVisible(next, sharedPreferences);
        findViewById(R.id.spgPreviewPanel).setVisibility(next ? View.VISIBLE : View.GONE);
        updateSpectrogram(false);
    }

    private void savePreview() {
        cancelDrawing();
        AtomSpectraSpectrogramData.Snapshot page = renderedSnapshot();
        SpectrogramUIViewState s = SpectrogramUIViewState.instance;
        if (page == null || page.rowCount() == 0 || isExportingSpectrum || rangePreview.loading()) return;
        // Freeze both intervals before opening the name dialog. Live recording can advance meanwhile.
        boolean signal = s.fgSelected && !s.fgLost;
        boolean bg = s.backgroundVisible && s.bgSelected && !s.bgLost;
        if (!signal && !bg) return;
        showSpectrumExportNameDialog(page,
                signal ? page.freeze(s.fgLeftBound, s.fgRightBound) : null,
                bg ? page.freeze(s.bgLeftBound, s.bgRightBound) : null,
                signal && bg ? s.comparison : SpectrogramComparison.Mode.OVERLAY,
                ((AtomSpectraSpectrogramPreviewView)findViewById(R.id.viewSpectrogramPreview)).canCombine());
    }

    void saveComparison(SpectrogramCompareDialog.State shown, boolean compatible) {
        AtomSpectraSpectrogramData.Snapshot page = renderedSnapshot();
        if (page == null || shown.archive != page.source || shown.foreground == null || isExportingSpectrum) return;
        // The comparison may belong to a search hit rather than the selection behind the dialog.
        List<AtomSpectraSpectrogramData.SegmentExportRange> primary =
                shown.archive.range(shown.foreground.first, shown.foreground.last).ranges;
        showSpectrumExportNameDialog(page, shown.backgroundOnly ? null : primary,
                shown.backgroundOnly ? primary : shown.background == null ? null
                        : shown.archive.range(shown.background.first, shown.background.last).ranges,
                shown.backgroundOnly ? SpectrogramComparison.Mode.OVERLAY : shown.mode, compatible);
    }

    public float pxToDp(float px) {
        DisplayMetrics displayMetrics = getResources().getDisplayMetrics();
        return px / displayMetrics.density;
    }

    private void showSpectrumExportNameDialog(AtomSpectraSpectrogramData.Snapshot snapshot,
            List<AtomSpectraSpectrogramData.SegmentExportRange> foreground,
            List<AtomSpectraSpectrogramData.SegmentExportRange> baseline, SpectrogramComparison.Mode mode,
            boolean compatible) {
        if ((foreground != null && foreground.isEmpty()) || (baseline != null && baseline.isEmpty())) {
            ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
            return;
        }
        String recording = AtomSpectraSpectrogramData.instance.getRecordingId();
        boolean exportFg = foreground != null && (baseline == null || mode != SpectrogramComparison.Mode.BACKGROUND);
        if (!exportFg && baseline == null) return;
        if (snapshot.source != null && snapshot.source.failure != null) {
            ToastHelper.showToastOnly(this, getString(R.string.spectrogram_load_error, snapshot.source.failure.getMessage()));
            return;
        }
        SpectrogramSheet names = new SpectrogramSheet(this, R.string.water_saving);
        names.note(getString(R.string.spg_ui_filename));
        EditText fileName = new EditText(this);
        fileName.setSingleLine();
        fileName.setTextSize(16);
        fileName.setInputType(InputType.TYPE_CLASS_TEXT);
        fileName.setFilters(new InputFilter[]{(src,start,end,dest,dstart,dend) -> {
            for (int i = start; i < end; i++) {
                if ("/\\*?<>|:\"'".indexOf(src.charAt(i)) >= 0 || Character.isISOControl(src.charAt(i))) {
                    fileName.setError(getString(R.string.spectrogram_spectrum_export_name_invalid_char));
                    return "";
                }
            }
            return null;
        }});
        String title = recordingName().title;
        if (title.isEmpty()) title = snapshot.firstSuffix();
        if (title.isEmpty()) title = getString(R.string.spg_slice);
        String label = title;
        fileName.setText(getString(R.string.water_txt, label));
        names.add(fileName);
        names.note(getString(R.string.water_details, "Atom Spectra", "TXT"));
        intervals.describe(names, exportFg ? foreground : baseline, !exportFg, fileName, label);
        CheckBox saveBackground = exportFg && baseline != null ? new CheckBox(this) : null;
        if (saveBackground != null) {
            saveBackground.setText(R.string.spg_save_background);
            saveBackground.setTextColor(0xffebedef);
            saveBackground.setTextSize(14);
            saveBackground.setMinHeight(names.dp(44));
            names.add(saveBackground);
            View backgroundRange = intervals.describe(names, baseline, true, null, label);
            saveBackground.setChecked(compatible && mode != SpectrogramComparison.Mode.SLICE);
            backgroundRange.setVisibility(saveBackground.isChecked() ? View.VISIBLE : View.GONE);
            saveBackground.setOnCheckedChangeListener((box, checked) ->
                    backgroundRange.setVisibility(checked ? View.VISIBLE : View.GONE));
        }
        if (mode == SpectrogramComparison.Mode.DIFFERENCE) names.note(getString(R.string.spg_save_difference));
        names.cancelButton();
        names.accept(R.string.spg_save, () -> {
            if (isExportingSpectrum) return;
            if (snapshot.source != AtomSpectraSpectrogramData.instance.archive()
                    || !Objects.equals(recording, AtomSpectraSpectrogramData.instance.getRecordingId())) {
                ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
                return;
            }
            String name = fileName.getText().toString().trim().replaceFirst("(?i)\\.txt$", "").trim();
            if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                fileName.setError(getString(R.string.spectrogram_spectrum_export_name_empty_error));
                return;
            }
            boolean includeBackground = saveBackground != null && saveBackground.isChecked();
            names.dismiss();
            exportSpectrumCancellationToken = new CancellationToken();
            showSpectrumExportingDialog();

            // the activity may be recreated during export (e.g. rotation), so the control
            // panel is updated by broadcast, which reaches the current instance
            Intent exportStateChanged = new Intent(Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED)
                    .setPackage(Constants.PACKAGE_NAME);
            Context appContext = getApplicationContext();
            Handler mainHandler = new Handler(Looper.getMainLooper());
            SpectrogramStorage.beginExport();
            isExportingSpectrum = true;
            // Disable the current screen before the name dialog gives focus back.
            // Broadcasts also notify a replacement activity after rotation.
            updateExportButton();
            new Thread(() -> {
                appContext.sendBroadcast(exportStateChanged);
                String saved = null;
                String target = name;
                try {
                    CancellationToken token = exportSpectrumCancellationToken;
                    SpectrogramArchive source = snapshot.source;
                    if (source != null) source.awaitVerified(token);
                    saved = saveSelection(source, exportFg ? foreground : baseline, name, token);
                    String message;
                    if (includeBackground) {
                        target = name + "-bg";
                        String background = saveSelection(source, baseline, target, token);
                        message = getString(R.string.spg_saved_pair, saved, background);
                    } else {
                        message = getString(R.string.spectrogram_spectrum_export_save_success, saved);
                    }
                    ToastHelper.showActionAndLog(this, LogTag.SPECTROGRAM_ACT, message);
                } catch (Exception e) {
                    if (saved != null) ToastHelper.showActionAndLog(this, LogTag.SPECTROGRAM_ACT,
                            getString(R.string.spectrogram_spectrum_export_save_success, saved));
                    if (!exportSpectrumCancellationToken.isCancelled()) {
                        AtomSpectraLog.error(this, LogTag.SPECTROGRAM_ACT, "Cannot export selection", e);
                        ToastHelper.showToastOnly(this, getString(R.string.spectrogram_spectrum_export_save_error,
                                target, e.getMessage()));
                    }
                } finally {
                    SpectrogramStorage.endExport();
                    mainHandler.post(() -> {
                        isExportingSpectrum = false;
                        dismissSpectrumExportingDialog();
                        appContext.sendBroadcast(exportStateChanged);
                    });
                }
            }, "Spectrogram-Export").start();
        });
        names.show();
        dialogs.track(names, a -> {
            if (Objects.equals(recording, AtomSpectraSpectrogramData.instance.getRecordingId()))
                a.showSpectrumExportNameDialog(snapshot, foreground, baseline, mode, compatible);
        }, fileName, saveBackground);
    }

    private void showSpectrumExportingDialog() {
        // A queued click on a dismissed dialog belongs to the export that created it.
        CancellationToken token = exportSpectrumCancellationToken;
        final AlertDialog.Builder alert = new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_exporting_dialog_title)
                .setMessage(getString(R.string.spectrogram_spectrum_exporting_dialog_default_message))
                .setPositiveButton(getString(R.string.dialog_cancel_button), (dialog, whichButton) -> token.cancel())
                .setCancelable(false);

        spectrumExportingDialog = alert.create();
        spectrumExportingDialog.setOwnerActivity(this);
        spectrumExportingDialog.show();
    }

    private void dismissSpectrumExportingDialog() {
        if (spectrumExportingDialog != null) {
            spectrumExportingDialog.dismiss();
            spectrumExportingDialog = null;
        }
    }

    private void checkSpectrumIsExporting() {
        // A second viewer can resume before the first one stops or is destroyed.
        if (!isExportingSpectrum) return;
        if (spectrumExportingDialog != null && spectrumExportingDialog.getOwnerActivity() == this) return;
        dismissSpectrumExportingDialog();
        showSpectrumExportingDialog();
    }

    private static boolean exportDialogActive() {
        return spectrumExportingDialog != null
                && ((AtomSpectraSpectrogram) spectrumExportingDialog.getOwnerActivity()).isActive;
    }

    private AtomSpectraSpectrogramData.Snapshot renderedSnapshot() {
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        return spgView != null ? spgView.getSnapshot() : null;
    }

    private String saveSelection(SpectrogramArchive source, List<AtomSpectraSpectrogramData.SegmentExportRange> ranges,
                                 String name, CancellationToken token) throws java.io.IOException {
        Spectrum spectrum = SpectrogramRangeExporter.read(this, ranges, name, token,
                progress -> runOnUiThread(() -> {
                    if (exportDialogActive()) spectrumExportingDialog.setMessage(progress);
                }));
        runOnUiThread(() -> {
            if (exportDialogActive())
                spectrumExportingDialog.setMessage(getString(
                        R.string.spectrogram_spectrum_export_progress_saving_spectrum, name));
        });
        if (source != null) source.awaitVerified(token);
        token.check();
        return SpectrogramRangeExporter.save(this, spectrum);
    }

    private void reduceSpectrumBin() {
        if (navigator.requestedBin() > 1) {
            applySpectrumBin(navigator.requestedBin() / 2);
        }
    }

    private void increaseSpectrumBin() {
        if (navigator.requestedBin() < SpectrogramUIViewState.MAX_SBIN) {
            applySpectrumBin(navigator.requestedBin() * 2);
        }
    }

    void applySpectrumBin(int value) {
        applySpectrumBin(value, -1, null);
    }

    private void applySpectrumBin(int value, long focus, AtomSpectraSpectrogramView.TimeAnchor point) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        value = Math.max(1, Math.min(value, SpectrogramUIViewState.MAX_SBIN));
        boolean resetPitch = focus < 0 && (state.fitTime || state.intervalBin != 0);
        if (navigator.changeBin(value, focus, point)) return;
        if (snapshot != null && !snapshot.canBinRows(value)) {
            ToastHelper.showToastOnly(this, getString(R.string.spg_incompatible_bin));
            return;
        }
        state.fitTime = false;
        int previous = state.sbin;
        state.setSbin(value, sharedPreferences);
        if (state.sbin != previous || resetPitch) {
            updateControlPanel();
            updateSpectrogram(false, -1, 0, point);
            colors.zoomReady();
        }
    }

    private void showSpectrumBinDialog() {
        final EditText input = new EditText(this);
        SpectrogramDialogs.numberInput(input, InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(SpectrogramUIViewState.instance.sbin));
        input.selectAll();

        AlertDialog dialogShown = new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_bin)
                .setMessage(getString(R.string.spectrogram_spectrum_bin_text, SpectrogramUIViewState.MAX_SBIN))
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        int rows = Integer.parseInt(input.getText().toString().trim());
                        if (rows >= 1 && rows <= SpectrogramUIViewState.MAX_SBIN) applySpectrumBin(rows);
                    } catch (NumberFormatException ignored) {
                        // empty or invalid input: keep current binning
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialogs.track(dialogShown, AtomSpectraSpectrogram::showSpectrumBinDialog, input);
    }
}
