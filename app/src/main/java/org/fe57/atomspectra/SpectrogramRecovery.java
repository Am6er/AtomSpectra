package org.fe57.atomspectra;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.Arrays;

/** Explicit recovery always operates on a copy. The source remains available for inspection. */
final class SpectrogramRecovery {
    static final class Info {
        final long visibleRows, confirmedRows, incompleteBytes, session, sequence;
        final boolean ambiguous, complete, repairOnly;
        final String identity;
        Info(aswf8.AswfReader reader, boolean repairOnly) throws IOException {
            this.repairOnly = repairOnly;
            visibleRows = reader.rowCount();
            confirmedRows = reader.confirmedRowCount();
            incompleteBytes = reader.incompleteTailBytes();
            boolean unsafe = reader.ambiguousTail();
            if (!unsafe && incompleteBytes > 0) {
                try { reader.validateRecoveryTail(); }
                catch (IOException damaged) { unsafe = true; }
            }
            ambiguous = unsafe;
            complete = reader.isComplete();
            identity = nativeIdentity(reader);
            if (visibleRows == 0) { session = sequence = -1; }
            else {
                aswf8.Spectrum last = reader.readRow(visibleRows - 1);
                session = last.session;
                sequence = last.sequence;
            }
        }
    }

    static Info inspect(File file) throws IOException {
        aswf8.AswfReader snapshot;
        boolean repairOnly = false;
        try {
            snapshot = SpectrogramDirect.read(file, true, false);
        } catch (IOException normal) {
            // A stale closed checkpoint followed by a valid resumed row is repair-only.
            snapshot = SpectrogramDirect.read(file, true, true);
            repairOnly = true;
        }
        try (aswf8.AswfReader reader = snapshot) {
            // Validate every visible row before offering any repair.
            long[] checked = {0};
            try {
                reader.readAll(row -> checked[0]++);
                return new Info(reader, repairOnly);
            } catch (IOException e) {
                throw new IOException("Verified prefix: " + checked[0] + " rows. " + e.getMessage(), e);
            }
        }
    }

    static String usbIdentity(String driver, String serial) {
        if (serial == null || serial.trim().isEmpty() || serial.matches("(?i)0+|f+")) return null;
        return driver + ":" + serial.toUpperCase(java.util.Locale.ROOT);
    }

    static String nativeIdentity(aswf8.AswfReader reader) throws IOException {
        org.json.JSONObject meta = reader.metadata();
        if (reader.mask() != 15 || meta.optLong("base_us", -1) < 0 || meta.optJSONArray("calibration") == null
                || reader.baseline() == null) return null;
        return nativeDevice(meta);
    }

    private static String nativeDevice(org.json.JSONObject meta) {
        org.json.JSONObject original = meta.optJSONObject("original");
        if (!"native".equals(meta.optString("source")) || !"segment".equals(meta.optString("kind"))
                || original == null) return null;
        String identity = original.optString("device_id", "");
        return identity.isEmpty() ? null : identity;
    }

    static String nativeIdentity(File file) throws IOException {
        try (aswf8.AswfReader reader = SpectrogramDirect.read(file, false, false)) {
            return reader.isComplete() ? nativeIdentity(reader) : null;
        }
    }

    static boolean sameDevice(File file, String identity) throws IOException {
        return identity != null && identity.equals(nativeIdentity(file));
    }

    /** A cumulative device snapshot reconstructed from the file's baseline and rows. */
    static boolean matches(File file, String device, Spectrum current) throws IOException {
        try (aswf8.AswfReader reader = SpectrogramDirect.read(file, false, false)) {
            return matches(reader, device, current);
        }
    }

    static boolean matches(aswf8.AswfReader reader, String device, Spectrum current) throws IOException {
        try {
            if (!reader.isComplete() || reader.mask() != 15 || reader.channels() != current.getDataArray().length)
                return false;
            org.json.JSONObject meta = reader.metadata();
            if (device == null || !device.equals(nativeDevice(meta))) return false;
            org.json.JSONArray cal = meta.optJSONArray("calibration");
            double[] expectedCal = current.getSpectrumCalibration().getCoeffArray();
            if (cal == null || cal.length() != expectedCal.length) return false;
            for (int i = 0; i < expectedCal.length; i++)
                if (Double.compare(cal.optDouble(i), expectedCal[i]) != 0) return false;
            double[] initial = reader.baseline();
            if (initial == null || initial.length != reader.channels()) return false;
            long[] counts = new long[initial.length];
            for (int i = 0; i < counts.length; i++) {
                if (initial[i] < 0 || initial[i] > 0xffffffffL || initial[i] != Math.rint(initial[i])) return false;
                counts[i] = (long) initial[i];
            }
            long[] time = {Long.parseLong(meta.optString("base_us", "-1"))};
            boolean[] valid = {time[0] >= 0};
            reader.readAll(row -> {
                // Rows may override the header grid. A cumulative spectrum must use one scale throughout.
                if (row.endTicks > current.getSpectrumDate() * 10000L
                        || row.session != 1 || row.sequence != row.index || row.counts.length != counts.length
                        || !Arrays.equals(row.calibration, expectedCal)
                        || row.durationUs < 0 || Long.MAX_VALUE - time[0] < row.durationUs) {
                    valid[0] = false;
                    return;
                }
                time[0] += row.durationUs;
                valid[0] &= addCounts(counts, row.counts);
            });
            return valid[0] && time[0] == Math.round(current.getSpectrumTime() * 1000000)
                    && Arrays.equals(counts, current.getDataArray());
        } catch (NumberFormatException e) {
            throw new IOException("Invalid baseline time", e);
        }
    }

