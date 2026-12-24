package org.fe57.atomspectra;

import org.fe57.atomspectra.SpectrogramRangeExporter.Selection;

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
import android.view.ScaleGestureDetector;
import android.view.SubMenu;
import android.view.View;
import org.fe57.atomspectra.AtomSpectraSpectrogramData.Snapshot.Average;
import android.view.WindowManager;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class AtomSpectraSpectrogram extends Activity implements GestureDetector.OnDoubleTapListener, GestureDetector.OnGestureListener {
    private static boolean isActive = false;

    // exporting state
    private static boolean isExportingSpectrum = false;
    private static CancellationToken exportSpectrumCancellationToken = null;
    private static AlertDialog spectrumExportingDialog = null;

    private static final int CBIN_MENU_ID_BASE = 1000; // item id = base + channel binning value

    private SharedPreferences sharedPreferences;
    private GestureDetector gestureDetector;
    private ScaleGestureDetector scaleGestureDetector;
    private Menu optionsMenu;
    private SpectrogramSliceHeader sliceHeader;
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

        // action bar
        ActionBar bar = getActionBar();
        if (bar != null) {
            bar.setDisplayShowHomeEnabled(false);
            bar.setTitle(R.string.spectrogram_menu);
            if (compactLandscape()) {
                View navigation = findViewById(R.id.spgNavigation);
                ((android.view.ViewGroup) navigation.getParent()).removeView(navigation);
                bar.setDisplayShowTitleEnabled(false);
                bar.setCustomView(navigation, new ActionBar.LayoutParams(-1, -1));
                bar.setDisplayShowCustomEnabled(true);
            }
            bar.setDisplayHomeAsUpEnabled(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // intents
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(Constants.ACTION.ACTION_CLOSE_SPECTROGRAM);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_UPDATED);
        intentFilter.addAction(Constants.ACTION.ACTION_UPDATE_MENU);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED);
        androidx.core.content.ContextCompat.registerReceiver(this, mDataUpdateReceiver, intentFilter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);

        updateControlPanel();

        findViewById(R.id.spgTime).setOnClickListener(v -> timeOptions());
        findViewById(R.id.spgChannels).setOnClickListener(v -> channelOptions());
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        sliceHeader = new SpectrogramSliceHeader(this, compactLandscape(), () -> {
            if (spgView.sliceArmed()) display.regionOptions(spgView.pickingBackground());
            else if (!spgView.drawingSlice()) editRegion(sliceHeader.isBackground());
        }, () -> {
            if (!cancelDrawing()) clearRegion(sliceHeader.isBackground());
        });
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::leaveOrCancel);
        display = new SpectrogramDisplay(this, spgView, () -> {
            updateBackgroundMenu();
            updateSpectrogram(false);
        });
        findViewById(R.id.spgPeaks).setOnClickListener(v -> display.options());
        findViewById(R.id.spgSelect).setOnClickListener(v -> display.chooseRegion(false));
        findViewById(R.id.spgBackground).setOnClickListener(v -> display.chooseRegion(true));
        findViewById(R.id.spgSearch).setOnClickListener(v -> showSearch());
        findViewById(R.id.eventCurrent).setOnClickListener(v -> showSearch());
        findViewById(R.id.eventPrevious).setOnClickListener(v -> moveEvent(-1));
        findViewById(R.id.eventNext).setOnClickListener(v -> moveEvent(1));
        findViewById(R.id.spgScaleInfo).setOnClickListener(v -> colorOptions());
        findViewById(R.id.buttonPreviewToggle).setOnClickListener(this::onClick_previewToggle);
        findViewById(R.id.buttonExportSpectrum).setOnClickListener(v -> savePreview());

        // gestures
        gestureDetector = new GestureDetector(this, this);
        gestureDetector.setOnDoubleTapListener(this);
        scaleGestureDetector = new ScaleGestureDetector(this, new ScaleListener());
        spgView.setOnTouchListener((v, event) -> {
            if (navigator.deferTouch(event)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) ignoreTap = spgView.sliceTarget(event);
            if (!ignoreTap) gestureDetector.onTouchEvent(event);
            if (!spgView.fileGestures()) scaleGestureDetector.onTouchEvent(event);

            return false;
        });

        // wire region handles + preview
        if (spgView != null) {
            navigator = new SpectrogramNavigator(this, spgView, () -> {
                updateSpectrogram(false);
                updateMapMenu();
            });
            spgView.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onColorChanged() { showScale(); }
                @Override public void onSliceChanged() { updateSlice(); }
                @Override public void onStopPan() { navigator.interruptPan(); }
                @Override public void onTimePinch(int group, long focus) {
                    applySpectrumBin(group, focus);
                }
                @Override public void onChannelPinch(int group, int offset) {
                    changeChannels(group, offset);
                }
                @Override public void onTimePan(int dy, int overflow) {
                    navigator.pan(dy, overflow);
                }
                @Override public void onViewportChanged() {
                    navigator.viewportChanged();
                    SpectrogramChartsView charts=findViewById(R.id.viewSpectrogramCharts);
                    if (charts != null && charts.isShown()) charts.invalidate();
                }
                @Override
                public void onRowSelectionChanged() {
                    updateSlice();
                    syncRegionsToPreview();
                    display.selectionChanged();
                }
                @Override public void onRateSelection(long first, long last) { display.select(first, last); }
                @Override public void onRateAxis(boolean peak) { display.editAxis(peak); }
                @Override public void onBandSelection(int from, int to) { display.describeBand(from, to); }

                @Override
                public void onVisibleChannelsChanged(int startChannel, int endChannel) {
                    AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
                    if (preview != null && SpectrogramUIViewState.instance.previewVisible) {
                        preview.setVisibleChannelRange(startChannel, endChannel);
                    }
                }
            });
        }

        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        SpectrogramChartsView charts = findViewById(R.id.viewSpectrogramCharts);
        charts.bind(spgView);
        charts.setBandClickListener(this::chooseBand);
        charts.setOnClickListener(v -> chooseCharts());
        sizeCharts(charts, state.chartMask);
        // preview visibility
        AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
        if (preview != null) {
            findViewById(R.id.spgPreviewPanel).setVisibility(state.previewVisible ? View.VISIBLE : View.GONE);
            preview.setCurveColors(SpectrogramRatePlot.MEAN, 0xffffcc66);
            preview.setOnClickListener(v -> display.compare(null));
            preview.setContentDescription(getString(R.string.spg_expand));
            SpectrogramComparison modes = findViewById(R.id.spgComparison);
            modes.bind(state.comparison, chosen -> {
                state.comparison = chosen;
                preview.setMode(chosen);
            });
            preview.setScale(state.scale);
        }
        SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
        if (archive != null && !archive.live && savedInstanceState != null
                && archive.id.equals(savedInstanceState.getString("viewportArchive"))) {
            spgView.restoreOnLayout(savedInstanceState.getLong("viewportCenter", -1),
                    savedInstanceState.getBoolean("viewportSlice"));
        }
        Object savedDialog = getLastNonConfigurationInstance();
        if (savedDialog instanceof SpectrogramSearchDialog.State) {
            restoreSearch = (SpectrogramSearchDialog.State) savedDialog;
        }
        if (savedDialog instanceof SpectrogramCompareDialog.State)
            display.compare((SpectrogramCompareDialog.State) savedDialog);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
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
        if (search != null && search.visible()) return search.state;
        return display.retain();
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
        SpectrogramComparison modes = findViewById(R.id.spgComparison);
        boolean both = signal && background;
        modes.setVisibility(both ? View.VISIBLE : View.GONE);
        findViewById(R.id.spgPreviewActions).setVisibility(signal || background ? View.VISIBLE : View.GONE);
        TextView name = findViewById(R.id.spgPreviewName);
        name.setVisibility(both ? View.GONE : View.VISIBLE);
        name.setText(signal ? R.string.event_sliced : R.string.event_bg);
        name.setTextColor(signal ? 0xffffcc66 : 0xff70baff);
        TextView save = findViewById(R.id.buttonExportSpectrum);
        boolean narrow = both && getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                && getResources().getConfiguration().screenWidthDp < 850;
        save.setText(narrow ? "" : getString(R.string.spg_save));
        save.setCompoundDrawablesWithIntrinsicBounds(narrow ? R.drawable.ic_menu_save : 0, 0, 0, 0);
        int inset = Math.round((narrow ? 12 : 6) * getResources().getDisplayMetrics().density);
        save.setPadding(inset, 0, inset, 0);
        updateExportButton();
        modes.select(state.comparison);
        preview.setMode(signal && background ? state.comparison : SpectrogramComparison.Mode.OVERLAY);
        if (!signal && !background) {
            rangePreview.cancel();
            preview.showStatus(getString(R.string.spg_select_prompt));
            return;
        }
        if (snapshot.source != null && (snapshot.stride() > 1
                || signal && (snapshot.outside(state.fgLeftBound) || snapshot.outside(state.fgRightBound))
                || background && (snapshot.outside(state.bgLeftBound) || snapshot.outside(state.bgRightBound)))) {
            preview.setScale(state.scale);
            preview.setVisibleChannelRange(spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
            rangePreview.load(this, preview, signal ? snapshot.range(state.fgLeftBound, state.fgRightBound) : null,
                    background ? snapshot.range(state.bgLeftBound, state.bgRightBound) : null);
            return;
        }
        rangePreview.cancel();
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
        preview.setScale(state.scale);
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
        preview.setVisibleChannelRange(spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
    }

    @Override
    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
        AtomSpectraSpectrogramView plot=findViewById(R.id.viewSpectrogram);
        if (plot.consumedSliceTouch(e)) return false;
        if (plot.inspectPause(e.getX(), e.getY(), display)) return true;
        if (!plot.isTouchInContentArea(e.getX(), e.getY())) return false;
        AtomSpectraSpectrogramView.SelectionBound b=plot.rowAt(e.getY());
        AtomSpectraSpectrogramData.Snapshot snap=plot.getSnapshot();
        if(b==null || snap==null) return false;
        AtomSpectraSpectrogramData.SegmentData seg=snap.getSegments().get(b.segmentIndex);
        StringBuilder text=new StringBuilder();
        int size = SpectrogramUIViewState.instance.sbin;
        int last = seg.binEnd(seg.timeBin(b.rowIndex, size), size);
        int stored = seg.stored(last);
        long time = seg.getTimestamps().get(stored);
        double duration = 0;
        for (int i = seg.stored(b.rowIndex); i <= stored; i++) duration += seg.getDurations().get(i);
        long first = snap.globalRow(b);
        text.append(getString(R.string.spg_window_rows, first + 1, first + 1 + last - b.rowIndex, snap.totalRows()));
        if (time > 0) text.append("\n").append(java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(time)));
        text.append("\n").append(getString(R.string.spg_duration)).append(" · ").append(rate(duration));
        RowTelemetry t = seg.getTelemetry(stored);
        if (last > b.rowIndex && t != null && t != RowTelemetry.EMPTY)
            text.append("\n\n").append(getString(R.string.spg_end_sample));
        if(t!=null) {
            appendMetric(text,R.string.spg_lat,t.latitude);
            appendMetric(text,R.string.spg_lon,t.longitude);
            appendMetric(text,R.string.spg_accuracy,t.accuracy);
            appendMetric(text,R.string.spg_temperature,t.temperature);
            appendMetric(text,R.string.spg_dose,t.dose);
            appendMetric(text,R.string.spg_dose_error,t.doseError);
            appendMetric(text,R.string.spg_comp_error,t.compensatedError);
            appendMetric(text,R.string.spg_speed_accuracy,t.speedAccuracy);
            if (Double.isFinite(t.provider)) text.append("\n").append(getString(R.string.spg_provider))
                    .append(": ").append(SpectrogramChartsView.provider(this, t.provider));
            if (Double.isFinite(t.fixMillis)) text.append("\n").append(getString(R.string.spg_fix))
                    .append(": ").append(java.text.DateFormat.getDateTimeInstance().format(
                            new java.util.Date((long) t.fixMillis)));
            appendMetric(text,R.string.spg_comp,t.compensated);
            appendMetric(text,R.string.spg_alt,t.altitude);
            appendMetric(text,R.string.spg_speed,t.speed);
            appendMetric(text,R.string.spg_pressure,t.pressure);
        }
        AlertDialog.Builder info = new AlertDialog.Builder(this).setTitle(R.string.spg_row)
                .setMessage(text.toString()).setNegativeButton(android.R.string.cancel, null);
        if (snap.source != null) {
            long row = snap.globalRow(b);
            if (SpectrogramUIViewState.instance.sbin > 1)
                info.setPositiveButton(getString(R.string.spg_at_row, row + 1), (dialog, which) -> navigator.detail(row));
            info.setNeutralButton(R.string.spg_select, (dialog, which) -> {
                if (renderedSnapshot() != snap) return;
                SpectrogramUIViewState state = SpectrogramUIViewState.instance;
                state.selectRegion(false);
                state.fgLeftBound = snap.project(row);
                int bin = seg.timeBin(b.rowIndex, state.sbin);
                state.fgRightBound = snap.project(row + seg.binEnd(bin, state.sbin) - b.rowIndex);
                updateSpectrogram(false);
            });
        }
        info.show();
        return true;
    }

    private void appendMetric(StringBuilder text,int label,double value) {
        if(Double.isFinite(value)) text.append("\n").append(getString(label)).append(": ").append(value);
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

    private boolean compactLandscape() {
        android.content.res.Configuration config = getResources().getConfiguration();
        return config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                && config.screenHeightDp < 420;
    }

    void sliceHeaderVisibilityChanged(boolean visible) {
        if (navigator != null) navigator.shareTitleSpace(visible);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.atom_spectra_spectrogram, menu);
        MenuHelper.showOverflowIcons(menu);
        if (!compactLandscape() && getResources().getConfiguration().screenWidthDp >= 360)
            menu.findItem(R.id.action_spg_charts).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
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

    private void clearSpectrogram() {
        if (!AtomSpectraService.isSpectrogramRecordingActive() && !SpectrogramRecorder.hasPendingWork()) {
            AtomSpectraSpectrogramData.instance.clear();
            SpectrogramUIViewState.instance.clearSelection();
            AtomSpectraSpectrogramData.notifyUpdated(this);
            finish();
            return;
        }

        List<DialogHelper.StackedAction> actions = new ArrayList<>();
        if (AtomSpectraSpectrogramData.instance.hasCompletedSegments()) {
            actions.add(new DialogHelper.StackedAction(getString(R.string.spectrogram_clear_completed_button), () -> {
                AtomSpectraSpectrogramData.instance.leaveOnlyLastSegment();
                SpectrogramUIViewState.instance.resetVerticalScroll(true);
                AtomSpectraSpectrogramData.notifyUpdated(this);
            }));
        }
        actions.add(new DialogHelper.StackedAction(getString(R.string.spectrogram_clear_restart_button), () -> {
            SpectrogramUIViewState.instance.clearSelection();
            sendBroadcast(new Intent(Constants.ACTION.ACTION_RESTART_SPECTROGRAM).setPackage(Constants.PACKAGE_NAME));
        }));
        actions.add(new DialogHelper.StackedAction(getString(R.string.dialog_cancel_button), null));

        DialogHelper.showStackedActions(this,
                getString(R.string.spectrogram_clear_title),
                getString(R.string.spectrogram_clear_text),
                true,
                actions.toArray(new DialogHelper.StackedAction[0]));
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
            return;
        }
        changeChannels(newCbin, state.horizontalOffsetPx);
    }

    private void changeChannels(int group, int offset) {
        int orientation = getResources().getConfiguration().orientation;
        Runnable commit = () -> {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            state.fitChannels = group == 0;
            if (group > 0) state.setCbin(orientation, group, sharedPreferences);
            state.horizontalOffsetPx = offset;
            updateChannelBinMenu();
            showChannelGroup(group);
        };
        if (!navigator.prepareChannels(Math.max(1, group), group == 0, commit)) {
            ((AtomSpectraSpectrogramView)findViewById(R.id.viewSpectrogram)).endPinch();
            commit.run();
            updateSpectrogram(false);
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
                } else updateSpectrogram(false);
                updateMapMenu();
            } else if (Constants.ACTION.ACTION_UPDATE_MENU.equals(action)) {
                updateRecordingState();
                updateMapMenu();
            } else if (Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED.equals(action)) {
                updateControlPanel();
            }
        }

    };

    @Override
    protected void onStart() {
        super.onStart();
        isActive = true;
        SpectrogramMemory.configure(this);

        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        String currentRecordingId = AtomSpectraSpectrogramData.instance.getRecordingId();
        if (!Objects.equals(state.recordingId, currentRecordingId)) {
            state.onNewRecording(currentRecordingId);
            SpectrogramArchive source = AtomSpectraSpectrogramData.instance.archive();
            if (source != null && !source.live) state.resetVerticalScroll(false);
            state.setSbin(1, sharedPreferences);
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
        navigator.trim();
    }

    @Override
    protected void onStop() {
        ((AtomSpectraSpectrogramView) findViewById(R.id.viewSpectrogram)).cancelSlice();
        super.onStop();
        isActive = false;
        navigator.pause();
        rangePreview.cancel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (SpectrogramUIViewState.instance.readChannelVisibility(sharedPreferences)) {
            rangePreview.cancel();
            updateSpectrogram(false);
        }
        checkSpectrumIsExporting();
    }

    @Override
    protected void onDestroy() {
        sliceHeader.close();
        if (search != null) search.close(isChangingConfigurations());
        display.close();
        rangePreview.close();
        navigator.close();
        super.onDestroy();
        unregisterReceiver(mDataUpdateReceiver);
        dismissSpectrumExportingDialog();
    }

    private void updateRecordingState() {
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        if (spgView != null) {
            spgView.setRecordingState(AtomSpectraService.isSpectrogramRecordingActive(), sharedPreferences.getInt(
                    Constants.CONFIG.CONF_SPG_DELTA_DURATION, Constants.SPG_INTERVAL_DEFAULT));
        }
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
        findViewById(R.id.eventNav).setVisibility(active ? View.VISIBLE : View.GONE);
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
        current.setText(label + "\n" + band + "  ·  " + getString(R.string.search_time_order));
        current.setContentDescription(label + ". " + band + ". " + getString(R.string.search_return));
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

    private void timeOptions() {
        int bin = navigator.requestedBin();
        String[] actions = {getString(R.string.spg_view_all), getString(R.string.spg_zoom_in),
                getString(R.string.spg_zoom_out), getString(R.string.spg_detail), getString(R.string.spg_custom)};
        new AlertDialog.Builder(this).setTitle(getString(R.string.spg_group, bin))
                .setItems(actions, (d, index) -> {
                    switch (index) {
                        case 0: navigator.fitRecording(); break;
                        case 1: reduceSpectrumBin(); break;
                        case 2: increaseSpectrumBin(); break;
                        case 3: applySpectrumBin(1); break;
                        case 4: showSpectrumBinDialog(); break;
                    }
                }).show();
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
        new AlertDialog.Builder(this).setTitle(R.string.spectrogram_channel_bin)
                .setSingleChoiceItems(labels, selected, (d, i) -> {
                    d.dismiss();
                    if (i == 0) fitAllChannels();
                    else applyChannelBin(bins[i - 1]);
                }).show();
    }

    private static String rate(double value) {
        java.text.NumberFormat fmt = java.text.NumberFormat.getNumberInstance();
        fmt.setGroupingUsed(false);
        fmt.setMaximumFractionDigits(value < 0.1 ? 6 : 2);
        return fmt.format(value);
    }

    private double shownLow = Double.NaN, shownHigh = Double.NaN;
    private boolean scaleAvailable;
    private int shownMode = -1;

    private void showScale() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        TextView scale = findViewById(R.id.spgScaleInfo);
        boolean available = renderedSnapshot() != null && renderedSnapshot().rowCount() > 0;
        int mode = SpectrogramUIViewState.instance.projection.mode;
        if (available == scaleAvailable && shownMode == mode && shownLow == plot.colorLow() && shownHigh == plot.colorHigh()) return;
        shownMode = mode;
        scaleAvailable = available;
        shownLow = plot.colorLow();
        shownHigh = plot.colorHigh();
        scale.setEnabled(available);
        if (!available) scale.setText(R.string.spg_none);
        else if (mode != 0) scale.setText(getString(R.string.spg_mode_scale,
                getString(mode == 1 ? R.string.event_change : R.string.event_maxima),
                (mode == 1 ? "±" : "") + rate(shownHigh)));
        else if (compactLandscape() || getResources().getConfiguration().screenWidthDp < 400)
            scale.setText(getString(R.string.spg_compact_scale, rate(shownLow), rate(shownHigh)));
        else scale.setText(getString(R.string.spg_fixed, rate(shownLow), rate(shownHigh)));
    }

    private void colorOptions() {
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (20 * getResources().getDisplayMetrics().density);
        form.setPadding(inset, inset / 2, inset, 0);
        TextView info = new TextView(this);
        info.setText(state.colorFirst < 0 ? getString(R.string.spg_manual)
                : getString(R.string.spg_fixed_info, state.colorFirst + 1, state.colorLast + 1));
        form.addView(info);
        EditText lo = new EditText(this), hi = new EditText(this);
        for (EditText field : new EditText[]{lo, hi}) {
            field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            TextView label = new TextView(this);
            label.setText(field == lo ? R.string.spg_min_cps : R.string.spg_max_cps);
            form.addView(label);
            form.addView(field);
        }
        if (state.projection.difference()) {
            form.getChildAt(1).setVisibility(View.GONE);
            lo.setVisibility(View.GONE);
        }
        lo.setText(state.projection.difference() ? "0" : rate(plot.colorLow()));
        hi.setText(rate(plot.colorHigh()));
        android.widget.Button visible = new android.widget.Button(this);
        visible.setText(R.string.spg_fit_colors);
        form.addView(visible);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.spg_ui_color)
                .setView(scroll).setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).show();
        visible.setOnClickListener(v -> {
            double maximum = plot.visibleMaximum();
            if (maximum <= 0) return;
            state.colorCeiling = maximum;
            state.colorFirst = navigator.visibleFirst();
            state.colorLast = navigator.visibleLast();
            state.colorBarMinFraction = 0;
            state.colorBarMaxFraction = 1;
            dialog.dismiss();
            updateSpectrogram(false);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                double low = Double.parseDouble(lo.getText().toString().replace(',', '.'));
                double high = Double.parseDouble(hi.getText().toString().replace(',', '.'));
                if (!(low >= 0 && high > low && high <= Float.MAX_VALUE && (float) (low / high) < 1))
                    throw new NumberFormatException();
                state.colorFirst = state.colorLast = -1;
                state.colorCeiling = high;
                state.colorBarMinFraction = (float) (low / high);
                state.colorBarMaxFraction = 1;
                dialog.dismiss();
                updateSpectrogram(false);
            } catch (NumberFormatException e) {
                hi.setError(getString(R.string.spg_invalid));
            }
        });
    }

    private void sizeCharts(SpectrogramChartsView charts, int mask) {
        charts.setVisibility(mask == 0 ? View.GONE : View.VISIBLE);
        if (mask != 0 && getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            android.view.ViewGroup.LayoutParams params = charts.getLayoutParams();
            int dp = Math.min(getResources().getConfiguration().screenHeightDp / 4, 48 * Integer.bitCount(mask));
            params.height = (int) (dp * getResources().getDisplayMetrics().density);
            charts.setLayoutParams(params);
        }
    }

    private void chooseCharts() {
        SpectrogramUIViewState st = SpectrogramUIViewState.instance;
        String[] labels = new String[SpectrogramChartsView.LABELS.length];
        boolean[] checked = new boolean[labels.length];
        for (int i=0;i<labels.length;i++) {
            labels[i] = getString(i == SpectrogramChartsView.BAND
                    ? R.string.spg_band_chart : SpectrogramChartsView.LABELS[i]);
            checked[i]=(st.chartMask & (1<<i)) != 0;
        }
        final int[] mask={st.chartMask};
        new AlertDialog.Builder(this).setTitle(R.string.spg_charts)
            .setMultiChoiceItems(labels,checked,(dialog,which,on)->{
                if(on && Integer.bitCount(mask[0])>=4) {
                    ToastHelper.showToastOnly(this, getString(R.string.spg_graph_limit));
                    ((AlertDialog)dialog).getListView().setItemChecked(which,false);
                    return;
                }
                if(on) mask[0]|=1<<which; else mask[0]&=~(1<<which);
            }).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(dialog,which)->{
                boolean addBand = (st.chartMask & 1) == 0 && (mask[0] & 1) != 0;
                st.chartMask=mask[0];
                SpectrogramChartsView charts=findViewById(R.id.viewSpectrogramCharts);
                if ((st.chartMask & 1) == 0) charts.releasePage();
                sizeCharts(charts, st.chartMask);
                charts.invalidate();
                if (addBand) chooseBand();
            }).show();
    }

    private void chooseBand() {
        SpectrogramBandDialog.show(this, renderedSnapshot(), findViewById(R.id.viewSpectrogramCharts));
    }

    private SpectrogramNavigator navigator;
    private final SpectrogramSelectionPreview rangePreview = new SpectrogramSelectionPreview();
    private SpectrogramDisplay display;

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
        if (!cancelDrawing()) finish();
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

    private void selectRows() { selectRows(false, null); }
    void editRegion(boolean background) { selectRows(background, null); }

    @SuppressLint("SetTextI18n") // Editable row numbers must round-trip through Long.parseLong.
    private void selectRows(boolean forBackground, Runnable after) {
        ((AtomSpectraSpectrogramView) findViewById(R.id.viewSpectrogram)).cancelSlice();
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        if (snapshot == null || snapshot.source == null || snapshot.totalRows() == 0) return;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (18 * getResources().getDisplayMetrics().density);
        form.setPadding(padding, 0, padding, 0);
        EditText first = new EditText(this), last = new EditText(this);
        CheckBox background = new CheckBox(this);
        background.setText(R.string.spg_as_background);
        background.setChecked(forBackground);
        first.setInputType(InputType.TYPE_CLASS_NUMBER);
        last.setInputType(InputType.TYPE_CLASS_NUMBER);
        first.setHint(R.string.spg_first_row);
        last.setHint(R.string.spg_last_row);
        LinearLayout bounds = new LinearLayout(this);
        bounds.addView(first, new LinearLayout.LayoutParams(0, -2, 1));
        bounds.addView(last, new LinearLayout.LayoutParams(0, -2, 1));
        TextView limits = new TextView(this);
        limits.setText(getString(R.string.spg_range_limits, snapshot.totalRows()));
        form.addView(limits);
        form.addView(bounds);
        android.widget.Button selectAll = new android.widget.Button(this);
        selectAll.setText(R.string.spg_select_all);
        form.addView(selectAll);
        form.addView(background);
        android.widget.Button clear = new android.widget.Button(this);
        form.addView(clear);
        Runnable all = () -> {
            first.setText("1");
            last.setText(Long.toString(snapshot.totalRows()));
        };
        Runnable fill = () -> {
            boolean bg = background.isChecked();
            clear.setVisibility((bg ? state.bgSelected : state.fgSelected) ? View.VISIBLE : View.GONE);
            clear.setText(bg ? R.string.spg_clear_bg : R.string.spg_slice_clear);
            if (bg ? state.bgSelected : state.fgSelected) {
                first.setText(Long.toString(1 + snapshot.globalRow(bg ? state.bgLeftBound : state.fgLeftBound)));
                last.setText(Long.toString(1 + snapshot.globalRow(bg ? state.bgRightBound : state.fgRightBound)));
            } else {
                first.setText(Long.toString(Math.max(0, navigator.visibleFirst()) + 1));
                last.setText(Long.toString(Math.max(0, navigator.visibleLast()) + 1));
            }
        };
        background.setOnCheckedChangeListener((v, checked) -> fill.run());
        fill.run();
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.spg_range).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show();
        clear.setOnClickListener(v -> {
            dialog.dismiss();
            clearRegion(background.isChecked());
        });
        selectAll.setOnClickListener(v -> all.run());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long lo = Long.parseLong(first.getText().toString()) - 1;
                long hi = Long.parseLong(last.getText().toString()) - 1;
                AtomSpectraSpectrogramData.Snapshot current = renderedSnapshot();
                if (current == null || current.source != snapshot.source || lo < 0 || hi < 0
                        || Math.max(lo, hi) >= snapshot.totalRows()) throw new NumberFormatException();
                state.selectRegion(background.isChecked());
                if (background.isChecked()) {
                    if (!state.backgroundVisible) state.setBackgroundVisible(true, sharedPreferences);
                    state.bgLeftBound = current.project(Math.min(lo, hi));
                    state.bgRightBound = current.project(Math.max(lo, hi));
                } else {
                    state.fgLeftBound = current.project(Math.min(lo, hi));
                    state.fgRightBound = current.project(Math.max(lo, hi));
                }
                dialog.dismiss();
                updateSpectrogram(false);
                if (after != null) after.run();
            } catch (NumberFormatException e) {
                last.setError(getString(R.string.spg_bad_range));
            }
        });
    }

    private void updateSpectrogram(boolean scrollToBottom) {
        updateSpectrogram(scrollToBottom, -1, 0);
    }

    void publishPage(long center, int carry) {
        updateSpectrogram(false, center, carry);
        updateMapMenu();
    }

    private void updateSpectrogram(boolean scrollToBottom, long center, int carry) {
        if (isActive) {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            String recording = AtomSpectraSpectrogramData.instance.getRecordingId();
            if (!Objects.equals(recording, state.recordingId)) state.onNewRecording(recording);
            AtomSpectraSpectrogramData.Snapshot snapshot = AtomSpectraSpectrogramData.instance.takeSnapshot();
            navigator.bind(snapshot);
            if (snapshot.stride() > 1 && snapshot.stride() != state.sbin) {
                state.setSbin(snapshot.stride(), sharedPreferences);
                updateControlPanel();
            } else if (!snapshot.canBinRows(state.sbin)) {
                state.sbin = 1;
                updateControlPanel();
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
                        center < 0 ? null : snapshot.atRow(center), carry);
                SpectrogramChartsView charts = findViewById(R.id.viewSpectrogramCharts);
                if (charts != null) {
                    if (snapshot.rowCount() == 0) charts.releasePage();
                    charts.invalidate();
                }
                if (center < 0) navigator.viewportChanged();
            }
            updateControlPanel();
            showScale();
            syncRegionsToPreview();
        }
    }

    private int shownTime = -1, shownChannels = -1;

    private void showChannelGroup(int group) {
        if (shownChannels == group) return;
        shownChannels = group;
        TextView channels = findViewById(R.id.spgChannels);
        channels.setText(toolLabel(group == 0 ? "↔" : "×" + group, R.string.spg_ui_channels));
    }

    private void updateControlPanel() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int sbin = state.sbin;
        int cbin = state.getCbin(getResources().getConfiguration().orientation);

        if (shownTime != sbin) {
            shownTime = sbin;
            TextView time = findViewById(R.id.spgTime);
            time.setText(toolLabel("×" + sbin, R.string.spg_time));
        }
        showChannelGroup(state.fitChannels ? 0 : cbin);
        updateSlice();
        boolean archive = renderedSnapshot() != null && renderedSnapshot().source != null && renderedSnapshot().totalRows() > 0;
        for (int id : new int[]{R.id.spgTime, R.id.spgSelect, R.id.spgBackground, R.id.spgPeaks, R.id.spgSearch}) {
            View button = findViewById(id);
            button.setEnabled(archive);
            button.setAlpha(archive ? 1f : .4f);
        }
        updateExportButton();
    }

    private void updateSlice() {
        if (sliceHeader == null) return;
        sliceHeader.update();
        updateEventNavigation();
        AtomSpectraSpectrogramView plot = findViewById(R.id.viewSpectrogram);
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        TextView preview = findViewById(R.id.buttonPreviewToggle);
        int color = state.previewVisible ? 0xff55dbeb : state.fgSelected ? 0xffffcc66 : 0xffb9dddd;
        if (preview.getCurrentTextColor() != color) preview.setTextColor(color);
        preview.setSelected(state.previewVisible);
        regionButton(R.id.spgSelect, plot.sliceArmed() && !plot.pickingBackground(),
                state.fgSelected, R.string.spg_slice, R.string.spg_slice_hint);
        regionButton(R.id.spgBackground, plot.sliceArmed() && plot.pickingBackground(),
                state.bgSelected, R.string.event_bg, R.string.event_bg_pick);
    }

    private void regionButton(int id, boolean armed, boolean selected, int title, int hint) {
        TextView button = findViewById(id);
        int label = armed ? android.R.string.cancel : selected ? R.string.spg_chosen : title;
        if (Integer.valueOf(label).equals(button.getTag())) return;
        button.setTag(label);
        button.setSelected(selected && !armed);
        button.setText(selected && !armed ? getString(label, getString(title)) : getString(label));
        button.setContentDescription(armed ? getString(R.string.spg_cancel_draw, getString(title))
                : selected ? getString(R.string.spg_region_actions, getString(title)) : getString(hint));
    }

    private CharSequence toolLabel(String value, int title) {
        android.text.SpannableString label = new android.text.SpannableString(value + "\n" + getString(title));
        label.setSpan(new android.text.style.RelativeSizeSpan(1.35f), 0, value.length(), 0);
        label.setSpan(new android.text.style.ForegroundColorSpan(0xff55dbeb), 0, value.length(), 0);
        return label;
    }

    // export works on the rendered snapshot, so its availability is decided by it too
    private void updateExportButton() {
        View exportButton = findViewById(R.id.buttonExportSpectrum);
        if (exportButton != null) {
            AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
            boolean available = snapshot != null && snapshot.rowCount() > 0 && (snapshot.source != null
                    || AtomSpectraSpectrogramData.instance.getSpectrogramFileName() != null);
            exportButton.setEnabled(!isExportingSpectrum && available);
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
            selectRows(false, () -> togglePreview(true));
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
        if (page == null || page.rowCount() == 0 || isExportingSpectrum) return;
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
        String basePrefix = "";
        if (snapshot.source != null && snapshot.source.failure != null) {
            ToastHelper.showToastOnly(this, getString(R.string.spectrogram_load_error, snapshot.source.failure.getMessage()));
            return;
        }
        if (!snapshot.firstSuffix().isEmpty()) {
            basePrefix = snapshot.firstSuffix() + "-";
        }

        int paddingPx = (int) (16 * getResources().getDisplayMetrics().density);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(paddingPx, paddingPx, paddingPx, 0);

        InputFilter filenameFilter = (source, start, end, dest, dstart, dend) -> {
            for (int i = start; i < end; i++) {
                char c = source.charAt(i);
                if ("/\\*?<>|:\"'".indexOf(c) >= 0) {
                    ToastHelper.showToastAndLog(this, LogTag.SPECTROGRAM_ACT, getString(R.string.spectrogram_spectrum_export_name_invalid_char));
                    return "";
                }
            }
            return null;
        };

        final CheckBox fgCheckBox = new CheckBox(this);
        boolean foregroundVisible = foreground != null;
        fgCheckBox.setText(R.string.event_sliced);
        fgCheckBox.setTextColor(0xffffcc66);
        fgCheckBox.setChecked(foregroundVisible);
        fgCheckBox.setEnabled(foregroundVisible);

        final EditText fgNameInput = new EditText(this);
        fgNameInput.setEnabled(foregroundVisible);
        fgNameInput.setHint(R.string.spectrogram_spectrum_export_fg_name_hint);
        fgNameInput.setText(basePrefix + getString(R.string.spectrogram_spectrum_export_fg_name_default));
        fgNameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        fgNameInput.setFilters(new InputFilter[]{filenameFilter});

        LinearLayout fgRow = new LinearLayout(this);
        fgRow.setOrientation(LinearLayout.HORIZONTAL);
        fgRow.addView(fgCheckBox);
        fgRow.addView(fgNameInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (foregroundVisible) container.addView(fgRow);

        final boolean backgroundVisible = baseline != null;
        final CheckBox bgCheckBox = new CheckBox(this);
        bgCheckBox.setText(R.string.event_bg);
        bgCheckBox.setTextColor(0xff70baff);
        bgCheckBox.setChecked(backgroundVisible && mode != SpectrogramComparison.Mode.SLICE);
        bgCheckBox.setEnabled(backgroundVisible);

        final EditText bgNameInput = new EditText(this);
        bgNameInput.setHint(R.string.spectrogram_spectrum_export_bg_name_hint);
        bgNameInput.setText(basePrefix + getString(R.string.spectrogram_spectrum_export_bg_name_default));
        bgNameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        bgNameInput.setFilters(new InputFilter[]{filenameFilter});
        bgNameInput.setEnabled(bgCheckBox.isChecked());

        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        bgRow.addView(bgCheckBox);
        bgRow.addView(bgNameInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (backgroundVisible) container.addView(bgRow);
        CheckBox combined = new CheckBox(this);
        combined.setText(R.string.spg_combined);
        combined.setChecked(compatible && mode == SpectrogramComparison.Mode.DIFFERENCE);
        Runnable update = () -> {
            fgNameInput.setEnabled(fgCheckBox.isChecked());
            bgNameInput.setEnabled(bgCheckBox.isChecked());
            combined.setVisibility(compatible && fgCheckBox.isChecked() && bgCheckBox.isChecked() ? View.VISIBLE : View.GONE);
        };
        fgCheckBox.setOnCheckedChangeListener((v, checked) -> update.run());
        bgCheckBox.setOnCheckedChangeListener((v, checked) -> update.run());
        update.run();
        container.addView(combined);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(container);

        AlertDialog names = new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_export_dialog_title)
                .setMessage(getString(foregroundVisible && backgroundVisible && !compatible ? R.string.spg_save_separate
                        : mode == SpectrogramComparison.Mode.DIFFERENCE
                        ? R.string.spg_save_difference : R.string.spectrogram_spectrum_export_dialog_message))
                .setView(scroll)
                .setPositiveButton(R.string.spg_save, null)
                .setNegativeButton(android.R.string.cancel, null).show();
        names.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            boolean exportFg = fgCheckBox.isChecked();
            boolean exportBg = bgCheckBox.isChecked();
            if (isExportingSpectrum) return;
            if (snapshot.source != AtomSpectraSpectrogramData.instance.archive()
                    || !Objects.equals(recording, AtomSpectraSpectrogramData.instance.getRecordingId())) {
                ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
                return;
            }
            if (!exportFg && !exportBg) {
                ToastHelper.showToastAndLog(this, LogTag.SPECTROGRAM_ACT, getString(R.string.spectrogram_spectrum_export_nothing_selected_error));
                return;
            }
            String bgName = bgNameInput.getText().toString().trim();
            String fgName = fgNameInput.getText().toString().trim();
            if ((exportBg && bgName.isEmpty()) || (exportFg && fgName.isEmpty())) {
                ToastHelper.showToastAndLog(this, LogTag.SPECTROGRAM_ACT, getString(R.string.spectrogram_spectrum_export_name_empty_error));
                return;
            }

            if (snapshot.source != null && snapshot.source.failure != null) {
                ToastHelper.showToastOnly(this, getString(R.string.spectrogram_load_error,
                        snapshot.source.failure.getMessage()));
                return;
            }
            names.dismiss();
            boolean together = exportBg && exportFg && combined.isChecked();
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
            new Thread(() -> {
                appContext.sendBroadcast(exportStateChanged);
                try {
                    CancellationToken token = exportSpectrumCancellationToken;
                    SpectrogramArchive source = snapshot.source;
                    if (source != null) source.awaitVerified(token);
                    Selection background = exportBg ? readSelection(baseline, bgName, token) : null;
                    if (exportBg && !together) saveSelection(source, background, null);
                    if (exportFg) {
                        Selection signal = readSelection(foreground, fgName, token);
                        saveSelection(source, signal, together ? background : null);
                    }
                } catch (Exception e) {
                    if (!exportSpectrumCancellationToken.isCancelled()) {
                        AtomSpectraLog.error(this, LogTag.SPECTROGRAM_ACT, "Cannot export selection", e);
                        ToastHelper.showToastOnly(this, getString(R.string.spectrogram_spectrum_export_save_error,
                                exportFg ? fgName : bgName, e.getMessage()));
                    }
                } finally {
                    SpectrogramStorage.endExport();
                    isExportingSpectrum = false;
                    mainHandler.post(() -> dismissSpectrumExportingDialog());
                    appContext.sendBroadcast(exportStateChanged);
                }
            }).start();
        });
    }

    private void showSpectrumExportingDialog() {
        final AlertDialog.Builder alert = new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_exporting_dialog_title)
                .setMessage(getString(R.string.spectrogram_spectrum_exporting_dialog_default_message))
                .setPositiveButton(getString(R.string.dialog_cancel_button), (dialog, whichButton) -> {
                    if (exportSpectrumCancellationToken != null) {
                        exportSpectrumCancellationToken.cancel();
                    }
                })
                .setCancelable(false);

        spectrumExportingDialog = alert.show();
    }

    private void dismissSpectrumExportingDialog() {
        if (spectrumExportingDialog != null) {
            spectrumExportingDialog.dismiss();
            spectrumExportingDialog = null;
        }
    }

    private void checkSpectrumIsExporting() {
        if (isActive && isExportingSpectrum && spectrumExportingDialog == null) {
            showSpectrumExportingDialog();
        }
    }

    private AtomSpectraSpectrogramData.Snapshot renderedSnapshot() {
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        return spgView != null ? spgView.getSnapshot() : null;
    }

    private Selection readSelection(List<AtomSpectraSpectrogramData.SegmentExportRange> ranges,
                                    String name, CancellationToken token) throws java.io.IOException {
        return SpectrogramRangeExporter.read(this, ranges, name, token,
                progress -> runOnUiThread(() -> {
                    if (isActive && spectrumExportingDialog != null) spectrumExportingDialog.setMessage(progress);
                }));
    }

    private void saveSelection(SpectrogramArchive source, Selection signal, Selection background) throws java.io.IOException {
        exportSpectrumCancellationToken.check();
        runOnUiThread(() -> {
            if (isActive && spectrumExportingDialog != null)
                spectrumExportingDialog.setMessage(getString(
                        R.string.spectrogram_spectrum_export_progress_saving_spectrum, signal.spectrum.getSuffix()));
        });
        if (source != null) source.awaitVerified(exportSpectrumCancellationToken);
        String path = SpectrogramRangeExporter.save(this, signal, background);
        ToastHelper.showActionAndLog(this, LogTag.SPECTROGRAM_ACT,
                getString(R.string.spectrogram_spectrum_export_save_success, new java.io.File(path).getName()));
    }

    private class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public void onScaleEnd(ScaleGestureDetector detector) {
            float currentSpanX = detector.getCurrentSpanX();
            float previousSpanX = detector.getPreviousSpanX();
            float deltaXDp = pxToDp(Math.abs(currentSpanX - previousSpanX));
            float currentSpanY = detector.getCurrentSpanY();
            float previousSpanY = detector.getPreviousSpanY();
            float deltaYDp = pxToDp(Math.abs(currentSpanY - previousSpanY));

            float horizontalFactor = currentSpanX / previousSpanX;
            float verticalFactor = currentSpanY / previousSpanY;

            if (deltaXDp > 50) {
                if (horizontalFactor > 1.4) {
                    reduceChannelBin();
                }

                if (horizontalFactor < 0.7) {
                    increaseChannelBin();
                }
            }

            if (deltaYDp > 50) {
                if (verticalFactor > 1.4) {
                    reduceSpectrumBin();
                }

                if (verticalFactor < 0.7) {
                    increaseSpectrumBin();
                }
            }
        }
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
        applySpectrumBin(value, -1);
    }

    private void applySpectrumBin(int value, long focus) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        value = Math.max(1, Math.min(value, SpectrogramUIViewState.MAX_SBIN));
        if (navigator.changeBin(value, focus)) return;
        if (snapshot != null && !snapshot.canBinRows(value)) {
            ToastHelper.showToastOnly(this, getString(R.string.spg_incompatible_bin));
            return;
        }
        state.fitTime = false;
        int previous = state.sbin;
        state.setSbin(value, sharedPreferences);
        if (state.sbin != previous) {
            updateControlPanel();
            updateSpectrogram(false);
        }
    }

    private void showSpectrumBinDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(String.valueOf(SpectrogramUIViewState.MAX_SBIN).length())});
        input.setText(String.valueOf(SpectrogramUIViewState.instance.sbin));
        input.selectAll();

        new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_bin)
                .setMessage(getString(R.string.spectrogram_spectrum_bin_text, SpectrogramUIViewState.MAX_SBIN))
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        applySpectrumBin(Integer.parseInt(input.getText().toString().trim()));
                    } catch (NumberFormatException ignored) {
                        // empty or invalid input: keep current binning
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void reduceChannelBin() {
        int orientation = getResources().getConfiguration().orientation;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int cbin = state.getCbin(orientation);
        if (state.fitChannels) {
            applyChannelBin(cbin);
            return;
        }
        if (SpectrogramUIViewState.canDecreaseCbin(cbin)) {
            state.setCbin(orientation, SpectrogramUIViewState.previousCbin(cbin), sharedPreferences);
            updateControlPanel();
            updateSpectrogram(false);
        }
    }

    private void increaseChannelBin() {
        int orientation = getResources().getConfiguration().orientation;
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int cbin = state.getCbin(orientation);
        if (state.fitChannels) return;
        if (SpectrogramUIViewState.canIncreaseCbin(cbin)) {
            state.setCbin(orientation, SpectrogramUIViewState.nextCbin(cbin), sharedPreferences);
            updateControlPanel();
            updateSpectrogram(false);
        }
    }
}
