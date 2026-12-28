package org.fe57.atomspectra;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;

/** Only intrinsic, displayable header data. Filename and provider dates are never persisted here. */
final class SpectrogramMetadata {
    final int format; // 0 = unrelated text, 3 = legacy TXT, 7/8 = ASWF
    final String title;
    final long time;
    final boolean timedRows;

    SpectrogramMetadata(int format, String title, long time) {
        this(format, title, time, false);
    }

    SpectrogramMetadata(int format, String title, long time, boolean timedRows) {
        this.format = format;
        this.timedRows = timedRows;
        // Bound picker labels and database rows even for multi-megabyte TXT lines.
        String label = title.replace('\r', ' ').replace('\n', ' ').trim();
        this.title = label.length() <= 512 || label.codePointCount(0, label.length()) <= 512
                ? label : label.substring(0, label.offsetByCodePoints(0, 512));
        this.time = time;
    }

    static SpectrogramMetadata read(InputStream source) throws IOException {
        PushbackInputStream input = new PushbackInputStream(source, 4);
        byte[] sig = new byte[4];
        int n = 0;
        while (n < sig.length) {
            int read = input.read(sig, n, sig.length - n);
            if (read <= 0) break;
            n += read;
        }
        input.unread(sig, 0, n);
        if (n == 4 && sig[0] == 'A' && sig[1] == 'S' && sig[2] == 'W') {
            if (sig[3] == '7') return aswfHeader(7, aswf.AswfReader.readMetadata(input));
            if (sig[3] == '8') return aswfHeader(8, aswf8.AswfReader.readMetadata(input));
            throw new IOException("Unknown ASWF version");
        }
        return text(input, false);
    }

    static SpectrogramMetadata aswfHeader(int version, JSONObject json) {
        String title = string(json.opt("title"));
        long time = 0;
        JSONObject original = json.optJSONObject("original");
        if (original != null && "atom3".equals(json.optString("source"))) {
            JSONArray lines = original.optJSONArray("lines");
            if (lines != null) {
                if (title.isEmpty()) title = string(lines.opt(6));
                time = timestamp(string(lines.opt(2)));
            }
        }
        return new SpectrogramMetadata(version, title, time);
    }

    private static String string(Object value) {
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static long timestamp(String value) {
        try { return Math.max(0, Long.parseLong(value)); }
        catch (NumberFormatException ignored) { return 0; }
    }

    // FORMAT 3 stores the baseline timestamp on line 3 and the original suffix on line 7.
    // Bound discovery even for unrelated text documents with very long lines.
    static SpectrogramMetadata text(InputStream input, boolean forConversion) throws IOException {
        AtomTxtConverter.Lines reader = new AtomTxtConverter.Lines(input, 512);
        String signature;
        try {
            signature = reader.line(10);
        } catch (java.nio.charset.CharacterCodingException | AtomTxtConverter.Lines.TooLong invalidText) {
            return new SpectrogramMetadata(0, "", 0);
        }
        if (!"FORMAT: 3".equals(signature) && !"\ufeffFORMAT: 3".equals(signature))
            return new SpectrogramMetadata(0, "", 0);
        String title = "";
        long time = 0;
        for (int line = 2; line <= 7; line++) {
            String value = reader.line(AtomTxtConverter.LINE_LIMIT);
            if (value == null) break;
            if (line == 3) time = timestamp(value);
            if (line == 7) title = value;
        }
        // Naming only needs the original header. Picker discovery also checks
        // for a complete time row after the baseline, without scanning the series.
        boolean timedRows = !forConversion && AtomTxtConverter.hasTimedRow(reader);
        return new SpectrogramMetadata(3, forConversion ? SpectrogramName.title("", title, "") : title,
                time, timedRows);
    }
}
