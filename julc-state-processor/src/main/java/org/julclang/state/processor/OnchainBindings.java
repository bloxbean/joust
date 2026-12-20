package org.julclang.state.processor;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.QualifiedNameable;
import javax.lang.model.element.TypeElement;
import java.util.Map;

/**
 * ADR-0026 D3a (r9): the mark of a contract lowered for the Aiken backend, {@code @OnchainBinding(backend = "aiken",
 * sha256 = "<hex>")} ({@code org.julclang.state.api.OnchainBinding}), read through javac's model, never from the
 * Javadoc. The mark alone selects the Aiken backend, and every host that would build a contract with JuLC refuses a
 * marked one (JSC1405): {@link JoustGenerators#generate(javax.annotation.processing.ProcessingEnvironment, TypeElement,
 * JoustGenerators.Options)} and the processor.
 * <p>
 * Conservative: any annotation named {@code OnchainBinding} on the contract counts as a mark, so one that is not
 * julc-state-api's (or that javac could not resolve) is refused instead of being ignored.
 */
public final class OnchainBindings {

    private OnchainBindings() {
    }

    /** The annotation's qualified name. */
    public static final String ANNOTATION = "org.julclang.state.api.OnchainBinding";

    /** The only backend a mark may name. */
    public static final String AIKEN = "aiken";

    /**
     * What {@code type} carries: the number of {@code OnchainBinding} annotations, the first one's qualified type name
     * and values (null where it has none).
     */
    public record Mark(int count, String type, String backend, String sha256) {
        static final Mark NONE = new Mark(0, null, null, null);

        /** Whether the contract carries a mark (well formed or not). */
        public boolean present() {
            return count > 0;
        }

        /** Why the mark is not a well-formed Aiken mark; null when it is (or when there is none). */
        public String problem() {
            if (count == 0) return null;
            if (count > 1) return "appears " + count + " times (it may appear once)";
            if (!ANNOTATION.equals(type)) return "is " + show(type) + ", not " + ANNOTATION;
            if (!AIKEN.equals(backend)) return "names the backend " + show(backend) + " (the only one is \"" + AIKEN + "\")";
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                return "carries the digest " + show(sha256) + ", not a SHA-256 of exactly 64 lower-case hex characters";
            }
            return null;
        }
    }

    /** The mark {@code type} carries (its own annotations only: the annotation is neither inherited nor repeatable). */
    public static Mark read(TypeElement type) {
        int count = 0;
        String name = null, backend = null, sha = null;
        for (AnnotationMirror m : type.getAnnotationMirrors()) {
            Element e = m.getAnnotationType().asElement();
            String simple = e.getSimpleName().toString();
            String qualified = e instanceof QualifiedNameable q ? q.getQualifiedName().toString() : simple;
            if (!simple.equals("OnchainBinding") && !qualified.equals(ANNOTATION)) continue;
            if (count++ > 0) continue;
            name = qualified;
            for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : m.getElementValues().entrySet()) {
                Object value = v.getValue().getValue();
                String s = value instanceof String str ? str : null;
                String member = v.getKey().getSimpleName().toString();
                if (member.equals("backend")) backend = s;
                else if (member.equals("sha256")) sha = s;
            }
        }
        return count == 0 ? Mark.NONE : new Mark(count, name, backend, sha);
    }

    /** {@code s} quoted, with every character outside printable ASCII escaped (so an invisible one shows). */
    static String show(String s) {
        if (s == null) return "(none)";
        var b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c >= 0x20 && c < 0x7f && c != '"' && c != '\\') b.append(c);
            else b.append(String.format("\\u%04x", (int) c));
        }
        return b.append('"').toString();
    }
}
