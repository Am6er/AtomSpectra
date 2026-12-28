package aswf;

import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

import static org.junit.Assert.*;

/** Closing a POSIX reader must not release the active writer's process-wide lock. */
public class LiveFilesDeviceTest {
    @Test public void concurrentReadersReuseIdleHandlesUntilWriterCloses() throws Exception {
        File root = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();
        File file = File.createTempFile("aswf-handles", ".aswf", root);
        try {
            String path = file.getPath();
            String alias = new File(new File(root, "."), file.getName()).getPath();
            RandomAccessFile idle;
            try (LiveFiles writer = LiveFiles.open(file, false);
                 LiveFiles.Input held = new LiveFiles.Input(alias)) {
                writer.channel.write(ByteBuffer.wrap(new byte[]{37, 89}));
                assertEquals(37, held.get().read());
                LiveFiles.Input first = new LiveFiles.Input(path);
                try {
                    idle = first.get();
                    assertNotSame(idle, held.get());
                    assertEquals(37, idle.read());
                } finally {
                    first.close();
                    first.close();
                }
                try {
                    first.get();
                    fail("Closed lease must not grant access to the recycled descriptor");
                } catch (IOException expected) {
                    assertTrue(expected.getMessage().contains("closed"));
                }
                try (LiveFiles.Input next = new LiveFiles.Input(alias)) {
                    assertSame(idle, next.get());
                    assertEquals(0, next.get().getFilePointer());
                    assertEquals(37, next.get().read());
                    assertEquals(89, held.get().read());
                }
                assertTrue(idle.getChannel().isOpen());
                try (LiveFiles duplicate = LiveFiles.open(new File(alias), false)) {
                    fail("A path alias must not permit a second writer");
                } catch (IOException expected) {
                    assertTrue(expected.getMessage().contains("lock"));
                }
            }
            assertFalse(idle.getChannel().isOpen());
            try (LiveFiles.Input reader = new LiveFiles.Input(path);
                 LiveFiles reopened = LiveFiles.open(file, false)) {
                assertEquals(2, reopened.channel.size());
                reopened.close();
                assertEquals(37, reader.get().read());
            }
        } finally {
            assertTrue(file.delete());
        }
    }
}
