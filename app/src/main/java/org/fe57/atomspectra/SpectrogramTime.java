package org.fe57.atomspectra;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SpectrogramTime {
    private static final Pattern CLOCK = Pattern.compile(
            "(\\d{1,2}):(\\d{2})(?::(\\d{2})(?:[.,](\\d{1,3}))?)?");

    static long parse(long day, String text) {
        Matcher m = CLOCK.matcher(text.trim());
        if (!m.matches()) throw new IllegalArgumentException();
        Calendar value = Calendar.getInstance();
        value.setTimeInMillis(day);
        value.setLenient(false);
        value.set(Calendar.HOUR_OF_DAY, Integer.parseInt(m.group(1)));
        value.set(Calendar.MINUTE, Integer.parseInt(m.group(2)));
        value.set(Calendar.SECOND, m.group(3) == null ? 0 : Integer.parseInt(m.group(3)));
        value.set(Calendar.MILLISECOND, m.group(4) == null ? 0
                : Integer.parseInt((m.group(4) + "00").substring(0, 3)));
        return value.getTimeInMillis();
    }

    static String clock(long millis) {
        return new SimpleDateFormat(millis % 1000 != 0 ? "HH:mm:ss.SSS"
                : millis % 60000 != 0 ? "HH:mm:ss" : "HH:mm", Locale.US).format(new Date(millis));
    }

    static String length(long millis) {
        return String.format(Locale.US, "%02d:%02d:%02d", millis / 3600000, millis / 60000 % 60,
                millis / 1000 % 60) + (millis % 1000 == 0 ? ""
                : String.format(Locale.US, ".%03d", millis % 1000));
    }
}
