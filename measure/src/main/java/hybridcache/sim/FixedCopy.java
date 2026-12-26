package hybridcache.sim;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The fixed copy of the program for the 40 runs (D19, check f). {@code measure/make_fixed_copy.py} builds the program
 * from a clean commit, copies it to a folder outside the repository and writes {@value #MANIFEST} there: the commit,
 * and the SHA-256 of every jar. Each run reads it, checks every jar, and refuses to start if anything differs or if
 * the commit is not the expected one.
 */
final class FixedCopy {
    static final String MANIFEST = "M6-MANIFEST.txt";

    private FixedCopy() {
    }

    /** The folder of the running program: the parent of its {@code lib} folder. */
    static Path home() {
        try {
            Path jar = Path.of(M6Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.getParent().getParent();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Returns the commit of the copy, after checking it. */
    static String verify(Path home, String expectedCommit) {
        Path manifest = home.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest)) {
            throw new IllegalStateException("no " + MANIFEST + " in " + home + ": this is not the fixed copy");
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(manifest);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (lines.isEmpty() || !lines.getFirst().startsWith("commit ")) {
            throw new IllegalStateException(MANIFEST + " has no commit line");
        }
        String commit = lines.getFirst().substring("commit ".length()).trim();
        if (commit.endsWith("-dirty") || commit.isEmpty()) {
            throw new IllegalStateException("the copy was built from an uncommitted version: " + commit);
        }
        if (!commit.equals(expectedCommit)) {
            throw new IllegalStateException("the copy is of commit " + commit + ", not of the expected " + expectedCommit);
        }
        Map<String, String> listed = new TreeMap<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] parts = line.trim().split("\\s+");
            if (parts.length != 3 || !parts[0].equals("sha256")) {
                throw new IllegalStateException("bad line in " + MANIFEST + ": " + line);
            }
            if (listed.put(parts[2], parts[1]) != null) { // after the attack at the end of M6: a file listed twice
                throw new IllegalStateException(MANIFEST + " lists " + parts[2] + " twice");
            }
        }
        Map<String, String> found = new TreeMap<>();
        try (Stream<Path> jars = Files.list(home.resolve("lib"))) {
            for (Path jar : jars.toList()) {
                found.put(jar.getFileName().toString(), sha256(jar));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!found.equals(listed)) {
            throw new IllegalStateException("the jars of " + home + " do not match " + MANIFEST + " (commit " + commit + ")");
        }
        return commit;
    }

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
