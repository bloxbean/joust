package org.julclang.state.processor;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import java.util.Set;

import static org.julclang.state.processor.ContractReader.*;

/** ADR-0025 D5. Check already attributed source in both javac and the embedded compiler. */
public final class ProofLint {
    static final String PROOF_INVARIANT = API + "ProofInvariant";
    static final String VERIFY_INVARIANT = API + "VerifyInvariant";
    static final String ENSURES = API + "Ensures";
    static final Set<String> ANNOTATIONS = Set.of(PROOF_INVARIANT, VERIFY_INVARIANT, ENSURES);
    private static final Set<String> OPERATIONS = Set.of(
            "add", "subtract", "multiply", "negate", "compareTo", "signum", "equals");

    private final Trees trees;

    private ProofLint(Trees trees) {
        this.trees = trees;
    }

    private static boolean proofOnly(Element method) {
        return method instanceof ExecutableElement &&
                (annotation(method, PROOF_INVARIANT).isPresent() || annotation(method, ENSURES).isPresent());
    }

    /** Check each source class, including callers in other files. No compiler objects escape this call. */
    public static void check(Trees trees, TypeElement type, SubsetLint.Reporter reporter) {
        var path = trees.getPath(type);
        if (path == null) return;
        var lint = new ProofLint(trees);
        new TreePathScanner<Void, Void>() {
            @Override public Void visitMethod(MethodTree node, Void unused) {
                Element method = trees.getElement(getCurrentPath());
                if (method == null || !proofOnly(method) && annotation(method, VERIFY_INVARIANT).isEmpty())
                    return super.visitMethod(node, unused);
                if (annotation(method.getEnclosingElement(), STATE_CONTRACT).isEmpty())
                    reporter.error(trees, node, path.getCompilationUnit(), "proof methods must belong to a @StateContract");
                var body = node.getBody();
                if (body == null || body.getStatements().size() != 1
                        || !(body.getStatements().getFirst() instanceof ReturnTree ret) || ret.getExpression() == null
                        || !lint.pure(TreePath.getPath(getCurrentPath(), ret.getExpression()))) {
                    reporter.error(trees, node, path.getCompilationUnit(),
                            "proof methods require a single pure return expression over parameters, record accessors and BigInteger");
                }
                return null;
            }

            private void reference(Tree node) {
                if (proofOnly(trees.getElement(getCurrentPath()))) {
                    reporter.error(trees, node, path.getCompilationUnit(),
                            "executable code must not call or reference a proof-only method");
                }
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                reference(node);
                return super.visitMethodInvocation(node, unused);
            }

            @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                reference(node);
                return super.visitMemberReference(node, unused);
            }
        }.scan(path, null);
    }

    private boolean pure(TreePath path) {
        return switch (path.getLeaf()) {
            case ParenthesizedTree p -> pure(new TreePath(path, p.getExpression()));
            case LiteralTree l -> l.getValue() instanceof Boolean || l.getValue() instanceof Integer
                    || l.getValue() instanceof Long;
            case IdentifierTree id -> {
                var e = trees.getElement(path);
                yield e != null && (e.getKind() == ElementKind.PARAMETER || constant(e));
            }
            case MemberSelectTree s -> constant(trees.getElement(path))
                    && trees.getElement(new TreePath(path, s.getExpression())) instanceof TypeElement;
            case UnaryTree u -> u.getKind() == Tree.Kind.LOGICAL_COMPLEMENT && pure(new TreePath(path, u.getExpression()));
            case BinaryTree b -> {
                var l = new TreePath(path, b.getLeftOperand());
                var r = new TreePath(path, b.getRightOperand());
                yield switch (b.getKind()) {
                    case CONDITIONAL_AND, CONDITIONAL_OR, EQUAL_TO, NOT_EQUAL_TO,
                         LESS_THAN, LESS_THAN_EQUAL, GREATER_THAN, GREATER_THAN_EQUAL ->
                            primitive(l) && primitive(r) && pure(l) && pure(r);
                    default -> false;
                };
            }
            case ConditionalExpressionTree c -> pure(new TreePath(path, c.getCondition()))
                    && pure(new TreePath(path, c.getTrueExpression())) && pure(new TreePath(path, c.getFalseExpression()));
            case MethodInvocationTree call -> call(path, call);
            default -> false;
        };
    }

    private boolean primitive(TreePath path) {
        var type = trees.getTypeMirror(path);
        return type != null && type.getKind().isPrimitive();
    }

    private static boolean constant(Element e) {
        return e != null && e.getKind() == ElementKind.FIELD && e.getEnclosingElement() instanceof TypeElement owner
                && owner.getQualifiedName().contentEquals(BIG_INTEGER)
                && Set.of("ZERO", "ONE", "TWO", "TEN").contains(e.getSimpleName().toString());
    }

    private boolean call(TreePath path, MethodInvocationTree call) {
        if (!(trees.getElement(path) instanceof ExecutableElement fn)
                || !(fn.getEnclosingElement() instanceof TypeElement owner) || !call.getTypeArguments().isEmpty()) return false;
        var target = call.getMethodSelect() instanceof MemberSelectTree s
                ? new TreePath(new TreePath(path, s), s.getExpression()) : null;
        String name = fn.getSimpleName().toString();
        if (fn.getModifiers().contains(Modifier.STATIC)) {
            // An expression-qualified static call evaluates its receiver, even though it then discards the value.
            return owner.getQualifiedName().contentEquals(BIG_INTEGER) && name.equals("valueOf")
                    && (target == null || trees.getElement(target) instanceof TypeElement)
                    && call.getArguments().size() == 1 && call.getArguments().getFirst() instanceof LiteralTree literal
                    && (literal.getValue() instanceof Long || literal.getValue() instanceof Integer);
        }
        if (target == null || !pure(target)) return false;
        if (owner.getKind() == ElementKind.RECORD) {
            // An explicitly implemented accessor can have side effects.
            return trees.getTree(fn) == null && Records.components(owner).stream().anyMatch(c -> fn.equals(c.getAccessor()));
        }
        if (!owner.getQualifiedName().contentEquals(BIG_INTEGER) || !OPERATIONS.contains(name)) return false;
        for (var arg : call.getArguments()) {
            var ap = new TreePath(path, arg);
            if (!pure(ap) || trees.getTypeMirror(ap) == null || !trees.getTypeMirror(ap).toString().equals(BIG_INTEGER))
                return false;
        }
        return true;
    }
}
