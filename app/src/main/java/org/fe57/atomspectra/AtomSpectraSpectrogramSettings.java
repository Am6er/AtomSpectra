package org.fe57.atomspectra;

import android.app.ActionBar;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;

/**
 * Spectrogram recording configuration screen: daily file rollover and the delta duration.
 * <p>
 * TODO: describe these preferences with a SettingsSchema (SOFTWARE scope) and render them with the rows of AtomSpectraDeviceSettings
 */
public class AtomSpectraSpectrogramSettings extends Activity {

    private SharedPreferences sp;
    private boolean active = false;
    private final SharedPreferences.OnSharedPreferenceChangeListener logPreferenceChange = (preferences, key) -> {
        if (!active || key == null) return;
        Object value = preferences.getAll().get(key);
        // strings may hold device names/identities, URLs or paths: log their key only
        boolean plain = value instanceof Boolean || value instanceof Number;
        AtomSpectraLog.action(this, LogTag.SETTINGS_ACT, "Preference changed: " + key + (plain ? " = " + value : ""));
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        String lang = PrefHelper.getLocale(newBase);
        super.attachBaseContext(LocaleContextWrapper.wrap(newBase, lang));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_atom_spectra_spectrogram_settings);
        ActionBar bar = getActionBar();
        if (bar != null) {
            bar.setDisplayOptions(ActionBar.DISPLAY_SHOW_CUSTOM);
            bar.setCustomView(R.layout.spectrogram_settings_bar);
            bar.getCustomView().findViewById(R.id.spgSettingsUp).setOnClickListener(v -> finish());
        }

        sp = PrefHelper.getASSharedPreferences(this);

