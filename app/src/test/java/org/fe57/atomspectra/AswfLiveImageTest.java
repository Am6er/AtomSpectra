package org.fe57.atomspectra;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;

import aswf8.AswfReader;
import aswf8.AswfWriter;
import aswf8.AswfWriter.LiveImage;
import aswf8.AswfWriter.WriterSession;

import static org.junit.Assert.*;

public class AswfLiveImageTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final byte[] buffer = new byte[137];

    private static void checkLive(File file, int rows, int confirmed) throws IOException {
        try (AswfReader reader = AswfReader.openLive(file.getPath())) {
            assertFalse(reader.isComplete());
            assertEquals(rows, reader.rowCount());
            assertEquals(confirmed, reader.confirmedRowCount());
            assertEquals(0, reader.incompleteTailBytes());
            reader.readAll(r -> assertEquals(r.index + 1, r.counts[0]));
        }
    }

    @Test public void delayedAndCoalescedCopiesUseCapturedSlots() throws Exception {
        File local = new File(tmp.getRoot(), "local.aswf"), visible = tmp.newFile();
        try (WriterSession writer = AswfWriter.createLive(local.getPath(), 2);
             FileChannel target = new RandomAccessFile(visible, "rw").getChannel()) {
            LiveImage empty = writer.liveImage();
            writer.write(new long[]{1, 0}, 1000000);
            LiveImage first = writer.liveImage();
            writer.syncCheckpoint();
            LiveImage early = writer.liveImage();
            for (int i = 2; i <= 257; i++) writer.write(new long[]{i, 0}, 1000000);
            LiveImage block = writer.liveImage();
            writer.complete();
            empty.copyTo(local, target, null, buffer);
            checkLive(visible, 0, 0);
            first.copyTo(local, target, empty, buffer);
            checkLive(visible, 1, 0);
            early.copyTo(local, target, first, buffer);
            checkLive(visible, 1, 1);
            block.copyTo(local, target, early, buffer);
            checkLive(visible, 257, 256);
            writer.liveImage().copyTo(local, target, block, buffer);
        }
        assertArrayEquals(Files.readAllBytes(local.toPath()), Files.readAllBytes(visible.toPath()));
    }

    @Test public void resumeDoesNotCopyAStaleTrailerOrLoseTheFirstNewRow() throws Exception {
        File local = new File(tmp.getRoot(), "resumed.aswf");
        try (WriterSession writer = AswfWriter.createLive(local.getPath(), 2)) {
            writer.write(new long[]{1, 0}, 500000);
            writer.complete();
        }
        for (boolean append : new boolean[]{false, true}) {
            File visible = tmp.newFile();
            try (WriterSession writer = AswfWriter.resume(local.getPath());
                 FileChannel target = new RandomAccessFile(visible, "rw").getChannel()) {
                LiveImage start = writer.liveImage();
                if (append) writer.write(new long[]{2, 0}, 500000);
                start.copyTo(local, target, null, buffer);
                checkLive(visible, 1, 1);
                LiveImage current = writer.liveImage();
                current.copyTo(local, target, start, buffer);
                checkLive(visible, append ? 2 : 1, 1);
                writer.complete();
                writer.liveImage().copyTo(local, target, current, buffer);
            }
            assertArrayEquals(Files.readAllBytes(local.toPath()), Files.readAllBytes(visible.toPath()));
        }
    }

    @Test public void changedDestinationCannotBreakPrivateRecording() throws Exception {
        File local = new File(tmp.getRoot(), "local.aswf"), visible = tmp.newFile();
        try (WriterSession writer = AswfWriter.createLive(local.getPath(), 2);
             FileChannel target = new RandomAccessFile(visible, "rw").getChannel()) {
            LiveImage first = writer.liveImage();
            first.copyTo(local, target, null, buffer);
            target.truncate(0);
            writer.write(new long[]{1, 0}, 1000000);
            assertThrows(IOException.class, () -> writer.liveImage().copyTo(local, target, first, buffer));
            assertEquals(0, visible.length());
            writer.write(new long[]{2, 0}, 1000000);
        }
        checkLive(local, 2, 0);
    }
}
