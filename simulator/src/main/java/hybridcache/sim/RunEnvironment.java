package hybridcache.sim;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

/** Records what produced a run: arguments, commit, Java version, machine and wall time (brief Section 7). */
final class RunEnvironment {
    private RunEnvironment() {
    }

    static String describe(String[] args, double wallSeconds) {
        return String.format(Locale.ROOT,
                "{\"args\":\"%s\",\"commit\":\"%s\",\"java\":\"%s\",\"os\":\"%s\",\"cpus\":%d,\"maxHeapMb\":%d,"
                        + "\"finishedAt\":\"%s\",\"wallSeconds\":%.1f}",
                String.join(" ", args).replace("\"", "'"), commit(), System.getProperty("java.version"),
                System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() >> 20,
                Instant.now(), wallSeconds);
    }

    private static String commit() {
        try {
            Process p = new ProcessBuilder("git", "describe", "--always", "--dirty").redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            return p.waitFor() == 0 ? out : "unknown";
        } catch (IOException e) {
            return "unknown (" + e.getMessage() + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "unknown (interrupted)";
        }
    }
}