        android.widget.EditText name = findViewById(R.id.spgRecordingName);
        name.setText(sp.getString(SpectrogramName.PREFERENCE, ""));
        setupSpgRecordingLocation();
        String[] profiles = getResources().getStringArray(R.array.spg_memory_profiles);
        android.widget.Button memory = findViewById(R.id.spgMemory);
        Runnable label = () -> memory.setText(getString(R.string.spg_memory,
                profiles[Math.max(0, Math.min(2, sp.getInt(SpectrogramMemory.KEY, 0)))]));
        label.run();
        memory.setOnClickListener(v -> new android.app.AlertDialog.Builder(this).setTitle(R.string.spg_memory_title)
                .setSingleChoiceItems(profiles, sp.getInt(SpectrogramMemory.KEY, 0), (d, which) -> {
                    sp.edit().putInt(SpectrogramMemory.KEY, which).apply();
                    SpectrogramMemory.reset();
                    SpectrogramMemory.configure(this);
                    label.run();
                    d.dismiss();
                }).show());
        findViewById(R.id.spgRemoveCache).setOnClickListener(v -> {
            v.setEnabled(false);
            new Thread(() -> {
                SpectrogramOverview.clear(getApplicationContext());
                boolean cleared = SpectrogramMetadataCache.clear(getApplicationContext());
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    v.setEnabled(true);
                    ToastHelper.showToastOnly(this, getString(cleared ? R.string.spg_cache_removed : R.string.spg_cache_error));
                });
            }, "Spectrogram-CacheClear").start();
        });
        CheckBox sync = findViewById(R.id.spgEarlySync);
        CheckBox hideLast = findViewById(R.id.spgHideLast);
        hideLast.setChecked(sp.getBoolean(SpectrogramUIViewState.HIDE_LAST, true));
        hideLast.setOnCheckedChangeListener((v, checked) ->
                sp.edit().putBoolean(SpectrogramUIViewState.HIDE_LAST, checked).apply());
        sync.setChecked(sp.getBoolean(SpectrogramRecorder.EARLY_SYNC, false));
        sync.setOnCheckedChangeListener((v, checked) -> sp.edit().putBoolean(SpectrogramRecorder.EARLY_SYNC, checked).apply());
        findViewById(R.id.spgDeltaDurationText).setOnClickListener(v ->
                SpectrogramIntervalSetting.choose(this, this::updateSpgDeltaDurationText));
        setupSpgMidnightResetCheckbox();
        updateSpgDeltaDurationText();

        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(Constants.ACTION.ACTION_CLOSE_SPECTROGRAM);
        intentFilter.addAction(Constants.ACTION.ACTION_UPDATE_MENU);
        androidx.core.content.ContextCompat.registerReceiver(this, mCloseReceiver, intentFilter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onStart() {
        super.onStart();
        sp.registerOnSharedPreferenceChangeListener(logPreferenceChange);
        refreshPublications();
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
    }

    @Override
    protected void onPause() {
        TextView name = findViewById(R.id.spgRecordingName);
        sp.edit().putString(SpectrogramName.PREFERENCE, name.getText().toString().trim()).apply();
        super.onPause();
        active = false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        sp.unregisterOnSharedPreferenceChangeListener(logPreferenceChange);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        unregisterReceiver(mCloseReceiver);
    }

    private final BroadcastReceiver mCloseReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Constants.ACTION.ACTION_CLOSE_SPECTROGRAM.equals(intent.getAction())) {
                finish();
            } else if (Constants.ACTION.ACTION_UPDATE_MENU.equals(intent.getAction())) {
                refreshPublications();
            }
        }
    };

    private void setupSpgRecordingLocation() {
        TextView location = findViewById(R.id.spgRecordLocation);
        String folder = sp.getString(Constants.CONFIG.CONF_DIRECTORY_SELECTED, null);
        String missing = getString(R.string.error_working_dir_not_set);
        location.setText(getString(R.string.spg_record_location, missing));
        if (folder != null) {
            android.net.Uri uri = android.net.Uri.parse(folder);
            java.io.File local = SpectrogramStorage.localDirectory(folder);
            if (local != null) {
                location.setText(getString(R.string.spg_record_location, local.getPath()));
            } else if ("content".equals(uri.getScheme())) {
                new Thread(() -> {
                    try {
                        androidx.documentfile.provider.DocumentFile dir =
                                androidx.documentfile.provider.DocumentFile.fromTreeUri(getApplicationContext(), uri);
                        String name = dir == null ? null : dir.getName();
                        if (name != null && !name.isEmpty()) runOnUiThread(() -> {
                            if (!isDestroyed() && !isFinishing())
                                location.setText(getString(R.string.spg_record_location, name));
                        });
                    } catch (IllegalArgumentException | SecurityException ignored) {
                        // A revoked tree cannot supply a display name.
                    }
                }, "Spectrogram-FolderName").start();
            }
        }
        android.widget.Button retry = findViewById(R.id.spgRetryPublish);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(v -> {
            retry.setEnabled(false);
            SpectrogramStorage.retry(this);
        });
    }

    private void refreshPublications() {
        SpectrogramStorage.checkPending(this, () -> {
            boolean available = SpectrogramStorage.hasPending(this);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                View retry = findViewById(R.id.spgRetryPublish);
                retry.setEnabled(!SpectrogramStorage.retrying());
                if (retry.isEnabled()) retry.setVisibility(available ? View.VISIBLE : View.GONE);
            });
        });
    }

    // midnight reset
    private void setupSpgMidnightResetCheckbox() {
        CheckBox checkSpgMidnightReset = findViewById(R.id.spgMidnightReset);
        checkSpgMidnightReset.setChecked(sp.getBoolean(Constants.CONFIG.CONF_SPG_MIDNIGHT_RESET, Constants.SPG_MIDNIGHT_RESET_DEFAULT));
        checkSpgMidnightReset.setOnClickListener(v -> {
            saveBooleanPref(checkSpgMidnightReset.isChecked(), Constants.CONFIG.CONF_SPG_MIDNIGHT_RESET);
        });
    }

    // save delta every n sec
    private void updateSpgDeltaDurationText() {
        TextView spgDeltaDurationText = findViewById(R.id.spgDeltaDurationText);
        int value = SpectrogramIntervalSetting.read(sp);
        if (value > 0) {
            spgDeltaDurationText.setText(getString(R.string.settings_spg_delta_duration, value));
        } else {
            spgDeltaDurationText.setText(getString(R.string.settings_spg_save_delta_off));
        }
    }

    public void onClick_spgDeltaDuration_minus(View v) {
        int val = SpectrogramIntervalSetting.read(sp);
        if (val > Constants.SPG_DELTA_DURATION_MIN) {
            val -= Constants.SPG_DELTA_DURATION_MIN;
        } else {
            val = 0;
        }

        saveSpgDeltaDuration(val);
    }

    public void onClick_spgDeltaDuration_plus(View v) {
        int val = SpectrogramIntervalSetting.read(sp);
        if (val <= (Constants.SPG_DELTA_DURATION_MAX - Constants.SPG_DELTA_DURATION_MIN)) {
            val += Constants.SPG_DELTA_DURATION_MIN;
        } else {
            val = Constants.SPG_DELTA_DURATION_MAX;
        }

        saveSpgDeltaDuration(val);
    }

    private void saveSpgDeltaDuration(int val) {
        saveIntPref(val, Constants.CONFIG.CONF_SPG_DELTA_DURATION);
        updateSpgDeltaDurationText();
    }

    private void saveBooleanPref(boolean value, String setting) {
        SharedPreferences.Editor prefEditor = sp.edit();
        prefEditor.putBoolean(setting, value);
        prefEditor.apply();
    }

    private void saveIntPref(int value, String setting) {
        SharedPreferences.Editor prefEditor = sp.edit();
        prefEditor.putInt(setting, value);
        prefEditor.apply();
    }
}
