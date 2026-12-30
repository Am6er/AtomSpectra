package org.fe57.atomspectra;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Log;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;

import java.io.File;
import java.io.FileDescriptor;
import java.lang.reflect.Method;
import java.nio.file.Files;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class SpectrogramResourceFailureTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void metadataCopyFailureClosesBothReaderVersionsAndPropagatesCause() throws Exception {
        File input = folder.newFile("snapshot.aswf");
        IllegalStateException failure = new IllegalStateException("cannot copy validated metadata");
        try (MockedStatic<aswf.AswfReader> archives = mockStatic(aswf.AswfReader.class)) {
            aswf.AswfReader opened = mock(aswf.AswfReader.class);
            archives.when(() -> aswf.AswfReader.open(input.getAbsolutePath())).thenReturn(opened);
            when(opened.metadata()).thenThrow(failure);
            assertSame(failure, assertThrows(IllegalStateException.class, () -> new SpectrogramReader(input, 7)));
            verify(opened).close();
            archives.verify(() -> aswf.AswfReader.open(input.getAbsolutePath()));
            archives.verifyNoMoreInteractions();
        }
        try (MockedStatic<SpectrogramDirect> files = mockStatic(SpectrogramDirect.class)) {
            aswf8.AswfReader opened = mock(aswf8.AswfReader.class);
            files.when(() -> SpectrogramDirect.read(input, false, false)).thenReturn(opened);
            when(opened.metadata()).thenThrow(failure);
            assertSame(failure, assertThrows(IllegalStateException.class, () -> new SpectrogramReader(input, 8)));
            verify(opened).close();
            files.verify(() -> SpectrogramDirect.read(input, false, false));
            files.verifyNoMoreInteractions();
        }
    }

    @Test public void verificationAbandonsOnlyTheOptionalCacheWhenOneSummaryOverflows() throws Exception {
        android.content.Context app = mock(android.content.Context.class);
        when(app.getCacheDir()).thenReturn(folder.getRoot());
        long rows = 4097L * 32768;
        try (org.mockito.MockedConstruction<android.os.StatFs> space = mockConstruction(
                android.os.StatFs.class, (fs, ctor) -> when(fs.getAvailableBytes()).thenReturn(128L << 20));
             SpectrogramOverview.Cache cache = new SpectrogramOverview.Cache(app, "overflow", rows)) {
            File tmp = cache.tmp;
            assertTrue(tmp.isFile());
            SpectrogramOverview.Builder builder = new SpectrogramOverview.Builder(rows, cache::add);
            assertEquals(65536, builder.stride);
            long[] counts = new long[65536];
            java.util.Arrays.fill(counts, 0xffff_ffffL);
            SpectrogramReader.Row row = new SpectrogramReader.Row(counts, new double[]{0, 1},
                    1_000_000, Long.MIN_VALUE, 1, 0, java.util.Collections.emptyMap(), true);
            // The first 32768 dense u32 rows fit in signed long. The next one crosses the limit.
            for (int i = 0; i < 32768; i++) cache.addVerifiedRow(builder, row);
            assertEquals(Long.MAX_VALUE - Integer.MAX_VALUE, builder.block.total);
            assertNotNull(cache.out);
            cache.addVerifiedRow(builder, row);
            assertNull(cache.out);
            assertFalse(tmp.exists());
            assertFalse(cache.publish());
            assertFalse(cache.target.exists());
            // Later input is still accepted by the validation callback, without restarting this cache.
            cache.addVerifiedRow(builder, row);
            assertEquals(32769, builder.index);
        }
    }

    @Test public void failedLockOrShortReadAbandonsRecoveryStageAndClosesSource() throws Exception {
        File original = folder.newFile("unrepaired.aswf");
        byte[] expected = {5, 6, 7};
        Files.write(original.toPath(), expected);
        android.content.Context app = mock(android.content.Context.class);
        for (boolean locked : new boolean[]{true, false}) {
            File stage = folder.newFile(locked ? "locked.stage" : "short.stage");
            java.nio.channels.FileChannel channel = mock(java.nio.channels.FileChannel.class);
            java.nio.channels.FileLock lease = mock(java.nio.channels.FileLock.class);
            when(channel.tryLock(1L << 62, 1, false)).thenReturn(locked ? null : lease);
            when(channel.size()).thenReturn(3L);
            when(channel.read(any(java.nio.ByteBuffer.class), eq(0L))).thenAnswer(call -> {
                call.<java.nio.ByteBuffer>getArgument(0).put((byte) 5);
                return 1;
            });
            when(channel.read(any(java.nio.ByteBuffer.class), eq(1L))).thenReturn(-1);
            try (MockedStatic<SpectrogramStorage> storage = mockStatic(SpectrogramStorage.class);
                 MockedStatic<SpectrogramDirect> direct = mockStatic(SpectrogramDirect.class);
                 org.mockito.MockedConstruction<android.os.StatFs> space = mockConstruction(
                         android.os.StatFs.class, (fs, ctor) -> when(fs.getAvailableBytes()).thenReturn(128L << 20));
                 org.mockito.MockedConstruction<java.io.RandomAccessFile> sources = mockConstruction(
                         java.io.RandomAccessFile.class, (source, ctor) -> {
                             assertEquals(original, ctor.arguments().get(0));
                             assertEquals("rw", ctor.arguments().get(1));
                             when(source.getChannel()).thenReturn(channel);
                         })) {
                storage.when(() -> SpectrogramStorage.createRecoveryStage(app, original)).thenReturn(stage);
                java.io.IOException failure = assertThrows(java.io.IOException.class,
                        () -> SpectrogramRecovery.recoverCopy(app, original));
                assertEquals(locked ? "Recording is in use" : "Incomplete recovery copy", failure.getMessage());
                storage.verify(() -> SpectrogramStorage.abandonRecovery(app, stage));
                assertEquals(1, sources.constructed().size());
                verify(sources.constructed().get(0)).close();
                if (locked) verify(channel, never()).size();
                else verify(lease).close();
            }
            assertArrayEquals(expected, Files.readAllBytes(original.toPath()));
            assertArrayEquals(locked ? new byte[0] : new byte[]{5}, Files.readAllBytes(stage.toPath()));
        }
    }

    @Test public void deferredUnsealedOverviewReadsOnlyRowsInsideTheRequestedWindow() throws Exception {
        android.content.Context app = mock(android.content.Context.class);
        when(app.getCacheDir()).thenReturn(folder.getRoot());
        File file = new File(folder.getRoot(), "unfinished-prefix.aswf");
        try (aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < 9; i++) writer.write(new long[]{i, 1}, 1000000);
            writer.syncCheckpoint();
        }
        CancellationToken token = new CancellationToken();
        SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, 8, token, ignored -> {}, null, true);
        assertFalse(part.complete);
        assertTrue(part.deferred);
        assertEquals(9, part.count);
        java.util.List<SpectrogramOverview.Block> rows = new java.util.ArrayList<>();
        SpectrogramOverview.readWindow(app, part, 2, 7, 2, token, rows::add);
        assertEquals(5, rows.size());
        for (int i = 0; i < rows.size(); i++) {
            SpectrogramOverview.Block row = rows.get(i);
            assertEquals(2 + i, row.first);
            assertEquals(3 + i, row.stop);
            assertEquals(3 + i, row.total);
            assertEquals(1, row.duration, 0);
        }
        verify(app, atLeastOnce()).getCacheDir();
    }

    @Test public void liveOverviewWithoutFreeSpaceStillReadsExactWindowAndRetriesCache() throws Exception {
        android.content.Context app = mock(android.content.Context.class);
        when(app.getCacheDir()).thenReturn(folder.getRoot());
        File file = new File(folder.getRoot(), "active.aswf");
        CancellationToken token = new CancellationToken();
        java.util.concurrent.atomic.AtomicLong free = new java.util.concurrent.atomic.AtomicLong((32L << 20) - 1);
        try (org.mockito.MockedConstruction<android.os.StatFs> space = mockConstruction(
                     android.os.StatFs.class, (fs, ctor) -> when(fs.getAvailableBytes()).thenAnswer(call -> free.get()));
             aswf8.AswfWriter.WriterSession writer = aswf8.AswfWriter.createLive(file.getPath(), 2)) {
            for (int i = 0; i < 260; i++) writer.write(new long[]{i, 1}, 1000000);
            writer.syncCheckpoint();
            SpectrogramArchive.Part part = new SpectrogramArchive.Part(file, "live", 2, 260);
            java.util.List<SpectrogramOverview.Block> rows = new java.util.ArrayList<>();
            SpectrogramOverview.read(app, part, 260, token, rows::add);
            assertEquals(260, rows.size());
            assertEquals(260, rows.get(259).total);
            assertEquals(0, part.cachePrefix);
            File dir = new File(folder.getRoot(), "aswf-overview");
            assertArrayEquals(new String[0], dir.list());
            rows.clear();
            SpectrogramOverview.readWindow(app, part, 253, 258, 2, token, rows::add);
            assertEquals(5, rows.size());
            for (int i = 0; i < 5; i++) {
                assertEquals(253 + i, rows.get(i).first);
                assertEquals(254 + i, rows.get(i).total);
            }
            free.incrementAndGet();
            rows.clear();
            SpectrogramOverview.read(app, part, 260, token, rows::add);
            assertEquals(256, part.cachePrefix);
            assertEquals(260, rows.size());
            assertEquals(260, rows.get(259).total);
            assertEquals(1, dir.listFiles((parent, name) -> name.endsWith(".summary")).length);
            writer.complete();
        }
    }

    @Test public void pressureRegistrationCanRetryAfterMissingSensorOrRefusedListener() {
        android.content.Context app = mock(android.content.Context.class);
        android.hardware.SensorManager manager = mock(android.hardware.SensorManager.class);
        android.hardware.Sensor sensor = mock(android.hardware.Sensor.class);
        when(app.getSystemService(android.content.Context.SENSOR_SERVICE)).thenReturn(manager);
        when(manager.getDefaultSensor(android.hardware.Sensor.TYPE_PRESSURE)).thenReturn(null, sensor, sensor);
        RecordingPressure pressure = new RecordingPressure(app);
        int rate = android.hardware.SensorManager.SENSOR_DELAY_NORMAL;
        when(manager.registerListener(pressure, sensor, rate)).thenReturn(false, true);
        pressure.start();
        verify(manager, never()).registerListener(pressure, sensor, rate);
        pressure.start();
        pressure.stop();
        verify(manager, never()).unregisterListener(pressure);
        pressure.start();
        pressure.start();
        verify(manager, times(2)).registerListener(pressure, sensor, rate);
        pressure.stop();
        pressure.stop();
        verify(manager).unregisterListener(pressure);
    }

    @Test public void liveDestinationLosingItsPositionOrLockIsNeverBound() throws Exception {
        File source = folder.newFile("live.aswf");
        byte[] expected = {4, 2};
        Files.write(source.toPath(), expected);
        android.content.Context app = mock(android.content.Context.class);
        android.content.ContentResolver resolver = mock(android.content.ContentResolver.class);
        when(app.getContentResolver()).thenReturn(resolver);
        android.net.Uri target = mock(android.net.Uri.class);
        android.os.ParcelFileDescriptor fd = mock(android.os.ParcelFileDescriptor.class);
        when(resolver.openFileDescriptor(target, "rw")).thenReturn(fd);
        Method open = SpectrogramPublication.class.getDeclaredMethod("open");
        open.setAccessible(true);
        for (boolean lockConflict : new boolean[]{true, false}) {
            java.nio.channels.FileChannel channel = mock(java.nio.channels.FileChannel.class);
            when(channel.position(0)).thenReturn(channel);
            when(channel.position()).thenReturn(lockConflict ? 0L : 1L);
            when(channel.tryLock(1L << 62, 1, false)).thenReturn(null);
            try (MockedStatic<SpectrogramStorage> storage = mockStatic(SpectrogramStorage.class);
                 org.mockito.MockedConstruction<android.os.ParcelFileDescriptor.AutoCloseOutputStream> opened =
                         mockConstruction(android.os.ParcelFileDescriptor.AutoCloseOutputStream.class,
                                 (stream, ctor) -> {
                                     assertSame(fd, ctor.arguments().get(0));
                                     when(stream.getChannel()).thenReturn(channel);
                                 })) {
                storage.when(() -> SpectrogramStorage.workingDirectory(app)).thenReturn("tree");
                storage.when(() -> SpectrogramStorage.createTarget(app, "tree", source.getName())).thenReturn(target);
                SpectrogramPublication publication = new SpectrogramPublication(app, source);
                Throwable error = assertThrows(java.lang.reflect.InvocationTargetException.class,
                        () -> open.invoke(publication)).getCause();
                assertTrue(error instanceof java.io.IOException);
                assertEquals(lockConflict ? "ASWF destination is busy" : "Expected an empty, seekable ASWF destination",
                        error.getMessage());
                verify(opened.constructed().get(0)).close();
                verify(channel, times(lockConflict ? 1 : 0)).tryLock(1L << 62, 1, false);
                storage.verify(() -> SpectrogramStorage.bind(app, source, target), never());
                storage.verify(() -> SpectrogramStorage.discardEmpty(app, target), times(lockConflict ? 0 : 1));
                assertArrayEquals(expected, Files.readAllBytes(source.toPath()));
            }
        }
    }

    @Test public void closeFailureAfterPublishingDoesNotRollBackTheRecoveredFile() throws Exception {
        // File.renameTo cannot replace an existing target on Windows. The Android
        // publication path replaces its reserved zero-byte file on the same volume.
        File staged = new File(folder.newFile("recovered.aswf.recovering").getPath()) {
            @Override public boolean renameTo(File destination) {
                try {
                    Files.move(toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                }
            }
        };
        File target = new File(folder.getRoot(), "recovered.aswf");
        byte[] expected = {1, 5, 9};
        Files.write(staged.toPath(), expected);
        FileDescriptor reservation = new FileDescriptor();
        StructStat sameEmptyFile = mock(StructStat.class);
        ErrnoException failure = mock(ErrnoException.class);
        try (MockedStatic<Os> os = mockStatic(Os.class);
             MockedStatic<Log> log = mockStatic(Log.class)) {
            os.when(() -> Os.open(target.getPath(),
                    OsConstants.O_CREAT | OsConstants.O_EXCL | OsConstants.O_WRONLY, 0600))
                    .thenAnswer(invocation -> {
                        assertTrue(target.createNewFile());
                        return reservation;
                    });
            os.when(() -> Os.fstat(reservation)).thenReturn(sameEmptyFile);
            os.when(() -> Os.lstat(target.getPath())).thenReturn(sameEmptyFile);
            os.when(() -> Os.close(reservation)).thenThrow(failure);
            Method publish = SpectrogramCatalog.class.getDeclaredMethod("publish", File.class, File.class);
            publish.setAccessible(true);
            assertEquals(Boolean.TRUE, publish.invoke(null, staged, target));
            os.verify(() -> Os.close(reservation));
            log.verify(() -> Log.w(LogTag.SPECTROGRAM_ACT, "Closing ASWF reservation", failure));
        }
        assertFalse(staged.exists());
        assertArrayEquals(expected, Files.readAllBytes(target.toPath()));
    }
}
