package org.julclang.state.processor;

import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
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
 * generates only from source ({@link #fromSource}; D17). A mark anywhere but on a top-level plain {@code @StateContract}
 * is misplaced ({@link #misplaced}; D23, #230 r7 D30). And JuLC, an external release, compiles every validator it finds
 * against the libraries it uses, so JOUST also refuses any class JuLC would compile whose final resolved references reach a
 * marked type, directly or through other on-chain classes ({@link #uses}, {@link #closure}, {@link #reach}; D16, D22-D26,
 * D33, D35): over attributed trees only (the processor after ANALYZE, the toolchain over JuLC's finished attribution).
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
     * The mark {@code type} carries: its own annotations that are marks ({@link #named}), and those inside a genuine
     * repeatable container among them (julc-state-api's annotation is neither inherited nor repeatable; another one may be).
     */
    public static Mark read(TypeElement type) {
        var marks = new ArrayList<AnnotationMirror>();
        String container = null;
        boolean contract = isStateContract(type);
        for (AnnotationMirror m : type.getAnnotationMirrors()) {
            if (named(m, contract)) {
                marks.add(m);
                continue;
            }
            // A repeatable container (D21, D27): value() is an array of annotations named OnchainBinding whose type declares
            // @Repeatable(<this annotation>). An ordinary annotation array (@Metadata({@OnchainBinding(...)})) is not one. Its
            // effective value counts, the declared default included (#230 r7 D36: @Marks with value() default {@OnchainBinding}).
            if (!(effectiveValue(m) instanceof List<?> items)) continue;
            for (Object item : items) {
                if (item instanceof AnnotationValue av && av.getValue() instanceof AnnotationMirror inner && named(inner, contract)
                        && repeatableIn(inner, m)) {
                    marks.add(inner);
                    if (container == null) container = qualifiedName(m);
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

    /** {@code m}'s {@code value()}: the one written, else the one its annotation type declares as default; null if none. */
    private static Object effectiveValue(AnnotationMirror m) {
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> v : m.getElementValues().entrySet()) {
            if (v.getKey().getSimpleName().contentEquals("value")) return v.getValue().getValue();
        }
        for (Element member : m.getAnnotationType().asElement().getEnclosedElements()) {
            if (member instanceof ExecutableElement x && x.getSimpleName().contentEquals("value") && x.getParameters().isEmpty()) {
                return x.getDefaultValue() == null ? null : x.getDefaultValue().getValue();
            }
        }
        return null;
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

    /**
     * Whether {@code m} counts as a mark: julc-state-api's annotation anywhere; another annotation simple-named
     * {@code OnchainBinding} (a look-alike, refused by {@link Mark#problem}) only on a {@code @StateContract}
     * ({@code onContract}), where it would read as selecting the backend, or when its type does not resolve (fail
     * closed). A look-alike on any other class is not JOUST's and is ignored, so a build without the Aiken backend sees no
     * new diagnostic for it (#230 final pass V203).
     */
    private static boolean named(AnnotationMirror m, boolean onContract) {
        if (qualifiedName(m).equals(ANNOTATION)) return true;
        if (!m.getAnnotationType().asElement().getSimpleName().contentEquals("OnchainBinding")) return false;
        return onContract || m.getAnnotationType().getKind() == TypeKind.ERROR;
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

    /** Whether {@code type} is a top-level class (declared in a package, not inside another type). */
    public static boolean topLevel(TypeElement type) {
        return type.getEnclosingElement() instanceof PackageElement;
    }

    /**
     * Whether {@code type} carries a mark but is not a top-level state contract that is neither a validator nor a library
     * (D23, #230 r7 D30): JSC1405, whether or not anything reaches it. A nested type's mark is always misplaced.
     */
    public static boolean misplaced(TypeElement type) {
        return read(type).present() && (!topLevel(type) || !isStateContract(type) || isValidator(type) || isLibrary(type));
    }

    /** The JSC1405 message for a {@link #misplaced} mark. */
    public static String misplacedMessage(TypeElement type) {
        return "error[JSC1405]: " + type.getQualifiedName() + " carries @OnchainBinding, which only a top-level @StateContract"
                + " that is neither a validator nor an on-chain library may carry (ADR-0026 D3a): JuLC would still compile it";
    }

    /** {@code top} and every type declared inside it, at any depth (#230 r7 D30). */
    public static List<TypeElement> allTypes(TypeElement top) {
        var out = new ArrayList<TypeElement>();
        collectTypes(top, out);
        return out;
    }

    private static void collectTypes(Element e, List<TypeElement> out) {
        if (!(e instanceof TypeElement t)) return;
        out.add(t);
        for (Element inner : t.getEnclosedElements()) collectTypes(inner, out);
    }

    /**
     * What one class's code uses, by javac's final resolution: the marked types it reaches directly ({@code marked}, by
     * name), and the on-chain classes (validators, libraries, state contracts; top-level) it uses besides its own
     * ({@code next}), which the dependency closure follows.
     */
    public record Uses(Set<String> marked, Map<String, TypeElement> next) {
    }

    /**
     * {@link Uses} of {@code type}'s code: its declaration tree (its nested types included; its compilation unit's imports
     * and other top-level types not: an import counts where it is used, and an off-chain sibling is not on-chain code;
     * #230 r7 D33). Every identifier, member select and member reference (D35) is resolved by {@link Trees#getElement}; the
     * tree must be attributed already (the processor calls this only at ANALYZE, never during processing rounds: D32). A
     * used element is marked when it, or any type enclosing it, carries a mark, its own class's nested types included
     * (D30); only then are its own members set aside.
     */
    public static Uses uses(Trees trees, TypeElement type) {
        var marked = new LinkedHashSet<String>();
        var next = new java.util.LinkedHashMap<String, TypeElement>();
        TreePath path = trees.getPath(type);
        if (path == null) return new Uses(marked, next);
        List<TypeElement> own = enclosingTypes(type);
        String self = name(own.get(own.size() - 1));
        for (Element e : referenced(trees, path)) {
            List<TypeElement> enclosing = enclosingTypes(e);
            if (enclosing.isEmpty()) continue;
            TypeElement mark = null;
            for (TypeElement x : enclosing) if (read(x).present()) { mark = x; break; }
            if (mark != null) {
                marked.add(name(mark));
                continue;
            }
            TypeElement top = enclosing.get(enclosing.size() - 1);
            if (name(top).equals(self)) continue;
            if (isValidator(top) || isLibrary(top) || isStateContract(top)) next.putIfAbsent(name(top), top);
        }
        return new Uses(marked, next);
    }

    /**
     * The chains from {@code root} to the marked types it reaches, through the on-chain classes it uses (the dependency
     * closure: D22, D24): {@code usesOf} answers each class's {@link Uses}, or null for one not (yet) known, which is not
     * followed. Each chain starts at {@code root} and ends at a marked type, each marked type once.
     */
    public static List<List<String>> closure(String root, java.util.function.Function<String, Uses> usesOf) {
        var out = new ArrayList<List<String>>();
        Map<String, List<String>> chains = new HashMap<>();
        var queue = new ArrayDeque<String>();
        chains.put(root, List.of(root));
        queue.add(root);
        Set<String> reported = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            String t = queue.poll();
            Uses u = usesOf.apply(t);
            if (u == null) continue;
            List<String> chain = chains.get(t);
            for (String m : u.marked()) {
                if (!reported.add(m)) continue;
                var c = new ArrayList<>(chain);
                c.add(m);
                out.add(List.copyOf(c));
            }
            for (String n : u.next().keySet()) {
                if (chains.containsKey(n)) continue;
                var c = new ArrayList<>(chain);
                c.add(n);
                chains.put(n, List.copyOf(c));
                queue.add(n);
            }
        }
        return out;
    }

    /**
     * The marked types {@code start} reaches over a fully attributed compilation (the toolchain's), with the chain of
     * on-chain classes that leads to each, empty when none ({@link #uses}, {@link #closure}).
     */
    public static List<List<String>> reach(Trees trees, TypeElement start) {
        Map<String, TypeElement> known = new HashMap<>();
        known.put(name(start), start);
        Map<String, Uses> memo = new HashMap<>();
        return closure(name(start), n -> {
            TypeElement t = known.get(n);
            if (t == null) return null;
            return memo.computeIfAbsent(n, k -> {
                Uses u = uses(trees, t);
                u.next().forEach(known::putIfAbsent);
                return u;
            });
        });
    }

    /** The elements the identifiers, member selects and member references of {@code classPath}'s tree resolve to. */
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

            @Override
            public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                // #230 r7 D35: the method a reference resolves to, whatever its qualifier names (Sub::current, x::count).
                add(trees.getElement(getCurrentPath()));
                return super.visitMemberReference(node, unused);
            }

            private void add(Element e) {
                if (e != null && e.asType().getKind() != TypeKind.ERROR) out.add(e);
            }
        };
        scanner.scan(classPath, null);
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
