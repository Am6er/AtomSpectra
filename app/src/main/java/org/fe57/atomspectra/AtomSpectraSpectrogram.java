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
import android.graphics.Color;
import android.os.Build;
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
import android.widget.ImageButton;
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
        sharedPreferences = PrefHelper.getASSharedPreferences(this);
        SpectrogramUIViewState.instance.loadFromPreferences(sharedPreferences);

        // action bar
        ActionBar bar = getActionBar();
        if (bar != null) {
            bar.setDisplayShowHomeEnabled(true);
            bar.setDisplayHomeAsUpEnabled(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // intents
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(Constants.ACTION.ACTION_CLOSE_SPECTROGRAM);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_UPDATED);
        intentFilter.addAction(Constants.ACTION.ACTION_UPDATE_MENU);
        intentFilter.addAction(Constants.ACTION.ACTION_SPECTROGRAM_EXPORT_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            registerReceiver(mDataUpdateReceiver, intentFilter, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mDataUpdateReceiver, intentFilter);
        }

        updateControlPanel();

        // gestures
        gestureDetector = new GestureDetector(this, this);
        gestureDetector.setOnDoubleTapListener(this);
        scaleGestureDetector = new ScaleGestureDetector(this, new ScaleListener());
        findViewById(R.id.viewSpectrogram).setOnTouchListener((v, event) -> {
            gestureDetector.onTouchEvent(event);
            scaleGestureDetector.onTouchEvent(event);

            return false;
        });

        // wire region handles + preview
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        if (spgView != null) {
            navigator = new SpectrogramNavigator(this, spgView, () -> {
                updateSpectrogram(false);
                updateMapMenu();
            });
            spgView.setOnSpectrogramStateChangedListener(new AtomSpectraSpectrogramView.OnSpectrogramStateChangedListener() {
                @Override public void onTimePan(int dy) {
                    navigator.pan(dy);
                }
                @Override public void onViewportChanged() {
                    navigator.viewportChanged();
                    SpectrogramChartsView charts=findViewById(R.id.viewSpectrogramCharts);
                    if(charts!=null) charts.postInvalidate();
                }
                @Override
                public void onRowSelectionChanged() {
                    syncRegionsToPreview();
                }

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
        charts.setVisibility(state.chartMask == 0 ? View.GONE : View.VISIBLE);
        // preview visibility
        AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
        if (preview != null) {
            preview.setVisibility(state.previewVisible ? View.VISIBLE : View.GONE);
            preview.setScale(state.scale);
        }
    }

    private void syncRegionsToPreview() {
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        AtomSpectraSpectrogramPreviewView preview = findViewById(R.id.viewSpectrogramPreview);
        if (spgView == null) {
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
        if (snapshot.source != null && (snapshot.outside(state.fgLeftBound) || snapshot.outside(state.fgRightBound)
                || (state.backgroundVisible && (snapshot.outside(state.bgLeftBound) || snapshot.outside(state.bgRightBound))))) {
            preview.setScale(state.scale);
            preview.setVisibleChannelRange(spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
            rangePreview.load(this, preview, snapshot.range(state.fgLeftBound, state.fgRightBound),
                    state.backgroundVisible ? snapshot.range(state.bgLeftBound, state.bgRightBound) : null);
            return;
        }
        rangePreview.cancel();
        Average bg = state.backgroundVisible && !state.bgLost
                ? snapshot.average(state.bgLeftBound.segmentIndex, state.bgLeftBound.rowIndex,
                        state.bgRightBound.segmentIndex, state.bgRightBound.rowIndex)
                : null;
        Average fg = state.fgLost ? null : snapshot.average(state.fgLeftBound.segmentIndex, state.fgLeftBound.rowIndex,
                state.fgRightBound.segmentIndex, state.fgRightBound.rowIndex);
        // Zero-duration rows do not determine the scale of a selection.
        Average scale = fg != null ? fg : bg;
        if (fg != null && bg != null && !snapshot.sameGrid(fg.segment, fg.row, bg.segment, bg.row))
            bg = null;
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
        preview.setVisibleChannelRange(spgView.getVisibleStartChannel(), spgView.getVisibleEndChannel());
    }

    @Override
    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
        AtomSpectraSpectrogramView plot=findViewById(R.id.viewSpectrogram);
        if (!plot.isTouchInContentArea(e.getX(), e.getY())) return false;
        AtomSpectraSpectrogramView.SelectionBound b=plot.rowAt(e.getY());
        AtomSpectraSpectrogramData.Snapshot snap=plot.getSnapshot();
        if(b==null || snap==null) return false;
        AtomSpectraSpectrogramData.SegmentData seg=snap.getSegments().get(b.segmentIndex);
        StringBuilder text=new StringBuilder();
        long time=seg.getTimestamps().get(b.rowIndex);
        if(time>0) text.append(java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(time)));
        text.append("\n").append(getString(R.string.spg_duration)).append(": ").append(seg.getDurations().get(b.rowIndex));
        RowTelemetry t=seg.getTelemetry(b.rowIndex);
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
        new AlertDialog.Builder(this).setTitle(R.string.spg_row).setMessage(text.toString())
            .setPositiveButton(android.R.string.ok,null).show();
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
        menu.findItem(R.id.action_spg_overview).setEnabled(available);
        menu.findItem(R.id.action_spectrogram_clear).setTitle(AtomSpectraService.isSpectrogramRecordingActive()
                ? R.string.spectrogram_clear : R.string.spg_close_view);
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.action_spg_range) { selectRows(); return true; }
        if (item.getItemId() == R.id.action_spg_follow) { navigator.follow(); return true; }
        if (item.getItemId() == R.id.action_spg_overview) {
            SpectrogramArchive archive = AtomSpectraSpectrogramData.instance.archive();
            if (archive != null && archive.total > 0) {
                overview = new SpectrogramOverviewDialog(this, archive, navigator);
                overview.show();
            }
            return true;
        }
        if (item.getItemId() == R.id.action_spg_charts) {
            chooseCharts(); return true;
        }
        if (item.getItemId() == android.R.id.home) {
            finish();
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
        if (newCbin == state.getCbin(orientation)) {
            return;
        }
        state.setCbin(orientation, newCbin, sharedPreferences);
        updateControlPanel();
        updateChannelBinMenu();
        updateSpectrogram(false);
    }

    private void buildChannelBinMenu() {
        MenuItem parent = optionsMenu.findItem(R.id.action_spectrogram_channel_bin);
        if (parent == null || parent.getSubMenu() == null) {
            return;
        }
        SubMenu subMenu = parent.getSubMenu();
        int order = 0;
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
        MenuItem item = optionsMenu.findItem(CBIN_MENU_ID_BASE + cbin);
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
        navigator.trim();
    }

    @Override
    protected void onStop() {
        super.onStop();
        isActive = false;
        navigator.cancel();
        rangePreview.cancel();
    }

    @Override
    protected void onResume() {
        super.onResume();

        checkSpectrumIsExporting();
    }

    @Override
    protected void onDestroy() {
        if (overview != null) overview.close();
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

    private void chooseCharts() {
        SpectrogramUIViewState st = SpectrogramUIViewState.instance;
        String[] labels = new String[SpectrogramChartsView.LABELS.length];
        boolean[] checked = new boolean[labels.length];
        for (int i=0;i<labels.length;i++) {
            labels[i]=getString(SpectrogramChartsView.LABELS[i]);
            checked[i]=(st.chartMask & (1<<i)) != 0;
        }
        final int[] mask={st.chartMask};
        new AlertDialog.Builder(this).setTitle(R.string.spg_charts)
            .setMultiChoiceItems(labels,checked,(dialog,which,on)->{
                if(on && Integer.bitCount(mask[0])>=4) {
                    ((AlertDialog)dialog).getListView().setItemChecked(which,false);
                    return;
                }
                if(on) mask[0]|=1<<which; else mask[0]&=~(1<<which);
            }).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(dialog,which)->{
                st.chartMask=mask[0];
                SpectrogramChartsView charts=findViewById(R.id.viewSpectrogramCharts);
                if ((st.chartMask & 1) == 0) charts.releasePage();
                charts.setVisibility(st.chartMask==0?View.GONE:View.VISIBLE);
                charts.invalidate();
                if((st.chartMask & 1)!=0) chooseBand();
            }).show();
    }

    private void chooseBand() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(inset, inset / 2, inset, 0);
        CheckBox energy = new CheckBox(this);
        energy.setText(R.string.spg_energy);
        SpectrogramBand band = state.band;
        energy.setChecked(band.energy);
        int channels = renderedSnapshot() == null ? 0 : renderedSnapshot().originalChannels();
        if (channels > 0) {
            android.widget.TextView units = new android.widget.TextView(this);
            units.setText(getString(R.string.spg_channel_range, channels - 1));
            box.addView(units);
        }
        box.addView(energy);
        EditText lo = new EditText(this), hi = new EditText(this);
        lo.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        hi.setInputType(lo.getInputType());
        java.text.NumberFormat numbers = java.text.NumberFormat.getNumberInstance();
        numbers.setGroupingUsed(false);
        numbers.setMaximumFractionDigits(12);
        lo.setText(numbers.format(band.low));
        hi.setText(numbers.format(!band.energy && channels > 0 ? Math.min(channels - 1, band.high) : band.high));
        box.addView(lo);
        box.addView(hi);
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(R.string.spg_band).setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                double a = Double.parseDouble(lo.getText().toString().replace(',', '.'));
                double b = Double.parseDouble(hi.getText().toString().replace(',', '.'));
                if (!Double.isFinite(a) || !Double.isFinite(b) || a > b) throw new NumberFormatException();
                if (!energy.isChecked() && (a < 0 || a != Math.rint(a) || b != Math.rint(b)
                        || (channels > 0 && b >= channels))) throw new NumberFormatException();
                if (a != band.low || b != band.high || energy.isChecked() != band.energy) {
                    state.band = new SpectrogramBand(energy.isChecked(), a, b);
                    findViewById(R.id.viewSpectrogramCharts).invalidate();
                }
                dlg.dismiss();
            } catch (NumberFormatException e) {
                hi.setError(getString(R.string.spg_invalid));
            }
        }));
        dlg.show();
    }

    private SpectrogramNavigator navigator;
    private final SpectrogramSelectionPreview rangePreview = new SpectrogramSelectionPreview();
    private SpectrogramOverviewDialog overview;

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level != TRIM_MEMORY_UI_HIDDEN && level >= TRIM_MEMORY_RUNNING_LOW) {
            SpectrogramMemory.trim();
            if (navigator != null && isActive) navigator.trim();
        }
    }

    @SuppressLint("SetTextI18n") // Editable row numbers must round-trip through Long.parseLong.
    private void selectRows() {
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
        background.setVisibility(state.backgroundVisible ? View.VISIBLE : View.GONE);
        first.setInputType(InputType.TYPE_CLASS_NUMBER);
        last.setInputType(InputType.TYPE_CLASS_NUMBER);
        form.addView(first);
        form.addView(last);
        form.addView(background);
        Runnable all = () -> {
            first.setText("1");
            last.setText(Long.toString(snapshot.totalRows()));
        };
        Runnable fill = () -> {
            boolean bg = background.isChecked();
            if (bg ? state.bgSelected : state.fgSelected) {
                first.setText(Long.toString(1 + snapshot.globalRow(bg ? state.bgLeftBound : state.fgLeftBound)));
                last.setText(Long.toString(1 + snapshot.globalRow(bg ? state.bgRightBound : state.fgRightBound)));
            } else all.run();
        };
        background.setOnCheckedChangeListener((v, checked) -> fill.run());
        fill.run();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.spg_range)
                .setMessage(getString(R.string.spg_range_limits, snapshot.totalRows())).setView(form)
                .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.spg_select_all, null).show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> all.run());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long lo = Long.parseLong(first.getText().toString()) - 1;
                long hi = Long.parseLong(last.getText().toString()) - 1;
                AtomSpectraSpectrogramData.Snapshot current = renderedSnapshot();
                if (current == null || current.source != snapshot.source || lo < 0 || hi < 0
                        || Math.max(lo, hi) >= snapshot.totalRows()) throw new NumberFormatException();
                state.selectRegion(background.isChecked());
                if (background.isChecked()) {
                    state.bgLeftBound = current.project(lo);
                    state.bgRightBound = current.project(hi);
                } else {
                    state.fgLeftBound = current.project(lo);
                    state.fgRightBound = current.project(hi);
                }
                dialog.dismiss();
                updateSpectrogram(false);
            } catch (NumberFormatException e) {
                last.setError(getString(R.string.spg_bad_range));
            }
        });
    }

    private void updateSpectrogram(boolean scrollToBottom) {
        if (isActive) {
            SpectrogramUIViewState state = SpectrogramUIViewState.instance;
            String recording = AtomSpectraSpectrogramData.instance.getRecordingId();
            if (!Objects.equals(recording, state.recordingId)) state.onNewRecording(recording);
            AtomSpectraSpectrogramData.Snapshot snapshot = AtomSpectraSpectrogramData.instance.takeSnapshot();
            navigator.bind(snapshot);
            if (!snapshot.canBinRows(state.sbin)) {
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
                spgView.renderSpectrogram(snapshot, state, scrollToBottom);
                SpectrogramChartsView charts = findViewById(R.id.viewSpectrogramCharts);
                if (charts != null) {
                    if (snapshot.rowCount() == 0) charts.releasePage();
                    charts.invalidate();
                }
                navigator.viewportChanged();
            }
            updateExportButton();

            syncRegionsToPreview();
        }
    }

    private void updateControlPanel() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        int sbin = state.sbin;
        int cbin = state.getCbin(getResources().getConfiguration().orientation);

        ImageButton btnSpectrumBinInc = findViewById(R.id.buttonSpectrumBinInc);
        if (btnSpectrumBinInc != null) {
            btnSpectrumBinInc.setEnabled(sbin < SpectrogramUIViewState.MAX_SBIN);
        }

        ImageButton btnSpectrumBinDec = findViewById(R.id.buttonSpectrumBinDec);
        if (btnSpectrumBinDec != null) {
            btnSpectrumBinDec.setEnabled(sbin > 1);
        }

        ImageButton btnChannelBinInc = findViewById(R.id.buttonChannelBinInc);
        if (btnChannelBinInc != null) {
            btnChannelBinInc.setEnabled(SpectrogramUIViewState.canIncreaseCbin(cbin));
        }

        ImageButton btnChannelBinDec = findViewById(R.id.buttonChannelBinDec);
        if (btnChannelBinDec != null) {
            btnChannelBinDec.setEnabled(SpectrogramUIViewState.canDecreaseCbin(cbin));
        }

        ImageButton toggleBtn = findViewById(R.id.buttonPreviewToggle);
        if (toggleBtn != null) {
            toggleBtn.setImageResource(state.previewVisible
                    ? R.drawable.ic_spg_spectrum_preview_close
                    : R.drawable.ic_spg_spectrum_preview_show);
        }

        updateExportButton();
    }

    // export works on the rendered snapshot, so its availability is decided by it too
    private void updateExportButton() {
        ImageButton exportButton = findViewById(R.id.buttonExportSpectrum);
        if (exportButton != null) {
            boolean filenameIsSet = AtomSpectraSpectrogramData.instance.getSpectrogramFileName() != null;
            AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
            boolean rowsAvailable = snapshot != null && snapshot.rowCount() > 0;
            exportButton.setEnabled(!isExportingSpectrum && filenameIsSet && rowsAvailable);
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
        AtomSpectraSpectrogramView spgView = findViewById(R.id.viewSpectrogram);
        if (spgView != null && !spgView.isTouchInContentArea(e.getX(), e.getY())) {
            return;
        }
        switch (SpectrogramUIViewState.instance.palette) {
            case AtomSpectraSpectrogramView.PALETTE_IRON:
                applyPalette(AtomSpectraSpectrogramView.PALETTE_LIME);
                break;
            case AtomSpectraSpectrogramView.PALETTE_LIME:
                applyPalette(AtomSpectraSpectrogramView.PALETTE_YELLOW);
                break;
            case AtomSpectraSpectrogramView.PALETTE_YELLOW:
                applyPalette(AtomSpectraSpectrogramView.PALETTE_GLOW);
                break;
            case AtomSpectraSpectrogramView.PALETTE_GLOW:
                applyPalette(AtomSpectraSpectrogramView.PALETTE_GRAY);
                break;
            case AtomSpectraSpectrogramView.PALETTE_GRAY:
            default:
                applyPalette(AtomSpectraSpectrogramView.PALETTE_IRON);
                break;
        }
    }

    @Override
    public boolean onFling(@Nullable MotionEvent e1, @NonNull MotionEvent e2, float velocityX, float velocityY) {
        return false;
    }

    public void onClick_spectrumBinInc(View v) {
        increaseSpectrumBin();
    }

    public void onClick_spectrumBinDec(View v) {
        reduceSpectrumBin();
    }

    public void onClick_channelBinInc(View v) {
        increaseChannelBin();
    }

    public void onClick_channelBinDec(View v) {
        reduceChannelBin();
    }

    public void onClick_previewToggle(View v) {
        boolean next = !SpectrogramUIViewState.instance.previewVisible;
        SpectrogramUIViewState.instance.setPreviewVisible(next, sharedPreferences);
        AtomSpectraSpectrogramPreviewView pv = findViewById(R.id.viewSpectrogramPreview);
        if (pv != null) {
            pv.setVisibility(next ? View.VISIBLE : View.GONE);
        }
        ((ImageButton) v).setImageResource(next
                ? R.drawable.ic_spg_spectrum_preview_close
                : R.drawable.ic_spg_spectrum_preview_show);
        updateSpectrogram(false);
    }

    public void onClick_exportSpectrum(View v) {
        exportSpectrogramSelection();
    }

    public float pxToDp(float px) {
        DisplayMetrics displayMetrics = getResources().getDisplayMetrics();
        return px / displayMetrics.density;
    }

    private void exportSpectrogramSelection() {
        if (isExportingSpectrum) {
            String message = "ERROR: exportSpectrogramSelection called while spectrum is already exporting.";
            ToastHelper.showErrorAndLog(this, LogTag.SPECTROGRAM_ACT, message);
            return;
        }

        showSpectrumExportNameDialog();
    }

    private void showSpectrumExportNameDialog() {
        String basePrefix = "";
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        if (snapshot != null && snapshot.source != null && snapshot.source.failure != null) {
            ToastHelper.showToastOnly(this, getString(R.string.spectrogram_load_error, snapshot.source.failure.getMessage()));
            return;
        }
        if (snapshot != null && !snapshot.firstSuffix().isEmpty()) {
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
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (state.fgLost && (!state.backgroundVisible || state.bgLost)) {
            ToastHelper.showToastOnly(this, getString(R.string.spg_selection_outside));
            return;
        }
        fgCheckBox.setChecked(!state.fgLost);
        fgCheckBox.setEnabled(!state.fgLost);

        final EditText fgNameInput = new EditText(this);
        fgNameInput.setEnabled(!state.fgLost);
        fgNameInput.setHint(R.string.spectrogram_spectrum_export_fg_name_hint);
        fgNameInput.setText(basePrefix + getString(R.string.spectrogram_spectrum_export_fg_name_default));
        fgNameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        fgNameInput.setFilters(new InputFilter[]{filenameFilter});

        LinearLayout fgRow = new LinearLayout(this);
        fgRow.setOrientation(LinearLayout.HORIZONTAL);
        fgRow.addView(fgCheckBox);
        fgRow.addView(fgNameInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        container.addView(fgRow);

        final boolean backgroundVisible = state.backgroundVisible && !state.bgLost;
        final CheckBox bgCheckBox = new CheckBox(this);
        bgCheckBox.setChecked(backgroundVisible);
        bgCheckBox.setEnabled(backgroundVisible);

        final EditText bgNameInput = new EditText(this);
        bgNameInput.setHint(R.string.spectrogram_spectrum_export_bg_name_hint);
        bgNameInput.setText(basePrefix + getString(R.string.spectrogram_spectrum_export_bg_name_default));
        bgNameInput.setTextColor(Color.GREEN);
        bgNameInput.setInputType(InputType.TYPE_CLASS_TEXT);
        bgNameInput.setFilters(new InputFilter[]{filenameFilter});
        bgNameInput.setEnabled(backgroundVisible);

        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        bgRow.addView(bgCheckBox);
        bgRow.addView(bgNameInput, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        container.addView(bgRow);
        CheckBox combined = new CheckBox(this);
        combined.setText(R.string.spg_combined);
        combined.setVisibility(backgroundVisible && !state.fgLost ? View.VISIBLE : View.GONE);
        container.addView(combined);

        new AlertDialog.Builder(this)
                .setTitle(R.string.spectrogram_spectrum_export_dialog_title)
                .setMessage(getString(R.string.spectrogram_spectrum_export_dialog_message))
                .setView(container)
                .setPositiveButton(R.string.dialog_continue_button, (dialog, whichButton) -> {
                    boolean exportFg = fgCheckBox.isChecked();
                    boolean exportBg = bgCheckBox.isChecked();
                    if ((exportFg && state.fgLost) || (exportBg && state.bgLost)) {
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

                    // capture the selection together with the snapshot it refers to; data and
                    // selection keep changing on the main thread while the export runs
                    AtomSpectraSpectrogramData.Snapshot exportSnapshot = renderedSnapshot();
                    SpectrogramUIViewState exportState = SpectrogramUIViewState.instance;
                    AtomSpectraSpectrogramView.SelectionBound bgLeft = exportState.bgLeftBound;
                    AtomSpectraSpectrogramView.SelectionBound bgRight = exportState.bgRightBound;
                    AtomSpectraSpectrogramView.SelectionBound fgLeft = exportState.fgLeftBound;
                    AtomSpectraSpectrogramView.SelectionBound fgRight = exportState.fgRightBound;
                    // data may have been cleared while the dialog was open
                    if (exportSnapshot == null || bgLeft == null || bgRight == null || fgLeft == null || fgRight == null) {
                        return;
                    }

                    if (exportSnapshot.source != null && exportSnapshot.source.failure != null) {
                        ToastHelper.showToastOnly(this, getString(R.string.spectrogram_load_error,
                                exportSnapshot.source.failure.getMessage()));
                        return;
                    }
                    List<AtomSpectraSpectrogramData.SegmentExportRange> foreground = exportSnapshot.freeze(fgLeft, fgRight);
                    List<AtomSpectraSpectrogramData.SegmentExportRange> baseline = exportSnapshot.freeze(bgLeft, bgRight);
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
                            SpectrogramArchive source = exportSnapshot.source;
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
                })
                .setNegativeButton(R.string.dialog_cancel_button, (dialog, whichButton) -> {
                })
                .show();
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
                getString(R.string.spectrogram_spectrum_export_save_success, path));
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
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (state.sbin > 1) {
            applySpectrumBin(state.sbin / 2);
        }
    }

    private void increaseSpectrumBin() {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        if (state.sbin < SpectrogramUIViewState.MAX_SBIN) {
            applySpectrumBin(state.sbin * 2);
        }
    }

    private void applySpectrumBin(int value) {
        SpectrogramUIViewState state = SpectrogramUIViewState.instance;
        AtomSpectraSpectrogramData.Snapshot snapshot = renderedSnapshot();
        if (snapshot != null && !snapshot.canBinRows(Math.min(value, SpectrogramUIViewState.MAX_SBIN))) {
            ToastHelper.showToastOnly(this, getString(R.string.spg_incompatible_bin));
            return;
        }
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
        if (SpectrogramUIViewState.canIncreaseCbin(cbin)) {
            state.setCbin(orientation, SpectrogramUIViewState.nextCbin(cbin), sharedPreferences);
            updateControlPanel();
            updateSpectrogram(false);
        }
    }
}
