package org.fe57.atomspectra;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** File names use local wall time. Preserve a valid source stamp verbatim across time zones. */
final class SpectrogramName {
    static final String PREFERENCE = "spg_recording_name";
    private static final String FORMAT = "yyyy-MM-dd_HH-mm-ss";
    private static final String STAMP = "\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}";
    private static final Pattern OLD = Pattern.compile(
            "^(?:Spectrogram|Converted|Recovered)-(" + STAMP + ")-[a-fA-F0-9]{8}$");
    private static final Pattern DATED = Pattern.compile(
            "^(?:(.*)-)?(" + STAMP + ")(-auto)?( \\(\\d+\\))?$");
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cntrl}\\\\/:*?\"<>|\\uFFFE\\uFFFF]+");
    final String title, type;
    final long time;
    final boolean dated;
    private final String stamp;

    private SpectrogramName(String title, String type, long time, String stamp) {
        this.title = title;
        this.type = type;
        this.time = time;
        this.stamp = stamp;
        dated = stamp != null;
    }

    static SpectrogramName parse(String raw, long modifiedMillis) {
        int dot = raw.lastIndexOf('.');
        String type = dot < 0 ? "" : raw.substring(dot + 1).toUpperCase(Locale.ROOT);
        String stem = dot < 0 ? raw : raw.substring(0, dot);
        if ("TXT".equals(type) && stem.startsWith("Spectrogram-"))
            stem = stem.substring("Spectrogram-".length());
        Matcher old = OLD.matcher(stem);
        boolean legacy = "ASWF".equals(type) && old.matches();
        Matcher match = DATED.matcher(legacy ? old.group(1) : stem);
        if (match.matches()) {
            String stamp = match.group(2);
            SimpleDateFormat parser = new SimpleDateFormat(FORMAT, Locale.US);
            parser.setLenient(false);
            try {
                long millis = parser.parse(stamp).getTime();
                String title = match.group(1) == null ? "" : match.group(1);
                if (match.group(3) != null) title += title.isEmpty() ? "auto" : "-auto";
                if (match.group(4) != null) title += match.group(4);
                return new SpectrogramName(title, type, millis, stamp);
            } catch (ParseException ignored) { /* Not a valid calendar date. */ }
        }
        return new SpectrogramName(stem, type, Math.max(0, modifiedMillis), null);
    }

    String displayDate() {
        return time == 0 && !dated ? "" :
                new SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", Locale.US).format(new Date(time));
    }

    static String title(String configured, String suffix, String device) {
        String result = clean(configured);
        if (result.isEmpty()) {
            result = clean(suffix);
            if ("Spectrum".equalsIgnoreCase(result) || "Спектр".equalsIgnoreCase(result)) result = "";
        }
        if (result.isEmpty()) result = clean(device);
        return result.isEmpty() ? "Atom Spectra" : result;
    }

    // FORMAT 3 stores the baseline timestamp on line 3 and the original suffix on line 7.
    // Limit discovery work even for unrelated .txt documents with very long lines.
    SpectrogramName readHeader(InputStream input) throws IOException {
        InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8);
        char[] chars = new char[8192];
        int size = 0, lines = 0;
        while (size < chars.length && lines < 7) {
            int n = reader.read(chars, size, chars.length - size);
            if (n <= 0) break;
            for (int i = size; i < size + n; i++) if (chars[i] == '\n') lines++;
            size += n;
        }
        String[] header = new String(chars, 0, size).split("\\r\\n|\\n|\\r", 8);
        if (header.length < 3 || !header[0].matches("\ufeff?FORMAT: 3")) return this;
        long start = 0;
        try { start = Long.parseLong(header[2]); }
        catch (NumberFormatException ignored) { /* Fall back to the provider timestamp. */ }
        String suffix = header.length > 7 ? header[6] : "";
        return new SpectrogramName(title.isEmpty() ? title("", suffix, "") : title,
                type, !dated && start > 0 ? start : time, stamp);
    }

    private static String clean(String value) {
        if (value == null) return "";
        String s = UNSAFE.matcher(value).replaceAll("_").trim();
        int i = 0;
        while (i < s.length() && s.charAt(i) == '.') i++;
        s = s.substring(i).trim();
        // Leave room for the timestamp, collision number and staging extensions on Android.
        int bytes = 0;
        for (i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            bytes += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            if (bytes > 192) break;
            i += Character.charCount(cp);
        }
        return s.substring(0, i).trim();
    }

    static String recording(String name, long time) {
        return new SpectrogramName(name, "ASWF", time, null).output();
    }

    static String recovery(String original, long modifiedMillis) {
        // On repeated resumes advance (2) to (3) instead of embedding (2) in the title.
        String base = original.replaceFirst("(?<=" + STAMP + ") \\(\\d+\\)\\.aswf$", ".aswf");
        return parse(base, modifiedMillis).output();
    }

    String output() {
        String date = stamp;
        if (date == null && time > 0)
            date = new SimpleDateFormat(FORMAT, Locale.US).format(new Date(time));
        return title(title, "", "") + (date == null ? "" : "-" + date) + ".aswf";
    }

    static String available(String fileName, Set<String> used) {
        if (!used.contains(fileName)) return fileName;
        int ext = fileName.lastIndexOf('.');
        String stem = fileName.substring(0, ext), extension = fileName.substring(ext);
        for (int n = 2; ; n++) {
            String candidate = stem + " (" + n + ")" + extension;
            if (!used.contains(candidate)) return candidate;
        }
    }
}
