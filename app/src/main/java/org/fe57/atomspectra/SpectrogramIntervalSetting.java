package org.fe57.atomspectra;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;

final class SpectrogramIntervalSetting {
    private static final String KEY = Constants.CONFIG.CONF_SPG_DELTA_DURATION;

    // Older versions interpreted a missing key as Off. Preserve that on an existing profile.
    static void initialize(SharedPreferences preferences) {
        if (preferences.contains(KEY)) return;
        int initial = preferences.getAll().isEmpty() ? Constants.SPG_INTERVAL_DEFAULT : 0;
        preferences.edit().putInt(KEY, initial).apply();
    }

    static int read(SharedPreferences preferences) {
        return preferences.getInt(KEY, Constants.SPG_INTERVAL_DEFAULT);
    }

    static String label(Activity activity, int seconds, boolean active) {
        return seconds <= 0 ? activity.getString(R.string.delta_off)
                : activity.getString(active ? R.string.delta_active : R.string.delta_idle, seconds);
    }

    static AlertDialog choose(Activity activity, Runnable changed) {
        SharedPreferences prefs = PrefHelper.getASSharedPreferences(activity);
        int step = Constants.SPG_DELTA_DURATION_MIN;
        String[] options = new String[1 + Constants.SPG_DELTA_DURATION_MAX / step];
        options[0] = activity.getString(R.string.delta_off);
        for (int i = 1; i < options.length; i++) options[i] = activity.getString(R.string.delta_sec, i * step);
        int value = read(prefs);
        AlertDialog chooser = new AlertDialog.Builder(activity).setTitle(R.string.delta_title)
                .setSingleChoiceItems(options, value % step == 0 ? value / step : -1, (dialog, index) -> {
                    dialog.dismiss();
                    prefs.edit().putInt(KEY, index * step).apply();
                    AtomSpectraLog.action(activity, LogTag.SPECTROGRAM_ACT, "Recording interval " + index * step);
                    changed.run();
                }).setNegativeButton(android.R.string.cancel, null).show();
        if (value <= 2 * step) chooser.getListView().setSelection(0);
        return chooser;
    }
}
