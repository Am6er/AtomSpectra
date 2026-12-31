package org.fe57.atomspectra;

import android.app.Dialog;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioButton;

/** One transient form above the screen, search or comparison. Only data crosses rotation. */
final class SpectrogramDialogs {
    interface Reopen { void show(AtomSpectraSpectrogram screen); }

    // Request a numeric keyboard without installing DigitsKeyListener. Its filtering can
    // silently turn pasted "1,25" into "125" or "-2" into "2" before validation.
    static void numberInput(EditText field, int type) {
        field.setSingleLine();
        field.setRawInputType(type);
        if (field.hasFocus()) {
            android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
                    field.getContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.restartInput(field);
        }
    }

    static java.math.BigDecimal number(EditText field) {
        String text = field.getText().toString().trim().replace(',', '.').replace('\u066b', '.');
        return new java.math.BigDecimal(text);
    }

    static double decimal(EditText field) {
        java.math.BigDecimal exact = number(field);
        double value = exact.doubleValue();
        if (Double.isInfinite(value) || value == 0 && exact.signum() != 0) throw new NumberFormatException();
        return value;
    }

    static String editableNumber(double value) {
        // A rounded boundary can include a different channel when the dialog is confirmed unchanged.
        return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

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
            // A new page of the same archive may no longer support the selected units.
            // Keep the new form's defaults instead of restoring keV as channel numbers.
            for (int i = 0; i < fields.length; i++) {
                if (fields[i] instanceof RadioButton && !fields[i].isEnabled()
                        && Boolean.TRUE.equals(values[i])) return;
            }
            for (int i = 0; i < values.length; i++) {
                if (fields[i] instanceof EditText && values[i] instanceof String)
                    ((EditText) fields[i]).setText((String) values[i]);
                if (fields[i] instanceof CompoundButton && values[i] instanceof Boolean)
                    ((CompoundButton) fields[i]).setChecked((Boolean) values[i]);
            }
        }
    }

    // A competing export may postpone restoration through more than one rotation.
    State pending;
    private Dialog current;
    private SpectrogramArchive archive;
    private Reopen reopen;
    private View[] fields;

    // Pass unbound method references or lambdas capturing only immutable arguments.
    void track(Dialog dialog, Reopen action, View... inputs) {
        // Opening another form supersedes an older draft, even if cancellation
        // of a competing export has not yet reached the UI.
        pending = null;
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
