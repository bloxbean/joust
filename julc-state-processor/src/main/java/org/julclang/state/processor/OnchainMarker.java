package org.julclang.state.processor;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a generated contract's Javadoc says about its on-chain backend (ADR-0026 D3a, I7), read the same way by every
 * host: the processor, the JVM toolchain and the Wasm engine's toolchain. Backend-neutral on purpose: it names no Aiken
 * class and runs nothing, so the engine's JuLC-only build can refuse a contract lowered for Aiken without reaching the
 * Aiken backend (the Web Image's {@code -H:AbortOnTypeReachable} patterns; reviews C11/R14 on #242).
 */
public final class OnchainMarker {
    private OnchainMarker() {
    }

    /**
     * The words before the binding's SHA-256 in a contract lowered for Aiken: julc-state-dsl's {@code JscV2.AIKEN_MARKER}
     * (the processor does not depend on the dsl; {@code AikenBackendTest} keeps the two equal).
     */
    public static final String AIKEN_MARKER = "Built with the Aiken on-chain backend (ADR-0026 D3a), binding sha256:";

    /** The marker with its value (the binding's SHA-256, or whatever follows it). */
    private static final Pattern MARKER = Pattern.compile(Pattern.quote(AIKEN_MARKER) + "\\s*([0-9a-fA-F]*)");

    /**
     * The provenance line julc-state-dsl writes into a generated contract's Javadoc ({@code GENERATED from X.jsc by
     * julc-state-dsl}): a contract generated from a {@code .jsc} file.
     */
    private static final Pattern DSL_PROVENANCE = Pattern.compile("GENERATED from \\S+\\.jsc by julc-state-dsl");

    /** The JSC code of a contract whose marker or binding does not fit the build. */
    public static final String BINDING = "JSC1405";

    /** Whether the Javadoc {@code doc} carries the Aiken marker (its value may still be malformed). */
    public static boolean marked(String doc) {
        return doc != null && doc.contains(AIKEN_MARKER);
    }

    /** The binding SHA-256 the marker in {@code doc} carries, lower case ("" when it carries none). */
    public static String markerSha256(String doc) {
        if (doc == null) return "";
        Matcher m = MARKER.matcher(doc);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : "";
    }

    /** Whether the Javadoc {@code doc} says julc-state-dsl generated the contract from a {@code .jsc} file. */
    public static boolean dslGenerated(String doc) {
        return doc != null && DSL_PROVENANCE.matcher(doc).find();
    }

    /**
     * Why a JuLC build refuses a contract whose Javadoc is {@code doc}, or null when it does not: a contract lowered for
     * Aiken (its Java carries the marker) never builds with JuLC, whichever host builds it (ADR-0026 I7: the processor
     * refuses it in a julc build; reviews C11/R14 on #242).
     */
    public static String julcRefusal(String doc, String fqcn) {
        if (!marked(doc)) return null;
        return fqcn + " carries the Aiken marker (it was lowered for the Aiken backend), but this build compiles validators with JuLC:"
                + " its Java is output of generateJsc with onchain = aiken; build it with onchain = aiken, or regenerate it with"
                + " onchain = julc";
    }

    /**
     * A host whose model may keep no comments: it gives a declaration's own documentation itself (the toolchain reads it
     * from the source; review C15 on #242). The processor's javac keeps them.
     */
    public interface DocSource {
        String docComment(javax.lang.model.element.Element e);
    }

    /** {@code type}'s Javadoc in {@code env}: the host's own reading when it gives one ({@link DocSource}), else javac's. */
    public static String docComment(ProcessingEnvironment env, TypeElement type) {
        return env instanceof DocSource d ? d.docComment(type) : env.getElementUtils().getDocComment(type);
    }
}
