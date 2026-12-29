package org.fe57.atomspectra;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import aswf8.AswfWriter;

/** One external document per recording part. The private file remains authoritative. */
final class SpectrogramPublication {
    // A previous part may still be undergoing full verification on the publisher.
    private static final ExecutorService copies = Executors.newFixedThreadPool(2);
    private final Context app;
    private final File source;
    private final String directory;
    private AswfWriter.LiveImage pending;
    private boolean scheduled;
    private Runnable onClosed;
    private Exception captureError;
    private volatile boolean failed;

    // Confined to copies. Keep the same descriptor throughout the session, even
    // if the folder changes or a document with the same name replaces ours.
    private FileOutputStream stream;
    private FileLock lock;
    private AswfWriter.LiveImage previous;
    private byte[] buffer;

    SpectrogramPublication(Context app, File source) {
        this.app = app;
        this.source = source;
        String selected = null;
        try { selected = SpectrogramStorage.workingDirectory(app); }
        catch (RuntimeException e) { captureError = e; }
        directory = selected;
    }

    // Called only by the recorder, after a whole row and any checkpoint writes.
    // Keep at most one waiting image, regardless of provider latency.
    void update(AswfWriter.WriterSession writer) {
        if (failed) return;
        if (captureError != null) {
            synchronized (this) { schedule(); }
            return;
        }
        try {
            AswfWriter.LiveImage image = writer.liveImage();
            synchronized (this) {
                pending = image;
                schedule();
            }
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                captureError = e;
                schedule();
            }
        }
    }

    private void schedule() {
        if (scheduled) return;
        scheduled = true;
        copies.execute(this::drain);
    }

    private void drain() {
        while (true) {
            AswfWriter.LiveImage image;
            Runnable finish;
            Exception error;
            synchronized (this) {
                image = pending;
                pending = null;
                error = captureError;
                finish = onClosed;
                if (image == null && finish == null && (error == null || failed)) {
                    scheduled = false;
                    return;
                }
            }
            if (error != null) fail(error);
            if (!failed && image != null) {
                try {
                    if (stream == null) open();
                    image.copyTo(source, stream.getChannel(), previous, buffer);
                    previous = image;
                } catch (IOException | RuntimeException e) {
                    fail(e);
                }
            }
            if (finish != null) {
                try { closeStream(); }
                finally { finish.run(); }
                return;
            }
        }
    }

    private void open() throws IOException {
        Uri target = SpectrogramStorage.createTarget(app, directory, source.getName());
        boolean mayDiscard = true;
        try {
            ParcelFileDescriptor fd = app.getContentResolver().openFileDescriptor(target, "rw");
            if (fd == null) throw new IOException("Cannot open live ASWF destination");
            stream = new ParcelFileDescriptor.AutoCloseOutputStream(fd);
            FileChannel channel = stream.getChannel();
            if (channel.size() != 0 || channel.position(0).position() != 0)
                throw new IOException("Expected an empty, seekable ASWF destination");
            // A competing writer can own the empty document before its first write.
            // Both a null result and an exception leave ownership unconfirmed.
            mayDiscard = false;
            lock = channel.tryLock(1L << 62, 1, false);
            if (lock == null) throw new IOException("ASWF destination is busy");
            mayDiscard = true;
            SpectrogramStorage.bind(app, source, target);
            buffer = new byte[65536];
        } catch (IOException | RuntimeException e) {
            closeStream();
            // Only a new, still empty placeholder can be discarded. Never delete
            // a previously visible recording after a failed write or verification.
            if (mayDiscard) SpectrogramStorage.discardEmpty(app, target);
            throw e;
        }
    }

    private void fail(Exception e) {
        if (failed) return;
        failed = true;
        closeStream();
        AtomSpectraLog.error(app, LogTag.SPECTROGRAM_ACT, "Live ASWF copy unavailable", e);
        ToastHelper.showToastOnly(app, app.getString(R.string.spg_live_copy_failed));
    }

    private void closeStream() {
        if (stream == null) return;
        try (FileOutputStream owned = stream) {
            if (lock != null) lock.release();
        } catch (IOException | RuntimeException e) {
            AtomSpectraLog.error(app, LogTag.SPECTROGRAM_ACT, "Closing ASWF destination", e);
        } finally {
            stream = null;
            lock = null;
        }
    }

    // Called after the last update. Never block the recorder or publisher on SAF.
    synchronized void finish(Runnable callback) {
        onClosed = callback;
        schedule();
    }
}
