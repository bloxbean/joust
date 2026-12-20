package org.julclang.state.processor;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a generated contract's Javadoc says about its on-chain backend (ADR-0026 D3a, I7), read the same way by every
 * host: the processor, the JVM toolchain and the Wasm engine's toolchain. Backend-neutral on purpose: it names no Aiken
 * class and runs nothing, so the engine's JuLC-only build can refuse a contract lowered for Aiken without reaching the
 * Aiken backend (the Web Image's {@code -H:AbortOnTypeReachable} patterns; reviews C11/R14 on #242).
 * <p>
 * The Javadoc is read as words (review C19 on #242): comment decoration ({@code *}, {@code ///}) and every run of
 * whitespace, line breaks included, count as one space, so a reflowed marker is still the marker. And it fails closed
 * (review C21): a Javadoc with any trace of the marker ({@code Built with the Aiken}, {@code binding sha256}) that is not
 * exactly one well-formed marker with a full 64-hex digest is {@link Marker.State#MALFORMED}: it is marked (a JuLC build
 * refuses it), and it has no binding hash (an Aiken build refuses it, JSC1405).
 */
public final class OnchainMarker {
    private OnchainMarker() {
    }

    /**
     * The words before the binding's SHA-256 in a contract lowered for Aiken: julc-state-dsl's {@code JscV2.AIKEN_MARKER}
     * (the processor does not depend on the dsl; {@code AikenBackendTest} keeps the two equal).
     */
    public static final String AIKEN_MARKER = "Built with the Aiken on-chain backend (ADR-0026 D3a), binding sha256:";

    /** The marker and its digest, on the normalised text: one full lower-case 64-hex token, nothing glued to it. */
    private static final Pattern MARKER = Pattern.compile(Pattern.quote(AIKEN_MARKER) + " ?([0-9a-f]{64})(?![0-9A-Za-z_])");

    /** Any trace of the marker, in any case: each one must belong to the one well-formed marker. */
    private static final Pattern TRACE_BUILT = Pattern.compile("(?i)built with the aiken");
    private static final Pattern TRACE_SHA = Pattern.compile("(?i)binding sha256");

    /**
     * The provenance line julc-state-dsl writes into a generated contract's Javadoc ({@code GENERATED from X.jsc by
     * julc-state-dsl}), on the normalised text: a contract generated from a {@code .jsc} file.
     */
    private static final Pattern DSL_PROVENANCE = Pattern.compile("GENERATED from \\S+\\.jsc by julc-state-dsl");

    /** The JSC code of a contract whose marker or binding does not fit the build. */
    public static final String BINDING = "JSC1405";

    /**
     * What a Javadoc says about the Aiken backend.
     *
     * @param state   none, one well-formed marker, or a trace of one that is not exactly that
     * @param sha256  the binding's SHA-256 (lower case) when {@code WELL_FORMED}, else ""
     * @param problem why it is {@code MALFORMED}, else null
     */
    public record Marker(State state, String sha256, String problem) {
        public enum State { NONE, WELL_FORMED, MALFORMED }

        /** Whether the contract was lowered for Aiken, or says so in any way (a malformed marker included). */
        public boolean marked() {
            return state != State.NONE;
        }
    }

    /**
     * The Javadoc {@code doc} as words: line decoration removed ({@code /**}, a leading {@code *} or {@code ///}, a closing
     * {@code *}{@code /}), then every run of whitespace one space. javac's {@code getDocComment} already strips the
     * decoration of a block or a Markdown comment; this makes the reading independent of how the comment was wrapped.
     */
    public static String normalize(String doc) {
        if (doc == null) return null;
        var out = new StringBuilder();
        for (String line : doc.split("\\R", -1)) {
            String l = line.strip();
            if (l.startsWith("/**")) l = l.substring(3);
            else if (l.startsWith("///")) l = l.substring(3);
            else if (l.startsWith("*") && !l.startsWith("*/")) l = l.substring(1);
            if (l.endsWith("*/")) l = l.substring(0, l.length() - 2);
            out.append(l).append(' ');
        }
        return out.toString().replaceAll("\\s+", " ").strip();
    }

    /** The marker in the Javadoc {@code doc} (see the class comment). */
    public static Marker parse(String doc) {
        String text = normalize(doc);
        if (text == null) return new Marker(Marker.State.NONE, "", null);
        int built = count(TRACE_BUILT, text), sha = count(TRACE_SHA, text);
        if (built == 0 && sha == 0) return new Marker(Marker.State.NONE, "", null);
        Matcher m = MARKER.matcher(text);
        int found = 0;
        String digest = "";
        while (m.find()) {
            found++;
            digest = m.group(1);
        }
        if (found == 1 && built == 1 && sha == 1) return new Marker(Marker.State.WELL_FORMED, digest, null);
        String problem = found > 1 || built > 1 || sha > 1
                ? "it carries more than one Aiken marker: generateJsc writes exactly one"
                : "its Aiken marker is not \"" + AIKEN_MARKER + " <64 lower-case hex digits>\"";
        return new Marker(Marker.State.MALFORMED, "", problem);
    }

    private static int count(Pattern p, String text) {
        Matcher m = p.matcher(text);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    /** Whether the Javadoc {@code doc} carries the Aiken marker, well-formed or not ({@link Marker#marked}). */
    public static boolean marked(String doc) {
        return parse(doc).marked();
    }

    /** The binding SHA-256 of the one well-formed marker in {@code doc}, lower case; "" otherwise. */
    public static String markerSha256(String doc) {
        return parse(doc).sha256();
    }

    /** Whether the Javadoc {@code doc} says julc-state-dsl generated the contract from a {@code .jsc} file. */
    public static boolean dslGenerated(String doc) {
        String text = normalize(doc);
        return text != null && DSL_PROVENANCE.matcher(text).find();
    }

    /**
     * Why a JuLC build refuses a contract whose Javadoc is {@code doc}, or null when it does not: a contract lowered for
     * Aiken (its Java carries the marker, or any trace of one) never builds with JuLC, whichever host builds it (ADR-0026
     * I7: the processor refuses it in a julc build; reviews C11/R14, C19 on #242).
     */
    public static String julcRefusal(String doc, String fqcn) {
        Marker m = parse(doc);
        if (!m.marked()) return null;
        return fqcn + " carries the Aiken marker (it was lowered for the Aiken backend"
                + (m.problem() == null ? "" : "; " + m.problem()) + "), but this build compiles validators with JuLC: its Java is"
                + " output of generateJsc with onchain = aiken; build it with onchain = aiken, or regenerate it with onchain = julc";
    }

    /**
     * {@code type}'s Javadoc in {@code env}: the comment javac associates with the declaration, in every host (review C24
     * on #242: no reading of the source text around it).
     */
    public static String docComment(ProcessingEnvironment env, TypeElement type) {
        return env.getElementUtils().getDocComment(type);
    }
}
