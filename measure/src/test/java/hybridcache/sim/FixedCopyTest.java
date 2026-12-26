package hybridcache.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** D19, check f: a run starts only from the fixed copy of the expected commit, with every jar as built. */
class FixedCopyTest {
    @TempDir
    Path home;

    @BeforeEach
    void copy() throws IOException {
        Files.createDirectories(home.resolve("lib"));
        Files.writeString(home.resolve("lib/measure.jar"), "measure classes");
        Files.writeString(home.resolve("lib/lucene-core-10.6.1.jar"), "lucene classes");
        writeManifest("abc1234");
    }

    void writeManifest(String commit) throws IOException {
        Files.writeString(home.resolve(FixedCopy.MANIFEST), "commit " + commit + "\n"
                + "sha256 " + FixedCopy.sha256(home.resolve("lib/lucene-core-10.6.1.jar")) + " lucene-core-10.6.1.jar\n"
                + "sha256 " + FixedCopy.sha256(home.resolve("lib/measure.jar")) + " measure.jar\n");
    }

    @Test
    void theCopyOfTheExpectedCommitIsAccepted() {
        assertEquals("abc1234", FixedCopy.verify(home, "abc1234"));
    }

    @Test
    void anotherCommitIsRefused() {
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "def5678"));
    }

    @Test
    void anUncommittedBuildIsRefused() throws IOException {
        writeManifest("abc1234-dirty");
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234-dirty"));
    }

    @Test
    void aChangedJarIsRefused() throws IOException {
        Files.writeString(home.resolve("lib/measure.jar"), "measure classes, written during the night");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
        assertTrue(e.getMessage().contains("do not match"));
    }

    @Test
    void anAddedOrMissingJarIsRefused() throws IOException {
        Files.writeString(home.resolve("lib/extra.jar"), "x");
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
        Files.delete(home.resolve("lib/extra.jar"));
        Files.delete(home.resolve("lib/measure.jar"));
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
    }

    @Test
    void noManifestIsRefused() throws IOException {
        Files.delete(home.resolve(FixedCopy.MANIFEST));
        assertThrows(IllegalStateException.class, () -> FixedCopy.verify(home, "abc1234"));
    }
}
