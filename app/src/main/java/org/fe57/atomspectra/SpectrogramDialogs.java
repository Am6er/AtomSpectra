package org.fe57.atomspectra;

import android.app.Dialog;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;

/** One transient form above the screen, search or comparison. Only data crosses rotation. */
final class SpectrogramDialogs {
    interface Reopen { void show(AtomSpectraSpectrogram screen); }

    static final class State {
        final Object underlying;
        final SpectrogramArchive archive;
        final Reopen reopen;
        final Object[] values;

        State(Object underlying, SpectrogramDialogs form) {
            this.underlying = underlying;
            archive = form.archive;
            reopen = form.reopen;
            values = new Object[form.fields.length];
            for (int i = 0; i < values.length; i++) {
                View field = form.fields[i];
                if (field instanceof EditText) values[i] = ((EditText) field).getText().toString();
                if (field instanceof CompoundButton) values[i] = ((CompoundButton) field).isChecked();
            }
        }

        void restore(AtomSpectraSpectrogram screen) {
            if (archive != AtomSpectraSpectrogramData.instance.archive()) return;
            reopen.show(screen);
            View[] fields = screen.dialogs.fields;
            if (fields == null || fields.length != values.length) return;
            for (int i = 0; i < values.length; i++) {
                if (fields[i] instanceof EditText && values[i] instanceof String)
                    ((EditText) fields[i]).setText((String) values[i]);
                if (fields[i] instanceof CompoundButton && values[i] instanceof Boolean)
                    ((CompoundButton) fields[i]).setChecked((Boolean) values[i]);
            }
        }
    }

    private Dialog current;
    private SpectrogramArchive archive;
    private Reopen reopen;
    private View[] fields;

    // Pass unbound method references or lambdas capturing only immutable arguments.
    void track(Dialog dialog, Reopen action, View... inputs) {
        if (current != null && current != dialog && current.isShowing()) current.dismiss();
        current = dialog;
        archive = AtomSpectraSpectrogramData.instance.archive();
        reopen = action;
        fields = inputs;
        dialog.setOnDismissListener(d -> {
            if (current == d) {
                current = null;
                fields = null;
                reopen = null;
                archive = null;
            }
        });
    }

    Object retain(Object underlying) {
        return current != null && current.isShowing() && reopen != null
                ? new State(underlying, this) : underlying;
    }

    void close() {
        if (current != null) current.dismiss();
    }
}