    // Continue checking later channels even if one total cannot be represented.
    static boolean addCounts(long[] totals, long[] deltas) {
        boolean valid = true;
        for (int i = 0; i < totals.length; i++) {
            if (Long.MAX_VALUE - totals[i] < deltas[i]) valid = false;
            else totals[i] += deltas[i];
        }
        return valid;
    }

    static File recoverCopy(android.content.Context context, File original) throws IOException {
        return recoverCopy(context, original, null, null);
    }

    static File recoverCopy(android.content.Context context, File original,
                            String device, Spectrum current) throws IOException {
        File copy = SpectrogramStorage.createRecoveryStage(context, original);
        boolean success = false;
        try {
            // Same lock range as the SDK live writer. Copy through this descriptor.
            android.net.Uri uri = SpectrogramDirect.target(context, original);
            if (uri == null && !original.isFile()) throw new IOException("Missing recording");
            try (SpectrogramDirect direct = uri == null ? null : SpectrogramDirect.acquire(context, original, uri, false);
                 RandomAccessFile source = uri == null ? new RandomAccessFile(original, "rw") : null;
                 FileLock lock = source == null ? null : source.getChannel().tryLock(1L << 62, 1, false);
                 FileChannel output = new java.io.FileOutputStream(copy).getChannel()) {
                if (direct == null && lock == null) throw new IOException("Recording is in use");
                FileChannel input = direct == null ? source.getChannel() : direct.input.getChannel();
                if (direct != null) {
                    try (aswf8.AswfReader snapshot = aswf8.AswfReader.openDocument(input, () -> {}, true, true)) {
                        SpectrogramDirect.verifyIdentity(context, original, snapshot);
                    }
                }
                long length = input.size(), position = 0;
                android.os.StatFs space = new android.os.StatFs(copy.getParent());
                if (space.getAvailableBytes() < length + 8L * 1024 * 1024)
                    throw new IOException(context.getString(R.string.spg_disk));
                ByteBuffer buffer = ByteBuffer.allocate(65536);
                while (position < length) {
                    buffer.clear();
                    buffer.limit((int) Math.min(buffer.capacity(), length - position));
                    int n = input.read(buffer, position);
                    if (n <= 0) throw new IOException("Incomplete recovery copy");
                    buffer.flip();
                    while (buffer.hasRemaining()) output.write(buffer);
                    position += n;
                }
                output.force(true);
            } catch (java.nio.channels.OverlappingFileLockException e) {
                throw new IOException("Recording is in use", e);
            }
            Info before;
            if (current == null) {
                before = inspect(copy);
            } else {
                // Preflight read the original before we acquired its lock. Validate the
                // actual staged bytes against the device in place of the first repair scan.
                try (aswf8.AswfReader reader = aswf8.AswfReader.open(copy.getPath())) {
                    if (!device.equals(nativeIdentity(reader)) || !matches(reader, device, current))
                        throw new IOException(context.getString(R.string.spg_resume_unavailable));
                    before = new Info(reader, false);
                }
            }
            if (before.ambiguous) throw new IOException("Ambiguous tail; last verified row " + before.confirmedRows);
            try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.recover(copy.getPath())) {
                if (writer.rowCount() != before.visibleRows || writer.lastSession() != before.session
                        || writer.lastSequence() != before.sequence)
                    throw new IOException("Recovery identity mismatch");
                writer.complete();
            }
            Info after = inspect(copy);
            if (!after.complete || after.visibleRows != before.visibleRows
                    || after.session != before.session || after.sequence != before.sequence)
                throw new IOException("Recovered copy does not match");
            success = true;
            return copy;
        } finally {
            if (!success) SpectrogramStorage.abandonRecovery(context, copy);
        }
    }

    private SpectrogramRecovery() {}
}
