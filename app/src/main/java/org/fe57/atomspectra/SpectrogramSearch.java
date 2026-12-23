package org.fe57.atomspectra;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.LinearLayout.LayoutParams;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The visible positions can change on each keystroke. Keep selection against the source list. */
final class SpectrogramSearch {
    final LinearLayout view;
    interface Listener {
        void query(String text);
        boolean checked(int index);
        void choose(int index, boolean checked);
    }

    private final List<Integer> positions = new ArrayList<>();
    private final ArrayAdapter<String> adapter;
    private final ListView list;
    private final List<String> labels;
    private final Listener listener;
    private final boolean parent;

    SpectrogramSearch(Activity a, List<String> labels, boolean multi, boolean parent,
                      String initial, Listener listener) {
        view = new LinearLayout(a);
        this.labels = labels;
        this.listener = listener;
        this.parent = parent;
        view.setOrientation(LinearLayout.VERTICAL);
        view.setFocusableInTouchMode(true);
        int inset = (int) (16 * view.getResources().getDisplayMetrics().density);
        EditText search = new EditText(a);
        search.setSingleLine();
        search.setHint(R.string.spg_search);
        search.setText(initial);
        search.setSelection(initial.length());
        LayoutParams field = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        field.setMargins(inset, 0, inset, 0);
        view.addView(search, field);
        list = new ListView(a);
        if (multi) list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        adapter = new ArrayAdapter<>(a, multi ? android.R.layout.simple_list_item_multiple_choice
                : android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((v, item, position, id) ->
                listener.choose(positions.get(position), list.isItemChecked(position)));
        view.addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1));
        TextView empty = new TextView(a);
        empty.setPadding(inset, inset, inset, inset);
        empty.setText(R.string.spg_no_matches);
        view.addView(empty);
        list.setEmptyView(empty);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { filter(s.toString()); }
        });
        filter(initial);
    }

    private void filter(String text) {
        listener.query(text);
        String needle = text.trim().toLowerCase(Locale.ROOT);
        positions.clear();
        list.clearChoices();
        adapter.setNotifyOnChange(false);
        adapter.clear();
        for (int i = 0; i < labels.size(); i++) {
            String name = labels.get(i);
            if ((parent && i == 0) || name.toLowerCase(Locale.ROOT).contains(needle)) {
                positions.add(i);
                adapter.add(name);
            }
        }
        adapter.notifyDataSetChanged();
        for (int i = 0; i < positions.size(); i++)
            if (listener.checked(positions.get(i))) list.setItemChecked(i, true);
        list.setSelection(0);
    }
}
