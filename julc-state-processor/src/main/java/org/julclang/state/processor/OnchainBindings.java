package org.julclang.state.processor;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.TreeScanner;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.QualifiedNameable;
import javax.lang.model.element.TypeElement;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ADR-0026 D3a (r9): the mark of a contract lowered for the Aiken backend, {@code @OnchainBinding(backend = "aiken",
 * sha256 = "<hex>")} ({@code org.julclang.state.api.OnchainBinding}), read through javac's model, never from the
 * Javadoc. The mark alone selects the Aiken backend, and every host that would build a contract with JuLC refuses a
 * marked one (JSC1405): {@link JoustGenerators#generate(javax.annotation.processing.ProcessingEnvironment, TypeElement,
 * JoustGenerators.Options)} and the processor.
 * <p>
 * Conservative: any annotation named {@code OnchainBinding} on the contract counts as a mark, so one that is not
 * julc-state-api's (or that javac could not resolve) is refused instead of being ignored; so does one inside a
 * repeatable container (an annotation whose {@code value()} holds annotations named {@code OnchainBinding}: #230 r5 D21).
 * <p>
 * The annotation is source-retained: a contract read from a class file cannot show whether it was marked, so JOUST
 * generates only from source ({@link #fromSource}; D17). And JuLC, an external release, compiles every validator it
 * finds against the contracts it references, so JOUST also refuses any class JuLC would compile (a validator, an
 * on-chain library or an unmarked contract) that refers to a marked contract ({@link #references}; D16).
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

    /**
     * The mark {@code type} carries: its own annotations named {@code OnchainBinding}, and those inside a repeatable
     * container among them (julc-state-api's annotation is neither inherited nor repeatable; another one may be).
     */
    public static Mark read(TypeElement type) {
        var marks = new ArrayList<AnnotationMirror>();
        for (AnnotationMirror m : type.getAnnotationMirrors()) {
            if (named(m)) {
                marks.add(m);
                continue;
            }
            // A repeatable container: value() is an array of annotations; count those named OnchainBinding (D21).
            for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : m.getElementValues().entrySet()) {
                if (!v.getKey().getSimpleName().contentEquals("value") || !(v.getValue().getValue() instanceof List<?> items)) continue;
                for (Object item : items) {
                    if (item instanceof AnnotationValue av && av.getValue() instanceof AnnotationMirror inner && named(inner)) marks.add(inner);
                }
            }
        }
        if (marks.isEmpty()) return Mark.NONE;
        AnnotationMirror m = marks.get(0);
        String backend = null, sha = null;
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : m.getElementValues().entrySet()) {
            Object value = v.getValue().getValue();
            String s = value instanceof String str ? str : null;
            String member = v.getKey().getSimpleName().toString();
            if (member.equals("backend")) backend = s;
            else if (member.equals("sha256")) sha = s;
        }
        return new Mark(marks.size(), qualifiedName(m), backend, sha);
    }

    private static boolean named(AnnotationMirror m) {
        Element e = m.getAnnotationType().asElement();
        return e.getSimpleName().contentEquals("OnchainBinding") || qualifiedName(m).equals(ANNOTATION);
    }

    private static String qualifiedName(AnnotationMirror m) {
        Element e = m.getAnnotationType().asElement();
        return e instanceof QualifiedNameable q ? q.getQualifiedName().toString() : e.getSimpleName().toString();
    }

    // ------------------------------------------------------------------ D17: only from source

    /**
     * Whether {@code type} was read from source. The mark is source-retained, so a contract read from a class file
     * (for example {@code -proc:only} over compiled classes) cannot show whether it was marked: JOUST refuses to
     * generate from one (JSC1405), whatever the backend.
     */
    public static boolean fromSource(ProcessingEnvironment env, TypeElement type) {
        Element top = type;
        while (top.getEnclosingElement() != null && !(top.getEnclosingElement() instanceof PackageElement)) top = top.getEnclosingElement();
        FileObject f;
        try {
            f = env.getElementUtils().getFileObjectOf(top);
        } catch (UnsupportedOperationException e) {
            return false;
        }
        return f instanceof JavaFileObject j && j.getKind() == JavaFileObject.Kind.SOURCE;
    }

    /** The JSC1405 message for a contract read from a class file. */
    public static String binaryMessage(TypeElement type) {
        return "error[JSC1405]: " + type.getQualifiedName() + " was read from a class file, not from source: its"
                + " @OnchainBinding is source-retained, so whether it was lowered for the Aiken backend cannot be known;"
                + " JOUST generates only from a contract's source (ADR-0026 D3a)";
    }

    // ------------------------------------------------------------------ D16: no JuLC class refers to a marked contract

    /** The package of JuLC's validator annotations ({@code @MultiValidator}, {@code @SpendingValidator}, ...). */
    static final String JULC_ANNOTATIONS = "org.julclang.stdlib.annotation.";

    /**
     * Whether JuLC would compile {@code type}: a validator (an annotation of JuLC's whose name ends in {@code Validator}),
     * an on-chain library, or a state contract (JuLC reads one as an on-chain library); never a marked contract.
     */
    public static boolean julcCompiles(TypeElement type) {
        if (read(type).present()) return false;
        for (AnnotationMirror m : type.getAnnotationMirrors()) {
            String n = qualifiedName(m);
            if (n.startsWith(JULC_ANNOTATIONS) && (n.endsWith("Validator") || n.equals(JULC_ANNOTATIONS + "OnchainLibrary"))) return true;
            if (n.equals(ContractReader.STATE_CONTRACT)) return true;
        }
        return false;
    }

    /**
     * The marked contracts among {@code marked} that the compilation unit {@code cu} refers to, by name: a qualified name
     * (in an import or the code), or the simple name where it resolves to the contract (the unit's own package, a
     * single-type import of it, an on-demand import of its package, a static import from it). Syntactic and conservative:
     * a unit that names a marked contract this way is refused even where the name might, through scoping, mean another
     * type; transitive references are caught where they are written (the class that names the contract is refused).
     */
    public static List<TypeElement> references(CompilationUnitTree cu, Collection<TypeElement> marked) {
        Set<String> simple = new HashSet<>(), selects = new HashSet<>();
        Set<String> singleImports = new HashSet<>(), onDemand = new HashSet<>();
        for (ImportTree i : cu.getImports()) {
            String q = i.getQualifiedIdentifier().toString();
            if (q.endsWith(".*")) onDemand.add(q.substring(0, q.length() - 2));
            else singleImports.add(q);
        }
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void unused) {
                simple.add(node.getName().toString());
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                selects.add(node.toString());
                simple.add(node.getIdentifier().toString());
                return super.visitMemberSelect(node, unused);
            }
        }.scan(cu, null);
        String pkg = cu.getPackageName() == null ? "" : cu.getPackageName().toString();
        var out = new ArrayList<TypeElement>();
        for (TypeElement c : marked) {
            String q = c.getQualifiedName().toString(), s = c.getSimpleName().toString();
            String cpkg = q.contains(".") ? q.substring(0, q.lastIndexOf('.')) : "";
            boolean qualified = selects.stream().anyMatch(x -> x.equals(q) || x.startsWith(q + "."));
            boolean shadowed = singleImports.stream().anyMatch(i -> i.endsWith("." + s) && !i.equals(q));
            boolean visible = pkg.equals(cpkg) || singleImports.contains(q) || onDemand.contains(cpkg) || onDemand.contains(q)
                    || singleImports.stream().anyMatch(i -> i.startsWith(q + "."));
            if (qualified || (simple.contains(s) && visible && !shadowed)) out.add(c);
        }
        return out;
    }

    /** The JSC1405 message for a class JuLC would compile that refers to marked contracts. */
    public static String referenceMessage(TypeElement type, List<TypeElement> contracts) {
        return "error[JSC1405]: " + type.getQualifiedName() + " would be compiled by JuLC, but it refers to "
                + contracts.stream().map(c -> c.getQualifiedName().toString()).sorted().toList()
                + ", lowered for the Aiken backend (@OnchainBinding): JuLC never compiles a marked contract (ADR-0026 D3a);"
                + " a stale validator source? Remove it, or regenerate the contract with onchain = julc";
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
