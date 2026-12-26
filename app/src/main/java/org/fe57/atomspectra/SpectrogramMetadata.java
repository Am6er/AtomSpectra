package org.fe57.atomspectra;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;

/** Only intrinsic, displayable header data. Filename and provider dates are never persisted here. */
final class SpectrogramMetadata {
    final int format; // 0 = unrelated text, 3 = legacy TXT, 7/8 = ASWF
    final String title;
    final long time;

    SpectrogramMetadata(int format, String title, long time) {
        this.format = format;
        // An external ASWF can devote almost its entire 1 MiB JSON block to a title.
        String label = title.replace('\r', ' ').replace('\n', ' ').trim();
        this.title = format == 3 || label.length() <= 512 || label.codePointCount(0, label.length()) <= 512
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
        return text(input);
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
    static SpectrogramMetadata text(InputStream input) throws IOException {
        InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8);
        char[] chars = new char[8192];
        int size = 0, lines = 0;
        while (size < chars.length && lines < 7) {
            int n = reader.read(chars, size, Math.min(512, chars.length - size));
            if (n <= 0) break;
            for (int i = size; i < size + n; i++) if (chars[i] == '\n') lines++;
            size += n;
        }
        String[] header = new String(chars, 0, size).split("\\r\\n|\\n|\\r", 8);
        if (header.length < 3 || !header[0].matches("\ufeff?FORMAT: 3"))
            return new SpectrogramMetadata(0, "", 0);
        return new SpectrogramMetadata(3, header.length > 7 ? header[6] : "", timestamp(header[2]));
    }
}
