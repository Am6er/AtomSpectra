package aswf;

import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import org.json.JSONException;
import org.json.JSONObject;

/** Random access and streaming reader for ASWF 7 exports and live snapshots. Not thread-safe. */
public final class AswfReader implements AutoCloseable {
    @FunctionalInterface
    public interface Consumer {
        void accept(Spectrum spectrum) throws IOException;
    }
    private final Codec.Reader reader;
    private java.io.Closeable document;

    /** Seekable source with no shared cursor. A platform can supply non-interruptible positional reads. */
    public interface Document {
        long size() throws IOException;
        int read(long position, byte[] bytes, int offset, int count) throws IOException;
    }

    /** Takes ownership of a seekable document through its release callback, including on failure. */
    public static AswfReader openDocument(java.nio.channels.FileChannel channel, java.io.Closeable release,
                                          boolean live, boolean recovery) throws IOException {
        return openDocument(new Document() {
            public long size() throws IOException { return channel.size(); }
            public int read(long position, byte[] bytes, int offset, int count) throws IOException {
                return channel.read(java.nio.ByteBuffer.wrap(bytes, offset, count), position);
            }
        }, release, live, recovery);
    }

    public static AswfReader openDocument(Document channel, java.io.Closeable release,
                                          boolean live, boolean recovery) throws IOException {
        try {
            AswfReader result;
            try { result = new AswfReader(Codec.Reader.document(channel, live, recovery)); }
            catch (JSONException e) { throw new IOException("invalid ASWF metadata", e); }
            result.document = release;
            return result;
        } catch (IOException | RuntimeException | Error failure) {
            try { release.close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }


    /** Reads only the prefix and metadata. Does not close the stream or validate the spectra. */
    public static JSONObject readMetadata(java.io.InputStream input) throws IOException {
        java.io.DataInputStream data = new java.io.DataInputStream(input);
        try {
            byte[] prefix = new byte[32];
            data.readFully(prefix);
            return Codec.readMetadata(prefix, length -> {
                byte[] bytes = new byte[length];
                data.readFully(bytes);
                return bytes;
            }).metadata;
        } catch (JSONException e) {
            throw new IOException("invalid ASWF metadata", e);
        }
    }

    public static AswfReader open(String path) throws IOException {
        return new AswfReader(path, false);
    }
    private AswfReader(String path, boolean live) throws IOException {
        try {
            reader = new Codec.Reader(path, live);
        } catch (JSONException e) {
            throw new IOException("invalid ASWF metadata", e);
        }
    }
    private AswfReader(Codec.Reader shared) { reader = shared; }
    static AswfReader openLive(java.nio.channels.FileChannel shared) throws IOException {
        try { return new AswfReader(new Codec.Reader(shared, true)); }
        catch (JSONException e) { throw new IOException("invalid ASWF metadata", e); }
    }
    static AswfReader openLive(java.nio.channels.FileChannel shared, boolean recovery) throws IOException {
        try { return new AswfReader(new Codec.Reader(shared, recovery, recovery)); }
        catch (JSONException e) { throw new IOException("invalid ASWF metadata", e); }
    }
    /** Opens a fixed snapshot of a live file, including complete rows after its latest checkpoint. */
    public static AswfReader openLive(String path) throws IOException {
        return new AswfReader(path, true);
    }
    /** Read-only inspection for an explicit repair. Ordinary opening remains strict. */
    public static AswfReader inspectRecovery(String path) throws IOException {
        try { return new AswfReader(new Codec.Reader(path, true, true)); }
        catch (JSONException e) { throw new IOException("invalid ASWF metadata", e); }
    }

    /** True when this snapshot includes a closed checkpoint and no uncheckpointed file tail. */
    public boolean isComplete() { return reader.complete; }
    public long rowCount() {
        return reader.rowCount;
    }
    /** Diagnostics valid after a successful readAll. */
    public boolean hasDuplicates() { return reader.duplicates; }
    public boolean hasSequenceGaps() { return reader.sequenceGaps; }

    public int channels() {
        return reader.h.grids.get(0);
    }
    public int minor() {
        return reader.h.minor;
    }
    public int mask() {
        return reader.h.mask;
    }
    public int baselineType() {
        return reader.h.baseKind;
    }
    Codec.Header codecHeader() { return reader.header(); }
    long liveEnd() { return reader.liveEnd(); }
    long liveLastBlock() { return reader.liveLastBlock(); }
    /** Latest validated live checkpoint generation. */
    public long liveGeneration() { return reader.liveGeneration(); }
    WriterState liveState() { return reader.liveState(); }
    boolean hasUnconfirmedRows() { return reader.hasUnconfirmedRows(); }
    WriterState recoveredState() { return reader.recoveredState(); }
    void validateFastResumeTail() throws IOException {
        try { reader.validateFastResumeTail(); }
        catch (JSONException e) { throw new IOException("invalid live fields", e); }
    }
    /** Count covered by the most recent validated publication. */
    public long confirmedRowCount() { return reader.confirmedRowCount(); }
    /** A damaged or unverifiable tail precludes repair in place. */
    public boolean ambiguousTail() { return reader.ambiguousTail(); }
    boolean previousClose() { return reader.previousClose(); }
    boolean needsCheckpoint() { return reader.needsCheckpoint(); }
    public long incompleteTailBytes() { return reader.incompleteTailBytes(); }
    /** Check whether the snapshot's unfinished suffix can safely be discarded during recovery. */
    public void validateRecoveryTail() throws IOException {
        try { reader.validateRecoveryTail(); }
        catch (JSONException e) { throw new IOException("invalid live fields", e); }
    }
    public String metadataJson() {
        return reader.h.metadataJson;
    }
    public JSONObject metadata() {
        try {
            return new JSONObject(reader.metadata().toString());
        } catch (JSONException e) {
            throw new IllegalStateException("cannot copy validated metadata", e);
        }
    }
    public double[] baseline() {
        return reader.baseline == null ? null : reader.baseline.clone();
    }

    public Spectrum readRow(long index) throws IOException {
        try {
            return convert(reader.readRow(index));
        } catch (JSONException e) {
            throw new IOException("invalid row metadata", e);
        }
    }
    /** Materialize a small window. Use the consumer overload for large ranges. */
    public List<Spectrum> readSlice(long start, long stop) throws IOException {
        List<Spectrum> rows = new ArrayList<>();
        readSlice(start, stop, rows::add);
        return rows;
    }

    /** Materialize a small file after validating the index and all rows. */
    public List<Spectrum> readAll() throws IOException {
        List<Spectrum> rows = new ArrayList<>();
        readAll(rows::add);
        return rows;
    }

    public void readSlice(long start, long stop, Consumer consumer) throws IOException {
        if (consumer == null)
            throw new NullPointerException("consumer");
        try {
            reader.slice(start, stop, row -> consumer.accept(convert(row)));
        } catch (JSONException e) {
            throw new IOException("invalid row metadata", e);
        }
    }
    /** Validates the complete index and visits rows one by one. */
    public void readAll(Consumer consumer) throws IOException {
        if (consumer == null)
            throw new NullPointerException("consumer");
        try {
            reader.readAll(row -> consumer.accept(convert(row)));
        } catch (JSONException e) {
            throw new IOException("invalid row metadata", e);
        }
    }
    /** Borrowed scan buffers are read-only and valid only inside this callback.
     * If indices is non-null, its first size entries list all nonzero channels in order. */
    public interface ScanConsumer {
        void accept(Spectrum row, int[] indices, int size) throws IOException;
    }

    /** For streaming reductions. Verification requires the entire recording. */
    public void scan(long first, long stop, boolean verify, ScanConsumer consumer) throws IOException {
        Codec.CountBuffer buffer = new Codec.CountBuffer();
        try {
            reader.scan(first, stop, verify, row -> {
                int[] indices = buffer.used < 0 ? null : buffer.indices;
                consumer.accept(convert(row), indices, indices == null ? row.channels : buffer.used);
            }, buffer);
        } catch (JSONException e) {
            throw new IOException("invalid row metadata", e);
        }
    }

    private static Spectrum convert(Codec.Row r) {
        return Spectrum.decoded(r);
    }
    @Override
    public void close() throws IOException {
        try { reader.close(); }
        finally {
            java.io.Closeable release = document;
            document = null;
            if (release != null) release.close();
        }
    }
}
