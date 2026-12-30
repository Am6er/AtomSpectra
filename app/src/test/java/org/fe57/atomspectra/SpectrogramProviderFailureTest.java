package org.fe57.atomspectra;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import androidx.documentfile.provider.DocumentFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class SpectrogramProviderFailureTest {
    @Rule public final TemporaryFolder sandbox = new TemporaryFolder();
    private final Context app = mock(Context.class);
    private final ContentResolver resolver = mock(ContentResolver.class);
    private final Uri target = mock(Uri.class);

    @Test public void emptyDocumentCleanupRequiresBothHandlesAndStableFileIdentity() throws Exception {
        File input = sandbox.newFile("empty.aswf");
        when(app.getContentResolver()).thenReturn(resolver);
        when(target.getScheme()).thenReturn("content");
        when(resolver.openInputStream(target)).thenAnswer(call -> new FileInputStream(input));
        try (MockedStatic<SpectrogramMetadataCache> cache = mockStatic(SpectrogramMetadataCache.class);
             MockedStatic<SpectrogramPicker> picker = mockStatic(SpectrogramPicker.class);
             MockedStatic<DocumentsContract> documents = mockStatic(DocumentsContract.class);
             MockedStatic<Os> os = mockStatic(Os.class);
             MockedStatic<OsConstants> constants = mockStatic(OsConstants.class)) {
            picker.when(() -> SpectrogramPicker.key(target)).thenReturn(target);
            SpectrogramMetadataCache.Document metadata = new SpectrogramMetadataCache.Document(target, 0, 1000);
            cache.when(() -> SpectrogramMetadataCache.stat(app, target, null)).thenReturn(metadata);
            constants.when(() -> OsConstants.S_ISREG(anyInt())).thenReturn(true);
            android.os.ParcelFileDescriptor writer = mock(android.os.ParcelFileDescriptor.class);
            android.os.ParcelFileDescriptor current = mock(android.os.ParcelFileDescriptor.class);
            when(resolver.openFileDescriptor(target, "wa")).thenReturn(null, writer);
            when(resolver.openFileDescriptor(target, "r")).thenReturn(null, null, current);

            SpectrogramStorage.discardEmpty(app, target);
            verify(resolver).openFileDescriptor(target, "wa");
            os.verifyNoInteractions();
            documents.verifyNoInteractions();
            StructStat locked = documentStat(10, 0);
            StructStat otherVolume = documentStat(11, 0);
            StructStat populated = documentStat(10, 1);
            // The first pass differs at the writer. Later changes happen at the verification handle.
            // First a missing verification handle with a busy lease, then the same failure with a valid lease.
            for (int pass = 0; pass < 6; pass++) {
                java.nio.channels.FileChannel channel = mock(java.nio.channels.FileChannel.class);
                java.nio.channels.FileLock lease = mock(java.nio.channels.FileLock.class);
                when(channel.tryLock(1L << 62, 1, false)).thenReturn(pass == 1 ? null : lease);
                StructStat read = pass == 0 ? otherVolume : locked;
                StructStat latest = pass == 3 ? otherVolume : pass == 4 ? populated : locked;
                os.when(() -> Os.fstat(any())).thenReturn(read, locked, latest);
                try (MockedConstruction<android.os.ParcelFileDescriptor.AutoCloseOutputStream> opened =
                             mockConstruction(android.os.ParcelFileDescriptor.AutoCloseOutputStream.class,
                                     (stream, ctor) -> {
                                         assertSame(writer, ctor.arguments().get(0));
                                         when(stream.getChannel()).thenReturn(channel);
                                     })) {
                    SpectrogramStorage.discardEmpty(app, target);
                    assertEquals(1, opened.constructed().size());
                    verify(opened.constructed().get(0)).close();
                    if (pass == 0) verifyNoInteractions(channel);
                    else if (pass == 1) verify(channel).tryLock(1L << 62, 1, false);
                    else verify(lease).close();
                    if (pass < 5) documents.verifyNoInteractions();
                    else documents.verify(() -> DocumentsContract.deleteDocument(resolver, target));
                }
            }
            verify(current, times(3)).close();
        }
    }

    private static StructStat documentStat(long device, long size) throws ReflectiveOperationException {
        StructStat stat = mock(StructStat.class);
        // Android's local test stub does not initialize its platform fields in the constructor.
        for (String name : new String[]{"st_dev", "st_ino", "st_size"}) {
            Field field = StructStat.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(stat, name.equals("st_dev") ? device : name.equals("st_ino") ? 123 : size);
        }
        return stat;
    }

    @Test public void resumeRejectsMissingOrWrongSizedDescriptorButAllowsAnUnknownLength() throws Exception {
        File absent = new File(sandbox.getRoot(), "published.aswf");
        SharedPreferences saved = mock(SharedPreferences.class);
        when(app.getSharedPreferences("published-aswf", 0)).thenReturn(saved);
        when(app.getSharedPreferences("pending-aswf", 0)).thenReturn(mock(SharedPreferences.class));
        when(app.getContentResolver()).thenReturn(resolver);
        String url = "content://test/aswf/1";
        String proof = new org.json.JSONObject().put("device", "A").put("uri", url).put("size", 16L).toString();
        when(saved.getString(absent.getName(), null)).thenReturn(proof);
        List<File> series = Collections.singletonList(absent);
        try (MockedStatic<Uri> uris = mockStatic(Uri.class);
             MockedStatic<SpectrogramDirect> direct = mockStatic(SpectrogramDirect.class)) {
            uris.when(() -> Uri.parse(url)).thenReturn(target);
            assertFalse(SpectrogramStorage.canResume(app, series, "A"));
            verify(resolver).openAssetFileDescriptor(target, "r");
            for (long size : new long[]{0L, 15L, 17L, 16L, AssetFileDescriptor.UNKNOWN_LENGTH}) {
                AssetFileDescriptor descriptor = mock(AssetFileDescriptor.class);
                when(descriptor.getLength()).thenReturn(size);
                when(resolver.openAssetFileDescriptor(target, "r")).thenReturn(descriptor);
                assertEquals("length " + size, size == 16 || size < 0, SpectrogramStorage.canResume(app, series, "A"));
                verify(descriptor).close();
            }
            assertFalse(absent.exists());
            verify(saved, never()).edit();
        }
    }

    @Test public void workingNamesSkipsNullTitlesAndClosesTheDirectoryQuery() throws Exception {
        when(app.getContentResolver()).thenReturn(resolver);
        when(target.getScheme()).thenReturn("content");
        Uri children = mock(Uri.class);
        String path = "content://test/tree/one";
        Method names = SpectrogramStorage.class.getDeclaredMethod("workingNames", Context.class, String.class);
        names.setAccessible(true);
        try (MockedStatic<Uri> uris = mockStatic(Uri.class);
             MockedStatic<DocumentsContract> documents = mockStatic(DocumentsContract.class)) {
            uris.when(() -> Uri.parse(path)).thenReturn(target);
            documents.when(() -> DocumentsContract.getTreeDocumentId(target)).thenReturn("one");
            documents.when(() -> DocumentsContract.buildChildDocumentsUriUsingTree(target, "one")).thenReturn(children);
            Cursor cursor = mock(Cursor.class);
            when(resolver.query(eq(children), any(String[].class), isNull(), isNull(), isNull()))
                    .thenReturn(null, cursor);
            when(cursor.moveToNext()).thenReturn(true, true, true, false);
            when(cursor.isNull(0)).thenReturn(false, true, false);
            when(cursor.getString(0)).thenReturn("Sample.aswf", "sample.aswf");
            assertEquals(Collections.emptySet(), names.invoke(null, app, path));
            assertEquals(Collections.singleton("Sample.aswf"), names.invoke(null, app, path));
            verify(cursor, times(2)).getString(0);
            verify(cursor).close();
        }
    }

    @Test public void metadataLookupIgnoresUnexpectedCursorKeysWithoutDroppingTheRequestedHeader() throws Exception {
        sandbox.newFile("spectrogram-metadata.db");
        when(app.getCacheDir()).thenReturn(sandbox.getRoot());
        when(app.getApplicationContext()).thenReturn(app);
        String key = "content://test/aswf/selected";
        when(target.toString()).thenReturn(key);
        Cursor rows = mock(Cursor.class);
        when(rows.moveToNext()).thenReturn(true, true, false);
        when(rows.getString(0)).thenReturn("content://test/aswf/unrequested", key);
        when(rows.getLong(1)).thenReturn(123L);
        when(rows.getLong(2)).thenReturn(456L);
        when(rows.getInt(3)).thenReturn(8);
        when(rows.getString(4)).thenReturn("sample");
        when(rows.getLong(5)).thenReturn(789L);
        when(rows.getInt(6)).thenReturn(1);
        android.database.sqlite.SQLiteDatabase db = mock(android.database.sqlite.SQLiteDatabase.class);
        when(db.rawQuery(anyString(), org.mockito.AdditionalMatchers.aryEq(new String[]{key}))).thenReturn(rows);
        Field instance = SpectrogramMetadataCache.class.getDeclaredField("instance");
        instance.setAccessible(true);
        assertNull(instance.get(null));
        try (MockedConstruction<SpectrogramMetadataCache> cache = mockConstruction(
                     SpectrogramMetadataCache.class, (helper, ctor) -> when(helper.getWritableDatabase()).thenReturn(db));
             MockedStatic<SpectrogramPicker> picker = mockStatic(SpectrogramPicker.class);
             MockedStatic<android.text.TextUtils> text = mockStatic(android.text.TextUtils.class)) {
            picker.when(() -> SpectrogramPicker.key(target)).thenReturn(target);
            SpectrogramMetadataCache.Document selected = new SpectrogramMetadataCache.Document(target, 123, 456);
            java.util.Map<String, SpectrogramMetadata> found =
                    SpectrogramMetadataCache.lookup(app, Collections.singletonList(selected), false);
            assertEquals(Collections.singleton(key), found.keySet());
            assertEquals("sample", found.get(key).title);
            assertEquals(789, found.get(key).time);
            assertEquals(8, found.get(key).format);
            assertTrue(found.get(key).timedRows);
            verify(rows, times(1)).getString(4);
            verify(rows).close();
        } finally {
            instance.set(null, null);
        }
    }

    @Test public void retainedOrUndeletableConversionsKeepTheReservedNameUntilCleanupSucceeds() throws Exception {
        File conversion = sandbox.newFolder("sample.aswf");
        File bytes = new File(conversion, "payload");
        Files.write(bytes.toPath(), new byte[]{1, 2, 3});
        SharedPreferences origins = mock(SharedPreferences.class);
        SharedPreferences.Editor edit = mock(SharedPreferences.Editor.class);
        when(app.getSharedPreferences("aswf-native", 0)).thenReturn(origins);
        when(origins.edit()).thenReturn(edit);
        when(edit.remove(conversion.getName())).thenReturn(edit);
        try (MockedStatic<SpectrogramCatalog> catalog = mockStatic(SpectrogramCatalog.class);
             MockedStatic<android.util.Log> log = mockStatic(android.util.Log.class)) {
            SpectrogramStorage.abandonConversion(app, conversion);
            verify(origins, never()).edit();
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(bytes.toPath()));
            assertTrue(bytes.delete());
            catalog.when(() -> SpectrogramCatalog.retained(conversion)).thenReturn(true, false);
            SpectrogramStorage.abandonConversion(app, conversion);
            assertTrue(conversion.exists());
            verify(origins, never()).edit();
            SpectrogramStorage.abandonConversion(app, conversion);
            assertFalse(conversion.exists());
            verify(edit).remove("sample.aswf");
            verify(edit).apply();
        }
    }

    @Test public void abandonedRecoveryCannotRemoveStagingWhileTheTargetIsRetained() throws Exception {
        File stage = sandbox.newFile("recovered.aswf.recovering");
        File destination = sandbox.newFile("recovered.aswf");
        Files.write(stage.toPath(), new byte[]{1, 2});
        Files.write(destination.toPath(), new byte[]{3});
        try (MockedStatic<SpectrogramCatalog> catalog = mockStatic(SpectrogramCatalog.class)) {
            catalog.when(() -> SpectrogramCatalog.recoveryTarget(app, stage)).thenReturn(destination);
            catalog.when(() -> SpectrogramCatalog.retained(destination)).thenReturn(true);
            SpectrogramStorage.abandonRecovery(app, stage);
            catalog.verify(() -> SpectrogramCatalog.retained(destination));
            assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(stage.toPath()));
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(destination.toPath()));
            verifyNoInteractions(app);
        }
    }

    @Test public void missingProviderLabelUsesTxtFallbackOnlyWhenNoNameIsAvailable() {
        when(target.getScheme()).thenReturn("content");
        DocumentFile file = mock(DocumentFile.class);
        when(file.getName()).thenReturn(null, "sample.txt");
        try (MockedStatic<DocumentFile> documents = mockStatic(DocumentFile.class)) {
            documents.when(() -> DocumentFile.fromSingleUri(app, target)).thenReturn(file);
            assertEquals("Atom Spectra.txt", SpectrogramStorage.displayName(app, target));
            assertEquals("sample.txt", SpectrogramStorage.displayName(app, target));
        }
    }

    @Test public void copyChecksActualStreamSizeAndSpaceAfterTheFirstWrite() throws Exception {
        when(app.getFilesDir()).thenReturn(sandbox.getRoot());
        when(app.getContentResolver()).thenReturn(resolver);
        when(app.getString(R.string.spg_disk)).thenReturn("low space");
        when(target.getScheme()).thenReturn("content");
        SharedPreferences nativeFiles = mock(SharedPreferences.class);
        when(nativeFiles.edit()).thenReturn(mock(SharedPreferences.Editor.class));
        when(app.getSharedPreferences("aswf-native", 0)).thenReturn(nativeFiles);
        DocumentFile document = mock(DocumentFile.class);
        long declared = 1L << 20;
        when(document.length()).thenReturn(declared);
        byte[] bytes = new byte[(int) declared];
        bytes[0] = 3;
        bytes[bytes.length - 1] = 7;
        File input = sandbox.newFile("source.bin");
        Files.write(input.toPath(), bytes);
        File tmp = new File(sandbox.getRoot(), "spectrogram-import");
        List<Long> progress = new ArrayList<>();
        Field initialized = SpectrogramStorage.class.getDeclaredField("initialized");
        initialized.setAccessible(true);
        Field application = SpectrogramStorage.class.getDeclaredField("app");
        application.setAccessible(true);
        Object previous = application.get(null);
        boolean ready = initialized.getBoolean(null);
        try (MockedStatic<SpectrogramCatalog> catalog = mockStatic(SpectrogramCatalog.class);
             MockedStatic<SpectrogramDirect> direct = mockStatic(SpectrogramDirect.class);
             MockedStatic<DocumentFile> documents = mockStatic(DocumentFile.class);
             MockedStatic<Os> os = mockStatic(Os.class);
             MockedStatic<OsConstants> constants = mockStatic(OsConstants.class);
             MockedConstruction<StatFs> stats = mockConstruction(StatFs.class, (fs, creation) -> {
                 long free = 32L << 20;
                 when(fs.getAvailableBytes()).thenReturn(free, creation.getCount() == 1 ? 0L : free);
             })) {
            documents.when(() -> DocumentFile.fromSingleUri(app, target)).thenReturn(document);
            direct.when(() -> SpectrogramDirect.reserveRead(target)).thenReturn((java.io.Closeable) () -> {});
            when(resolver.openInputStream(target)).thenReturn(new ByteArrayInputStream(bytes),
                    new ByteArrayInputStream(new byte[]{1, 2, 3}));
            IOException disk = assertThrows(IOException.class, () ->
                    SpectrogramStorage.copy(app, target, new CancellationToken(), progress::add));
            assertEquals("low space", disk.getMessage());
            assertTrue(progress.isEmpty());
            assertArrayEquals(new String[0], tmp.list());
            IOException shortRead = assertThrows(IOException.class, () ->
                    SpectrogramStorage.copy(app, target, new CancellationToken(), progress::add));
            assertEquals("Incomplete document", shortRead.getMessage());
            assertEquals(Collections.singletonList(3L), progress);
            assertArrayEquals(new String[0], tmp.list());

            // A stream backed by a pipe, or a stale stat size, cannot authorize preallocation.
            when(resolver.openInputStream(target)).thenAnswer(call -> new FileInputStream(input));
            StructStat stat = mock(StructStat.class);
            os.when(() -> Os.fstat(any())).thenReturn(stat);
            constants.when(() -> OsConstants.S_ISREG(stat.st_mode)).thenReturn(false, true);
            for (int pass = 0; pass < 2; pass++) {
                progress.clear();
                File copy = SpectrogramStorage.copy(app, target, new CancellationToken(), progress::add);
                assertArrayEquals(bytes, Files.readAllBytes(copy.toPath()));
                assertTrue(copy.delete());
                assertFalse(progress.isEmpty());
            }
            os.verify(() -> Os.fstat(any()), times(2));
            os.verify(() -> Os.posix_fallocate(any(), anyLong(), anyLong()), never());
            assertArrayEquals(bytes, Files.readAllBytes(input.toPath()));
        } finally {
            application.set(null, previous);
            initialized.setBoolean(null, ready);
        }
    }
}
