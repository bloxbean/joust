package org.julclang.state.processor;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.QualifiedNameable;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ADR-0026 D3a (r9): the mark of a contract lowered for the Aiken backend, {@code @OnchainBinding(backend = "aiken",
 * sha256 = "<hex>")} ({@code org.julclang.state.api.OnchainBinding}), read through javac's model, never from the
 * Javadoc. Only a direct mark of julc-state-api's annotation on a {@code @StateContract} selects the Aiken backend, and
 * every host that would build a contract with JuLC refuses a marked one (JSC1405).
 * <p>
 * Conservative refusal: any annotation named {@code OnchainBinding} on a type counts as a mark (one that is not
 * julc-state-api's, or that javac could not resolve, is refused instead of being ignored), and so do those inside a
 * genuine repeatable container: an annotation whose {@code value()} holds them and whose element type declares
 * {@code @Repeatable} naming that container (#230 r6 D27; an ordinary annotation array is not a container).
 * <p>
 * The annotation is source-retained: a contract read from a class file cannot show whether it was marked, so JOUST
 * generates only from source ({@link #fromSource}; D17). And JuLC, an external release, compiles every validator it
 * finds against the libraries it uses, so JOUST also refuses any class JuLC would compile whose resolved references reach
 * a marked type, directly or through other on-chain classes ({@link #reach}; D16, D22-D26).
 */
public final class OnchainBindings {

    private OnchainBindings() {
    }

    /** The annotation's qualified name. */
    public static final String ANNOTATION = "org.julclang.state.api.OnchainBinding";

    /** The only backend a mark may name. */
    public static final String AIKEN = "aiken";

    /**
     * What {@code type} carries: the number of {@code OnchainBinding} annotations (direct and in genuine repeatable
     * containers), the first one's qualified type name and values (null where it has none), and the first container's
     * qualified name (null when every mark is direct).
     */
    public record Mark(int count, String type, String backend, String sha256, String container) {
        static final Mark NONE = new Mark(0, null, null, null, null);

        /** Whether the contract carries a mark (well formed or not). */
        public boolean present() {
            return count > 0;
        }

        /** Why the mark is not a well-formed Aiken mark; null when it is (or when there is none). */
        public String problem() {
            if (count == 0) return null;
            if (container != null) {
                return "is inside the repeatable container @" + show(container) + " (only a direct @" + ANNOTATION
                        + " selects the Aiken backend)";
            }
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
     * The mark {@code type} carries: its own annotations named {@code OnchainBinding}, and those inside a genuine repeatable
     * container among them (julc-state-api's annotation is neither inherited nor repeatable; another one may be).
     */
    public static Mark read(TypeElement type) {
        var marks = new ArrayList<AnnotationMirror>();
        String container = null;
        for (AnnotationMirror m : type.getAnnotationMirrors()) {
            if (named(m)) {
                marks.add(m);
                continue;
            }
            // A repeatable container (D21, D27): value() is an array of annotations named OnchainBinding whose type declares
            // @Repeatable(<this annotation>). An ordinary annotation array (@Metadata({@OnchainBinding(...)})) is not one.
            for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : m.getElementValues().entrySet()) {
                if (!v.getKey().getSimpleName().contentEquals("value") || !(v.getValue().getValue() instanceof List<?> items)) continue;
                for (Object item : items) {
                    if (item instanceof AnnotationValue av && av.getValue() instanceof AnnotationMirror inner && named(inner)
                            && repeatableIn(inner, m)) {
                        marks.add(inner);
                        if (container == null) container = qualifiedName(m);
                    }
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
        return new Mark(marks.size(), qualifiedName(m), backend, sha, container);
    }

    /** Whether {@code inner}'s annotation type declares {@code @Repeatable} naming {@code container}'s type. */
    private static boolean repeatableIn(AnnotationMirror inner, AnnotationMirror container) {
        Element type = inner.getAnnotationType().asElement();
        for (AnnotationMirror a : type.getAnnotationMirrors()) {
            if (!qualifiedName(a).equals("java.lang.annotation.Repeatable")) continue;
            for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : a.getElementValues().entrySet()) {
                if (v.getKey().getSimpleName().contentEquals("value") && v.getValue().getValue() instanceof DeclaredType t
                        && t.asElement() instanceof QualifiedNameable q && q.getQualifiedName().toString().equals(qualifiedName(container))) {
                    return true;
                }
            }
        }
        return false;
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

    // ------------------------------------------------------------------ D16, D22-D26: no JuLC class reaches a marked type

    /** The package of JuLC's validator annotations ({@code @MultiValidator}, {@code @SpendingValidator}, ...). */
    static final String JULC_ANNOTATIONS = "org.julclang.stdlib.annotation.";

    /** {@code @StateContract}'s qualified name. */
    static final String STATE_CONTRACT = "org.julclang.state.api.StateContract";

    /** Whether {@code type} is a JuLC validator: it carries one of JuLC's {@code *Validator} annotations. */
    public static boolean isValidator(TypeElement type) {
        return type.getAnnotationMirrors().stream().map(OnchainBindings::qualifiedName)
                .anyMatch(n -> n.startsWith(JULC_ANNOTATIONS) && n.endsWith("Validator"));
    }

    /** Whether {@code type} is an on-chain library ({@code @OnchainLibrary}). */
    public static boolean isLibrary(TypeElement type) {
        return type.getAnnotationMirrors().stream().map(OnchainBindings::qualifiedName).anyMatch(n -> n.equals(JULC_ANNOTATIONS + "OnchainLibrary"));
    }

    /** Whether {@code type} is a state contract ({@code @StateContract}; JuLC reads one as an on-chain library). */
    public static boolean isStateContract(TypeElement type) {
        return type.getAnnotationMirrors().stream().map(OnchainBindings::qualifiedName).anyMatch(n -> n.equals(STATE_CONTRACT));
    }

    /**
     * Whether JuLC would compile {@code type}, whatever its own mark (#230 r6 D23): a validator, an on-chain library, or a
     * state contract that the Aiken backend does not build (an unmarked one). A marked state contract is the Aiken
     * backend's; every other marked class is refused for its mark ({@link #misplaced}) and checked as well.
     */
    public static boolean julcCompiles(TypeElement type) {
        if (isValidator(type) || isLibrary(type)) return true;
        return isStateContract(type) && !read(type).present();
    }

    /** Whether {@code type} carries a mark but is not a state contract, or is a validator or library too (D23): JSC1405. */
    public static boolean misplaced(TypeElement type) {
        return read(type).present() && (!isStateContract(type) || isValidator(type) || isLibrary(type));
    }

    /** The JSC1405 message for a {@link #misplaced} mark. */
    public static String misplacedMessage(TypeElement type) {
        return "error[JSC1405]: " + type.getQualifiedName() + " carries @OnchainBinding, which only a @StateContract that is"
                + " neither a validator nor an on-chain library may carry (ADR-0026 D3a): JuLC would still compile it";
    }

    /**
     * The marked types {@code start} reaches through javac's resolution, with the chain of on-chain classes that leads to
     * each, empty when none. Each class is scanned in its own declaration tree (its nested types included, its compilation
     * unit's other top-level types not: an off-chain sibling is not on-chain code) together with its unit's imports
     * (JuLC follows imports); every identifier and member select is resolved ({@link Trees#getElement}), so a qualified
     * name, a static import of a member, an on-demand import and current-package precedence mean what javac says they
     * mean (D25, D26). A reached type is marked when it, or a type enclosing it, carries a mark. An unmarked validator,
     * library or state contract it reaches from source is scanned the same way (the dependency closure: D22, D24). Types
     * javac cannot resolve yet are skipped; the processor checks again in later rounds and after analysis.
     */
    public static List<List<String>> reach(Trees trees, TypeElement start) {
        var out = new ArrayList<List<String>>();
        Map<String, List<String>> chains = new HashMap<>();
        var queue = new ArrayDeque<TypeElement>();
        chains.put(name(start), List.of(name(start)));
        queue.add(start);
        Set<String> reported = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            TypeElement t = queue.poll();
            List<String> chain = chains.get(name(t));
            TreePath path = trees.getPath(t);
            if (path == null) continue;   // not from source: JuLC compiles on-chain code from source
            List<TypeElement> own = enclosingTypes(t);
            TypeElement self = own.get(own.size() - 1);
            for (Element e : referenced(trees, path)) {
                List<TypeElement> enclosing = enclosingTypes(e);
                // Its own members (a marked class's own mark is misplaced(), not a reach).
                if (enclosing.isEmpty() || name(enclosing.get(enclosing.size() - 1)).equals(name(self))) continue;
                TypeElement marked = null;
                for (TypeElement x : enclosing) if (read(x).present()) { marked = x; break; }
                if (marked != null) {
                    if (reported.add(name(marked))) {
                        var c = new ArrayList<>(chain);
                        c.add(name(marked));
                        out.add(List.copyOf(c));
                    }
                    continue;
                }
                TypeElement top = enclosing.get(enclosing.size() - 1);
                if (chains.containsKey(name(top)) || !(isValidator(top) || isLibrary(top) || isStateContract(top))) continue;
                var c = new ArrayList<>(chain);
                c.add(name(top));
                chains.put(name(top), List.copyOf(c));
                queue.add(top);
            }
        }
        return out;
    }

    /** The elements the identifiers and member selects of {@code classPath}'s tree, and of its unit's imports, resolve to. */
    static Set<Element> referenced(Trees trees, TreePath classPath) {
        var out = new LinkedHashSet<Element>();
        var scanner = new TreePathScanner<Void, Void>() {
            @Override
            public Void visitIdentifier(IdentifierTree node, Void unused) {
                add(trees.getElement(getCurrentPath()));
                return null;
            }

            @Override
            public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                add(trees.getElement(getCurrentPath()));
                return super.visitMemberSelect(node, unused);
            }

            private void add(Element e) {
                if (e != null && e.asType().getKind() != TypeKind.ERROR) out.add(e);
            }
        };
        scanner.scan(classPath, null);
        CompilationUnitTree cu = classPath.getCompilationUnit();
        for (ImportTree i : cu.getImports()) scanner.scan(new TreePath(new TreePath(cu), i), null);
        return out;
    }

    /** The types enclosing {@code e} (itself first when it is one), innermost to outermost; empty for a package. */
    static List<TypeElement> enclosingTypes(Element e) {
        var out = new ArrayList<TypeElement>();
        for (Element x = e; x != null && !(x instanceof PackageElement); x = x.getEnclosingElement()) {
            if (x instanceof TypeElement t) out.add(t);
        }
        return out;
    }

    private static String name(TypeElement t) {
        return t.getQualifiedName().toString();
    }

    /** The JSC1405 message for a class JuLC would compile that reaches marked types along {@code chains}. */
    public static String reachMessage(TypeElement type, List<List<String>> chains) {
        var shown = chains.stream().map(c -> c.size() == 2 ? c.get(1) : c.get(c.size() - 1) + " (through " + String.join(" -> ", c) + ")")
                .sorted().toList();
        return "error[JSC1405]: " + type.getQualifiedName() + " would be compiled by JuLC, but it uses " + shown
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
