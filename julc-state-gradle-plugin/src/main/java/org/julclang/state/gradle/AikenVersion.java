package org.julclang.state.gradle;

import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/**
 * ADR-0026 D5 (#234 review C2): the Aiken compiler's answer to {@code --version}, stripped, from a run that exits 0 within
 * {@link #SECONDS}; otherwise {@link #UNUSABLE} and why. A compileJava input (with the binary itself): the processor
 * checks it against the pin (JSC1401). A value source, so that the configuration cache runs it again to check its entry.
 * {@code gradle/joust-aiken.gradle} (the JOUST build's own modules) runs the same probe.
 */
public abstract class AikenVersion implements ValueSource<String, AikenVersion.Params> {
    static final String UNUSABLE = "unusable: ";
    static final int SECONDS = 30;

    public interface Params extends ValueSourceParameters {
        Property<String> getBinary();
    }

    @Override
    public String obtain() {
        return probe(getParameters().getBinary().get());
    }

    /** {@code binary --version}'s answer, or {@link #UNUSABLE} and why (missing, not executable, timed out, failed). */
    static String probe(String binary) {
        File log = null;
        try {
            log = File.createTempFile("joust-aiken-version", ".txt");
            Process p = new ProcessBuilder(binary, "--version").redirectErrorStream(true)
                    .redirectOutput(log).redirectInput(ProcessBuilder.Redirect.from(new File(
                            System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null")))
                    .start();
            if (!p.waitFor(SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return UNUSABLE + "no answer to --version within " + SECONDS + " s";
            }
            String out = Files.readString(log.toPath(), StandardCharsets.UTF_8).strip();
            if (p.exitValue() != 0) return UNUSABLE + "--version exited with " + p.exitValue() + (out.isEmpty() ? "" : ": " + out);
            return out;
        } catch (IOException e) {
            return UNUSABLE + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return UNUSABLE + "interrupted";
        } finally {
            if (log != null) log.delete();
        }
    }
}
