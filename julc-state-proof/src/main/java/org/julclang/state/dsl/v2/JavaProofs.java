package org.julclang.state.dsl.v2;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.util.*;
import javax.tools.*;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.util.*;
import java.util.function.BiConsumer;
import static org.julclang.state.dsl.v2.Syntax.Pos;

/**
 * Snapshot the attributed Counter subset into the same typed nodes as JSC. No compiler element
 * escapes the file manager, and no user class is loaded to evaluate a predicate.
 */
final class JavaProofs {
    private static final String API = "org.julclang.state.api.";
    private static final String BIG = "java.math.BigInteger";
    private static final class Source extends SimpleJavaFileObject {
        final String text;
        Source(String id, String text) {
            super(URI.create("mem:///" + id.replace("%", "%25").replace(" ", "%20").replace("#", "%23")), Kind.SOURCE);
            this.text = text;
        }
        @Override public CharSequence getCharContent(boolean ignoreErrors) { return text; }
    }

    static void analyze(Map<String,String> files, String cp, Set<String> selected, BiConsumer<String,Ir.Program> sink)
            throws IOException {
        var sources = new ArrayList<Source>();
        files.forEach((id,text) -> { if (id.endsWith(".java")) sources.add(new Source(id,text)); });
        if (sources.isEmpty()) return;
        var javac = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "Java proofs require a JDK");
        var errors = new DiagnosticCollector<JavaFileObject>();
        try (var fm = javac.getStandardFileManager(errors, Locale.ROOT, null)) {
            var task = (JavacTask)javac.getTask(null, fm, errors,
                    List.of("-proc:none","-implicit:none","-classpath",cp,"-sourcepath",""), null, sources);
            var units = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            for (var unit : units) {
                if (unit.getPackageName() != null && unit.getPackageName().toString().equals("org.julclang.state.api"))
                    throw new IllegalArgumentException("verification inputs cannot redefine the Joust API");
            }
            task.analyze();
            for (var d : errors.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Java attribution: " + d);
            var trees = Trees.instance(task);
            for (var unit : units) for (var decl : unit.getTypeDecls()) {
                if (!(decl instanceof ClassTree)) continue;
                var type = (TypeElement)trees.getElement(TreePath.getPath(unit, decl));
                if (type == null || !has(type,"StateContract")) continue;
                var reader = new JavaProofs(task, trees, unit, type);
                if (reader.methods.stream().noneMatch(m -> has(m,"Invariant") || has(m,"ProofInvariant")
                        || has(m,"VerifyInvariant") || has(m,"Ensures"))) continue;
                String id = unit.getSourceFile().toUri().getPath().substring(1);
                boolean active = selected.isEmpty() ? reader.methods.stream().anyMatch(m ->
                        has(m,"ProofInvariant") || has(m,"VerifyInvariant") || has(m,"Ensures"))
                        : selected.stream().anyMatch(k -> k.startsWith(type.getQualifiedName() + "/"));
                sink.accept(id, reader.program(id, active));
            }
        }
    }

    private final Trees trees;
    private final Elements elements;
    private final CompilationUnitTree unit;
    private final TypeElement contract;
    private final List<ExecutableElement> methods;
    private final Map<Element,Ir.Expr> bindings = new HashMap<>();
    private final Map<ExecutableElement,String> accessors = new HashMap<>();
    private final LinkedHashMap<String,Ty> fields = new LinkedHashMap<>();
    private TypeElement state;
    private Element context;
    private int sequence;

    private JavaProofs(JavacTask task, Trees trees, CompilationUnitTree unit, TypeElement contract) {
        this.trees = trees;
        this.unit = unit;
        this.contract = contract;
        elements = task.getElements();
        methods = ElementFilter.methodsIn(contract.getEnclosedElements());
    }

    private static boolean has(Element e, String name) {
        return e.getAnnotationMirrors().stream().anyMatch(a -> a.getAnnotationType().toString().equals(API + name));
    }

    private static String argument(Element e, String annotation) {
        var a = e.getAnnotationMirrors().stream().filter(m -> m.getAnnotationType().toString().equals(API + annotation))
                .findFirst().orElseThrow();
        return (String)a.getElementValues().values().iterator().next().getValue();
    }

    private Pos pos(Tree t) {
        long n = trees.getSourcePositions().getStartPosition(unit,t);
        return new Pos((int)unit.getLineMap().getLineNumber(n), (int)unit.getLineMap().getColumnNumber(n));
    }

    private Element symbol(Tree t) {
        return trees.getElement(TreePath.getPath(unit,t));
    }

    private Symbolic.Unsupported unsupported(Tree t) {
        return new Symbolic.Unsupported("unsupported Java " + t.getKind() + " at line " + pos(t).line());
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new Symbolic.Unsupported(reason);
    }

    private static Ty scalar(Element e) {
        return switch (e.asType().toString()) {
            case BIG -> Ty.INT;
            case "boolean" -> Ty.BOOL;
            case "byte[]" -> {
                require(e.getKind() == ElementKind.RECORD_COMPONENT && e.getSimpleName().contentEquals("owner"),
                        "only State.owner is modeled as a 28-byte key");
                yield Ty.KEY;
            }
            default -> throw new Symbolic.Unsupported("Java type " + e.asType());
        };
    }

    private boolean isState(Element e) {
        return e.asType().toString().equals(state.getQualifiedName().toString());
    }

    private void stateType() {
        state = ElementFilter.typesIn(contract.getEnclosedElements()).stream()
                .filter(e -> e.getSimpleName().contentEquals("State") && e.getKind() == ElementKind.RECORD)
                .findFirst().orElseThrow(() -> new Symbolic.Unsupported("expected a nested State record"));
        for (var component : state.getRecordComponents()) {
            String name = component.getSimpleName().toString();
            fields.put(name,scalar(component));
            accessors.put(component.getAccessor(),name);
        }
        for (var member : state.getEnclosedElements()) {
            if (member.getKind() == ElementKind.CONSTRUCTOR || accessors.containsKey(member))
                require(trees.getTree(member) == null || elements.getOrigin(member) != Elements.Origin.EXPLICIT,
                        "custom State constructor or accessor");
        }
        for (var member : contract.getEnclosedElements()) {
            for (var kind : List.of("Owned","Params","Migrate","OwnedInit","OwnedAction","OwnedDestroy"))
                require(!has(member,kind), "unsupported @" + kind);
        }
    }

    private Ir.Program program(String id, boolean active) {
        var routes = new ArrayList<Ir.Method>();
        var inv = new ArrayList<Ir.Invariant>();
        var proofs = new ArrayList<Ir.Proof>();
        var names = new HashSet<String>();
        String reason = "outside selection";
        if (active) {
            try {
                stateType();
                reason = null;
            } catch (Symbolic.Unsupported e) { reason = e.getMessage(); }
        }
        for (var m : methods) {
            Ir.Kind kind = has(m,"Action") ? Ir.Kind.ACTION : has(m,"Init") ? Ir.Kind.INIT
                    : has(m,"Destroy") ? Ir.Kind.DESTROY : has(m,"View") ? Ir.Kind.VIEW : null;
            if (kind == null) continue;
            String name = m.getSimpleName().toString();
            require(names.add(name), "ambiguous method " + name);
            var p = pos(trees.getTree(m));
            String why = reason;
            if (why == null && (kind == Ir.Kind.INIT || kind == Ir.Kind.ACTION)) {
                try {
                    routes.add(route(m,kind,name,p));
                    continue;
                } catch (Symbolic.Unsupported e) { why = e.getMessage(); }
            }
            // Retain even unsupported writers in the route inventory. Their bodies cannot be solved.
            routes.add(new Ir.Method(kind,name,List.of(),List.of(),List.of(),false,false,
                    new Ir.Block(List.of(), unavailable(why,Ty.STATE,p),p),Ty.STATE,p));
        }
        for (var m : methods) {
            boolean runtime = has(m,"Invariant"), ref = has(m,"VerifyInvariant"), clause = has(m,"Ensures");
            if (!runtime && !ref && !clause && !has(m,"ProofInvariant")) continue;
            require(!ref || runtime, "@VerifyInvariant requires @Invariant");
            require((runtime ? 1 : 0) + (clause ? 1 : 0) + (has(m,"ProofInvariant") ? 1 : 0) == 1,
                    "conflicting Java predicate roles");
            String name = m.getSimpleName().toString();
            require(methods.stream().filter(x -> x.getSimpleName().contentEquals(name)).count() == 1,
                    "overloaded predicate " + name);
            var p = pos(trees.getTree(m));
            String target = clause ? argument(m,"Ensures") : null;
            Ir.Method action = clause ? routes.stream().filter(r -> r.kind() == Ir.Kind.ACTION && r.name().equals(target))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("unknown action " + target)) : null;
            Ir.Block body;
            try {
                require(reason == null, reason);
                body = predicate(m,action);
            } catch (Symbolic.Unsupported e) {
                body = new Ir.Block(List.of(), unavailable(e.getMessage(),Ty.BOOL,p),p);
            }
            if (runtime) inv.add(new Ir.Invariant(name,body,p));
            if (!runtime || ref) proofs.add(new Ir.Proof(name,target,ref ? null : body.result(),p));
        }
        var p = pos(trees.getTree(contract));
        return new Ir.Program(elements.getPackageOf(contract).toString(),id,contract.getSimpleName().toString(),
                List.of(),Map.of(),Map.of(),new Ir.RecordType("State",fields,p),routes,List.of(),Set.of(),
                Set.of(),List.of(),null,inv,Map.of(),false,List.of(),List.of(),List.of(),Map.of(),proofs);
    }

    private static Ir.Expr unavailable(String why, Ty type, Pos p) {
        return new Ir.Prelude("unsupported Java: " + why, List.of(),type,0,p);
    }

    private Ir.Local bind(VariableElement e) {
        var p = pos(trees.getTree(e));
        var local = new Ir.Local(e.getSimpleName().toString(),scalar(e),0,p,++sequence,Map.of());
        bindings.put(e,new Ir.LocalRef(local,local.type,0,p));
        return local;
    }

    private Ir.Method route(ExecutableElement m, Ir.Kind kind, String name, Pos p) {
        bindings.clear();
        context = null;
        require(m.getModifiers().contains(Modifier.STATIC) && m.getReturnType().toString().equals(state.getQualifiedName().toString()),
                "expected static State return");
        var args = new ArrayList<Ir.Local>();
        boolean old = false;
        for (var e : m.getParameters()) {
            require(e.getAnnotationMirrors().isEmpty(),"annotated Java argument");
            if (isState(e)) {
                require(!old && kind == Ir.Kind.ACTION, "unexpected input State");
                old = true;
                bindings.put(e,new Ir.StateRef(Ty.STATE,0,p));
            } else if (e.asType().toString().equals(API + "Ctx")) {
                require(context == null,"multiple contexts");
                context = e;
            } else args.add(bind(e));
        }
        require(old == (kind == Ir.Kind.ACTION),"missing State");
        var mods = new ArrayList<Ir.Mod>();
        for (var a : m.getAnnotationMirrors()) {
            String annotation = a.getAnnotationType().toString();
            switch (annotation) {
                case API + "Init", API + "Action" -> {}
                case API + "OnlyOwner", API + "SignedBy" -> {
                    String field = has(m,"OnlyOwner") ? "owner" : argument(m,"SignedBy");
                    require(old && Ty.KEY.equals(fields.get(field)) && mods.isEmpty(),"unsupported signer");
                    mods.add(new Ir.Mod("only", field));
                }
                default -> throw new Symbolic.Unsupported("modifier " + annotation);
            }
        }
        return new Ir.Method(kind,name,args,mods,List.of(),context != null,false,body(m,false),Ty.STATE,p);
    }

    private Ir.Block predicate(ExecutableElement m, Ir.Method action) {
        bindings.clear();
        context = null;
        var params = m.getParameters();
        require(m.getModifiers().contains(Modifier.STATIC) && m.getReturnType().toString().equals("boolean")
                && params.size() == (action == null ? 1 : action.params().size() + 2)
                && isState(params.getFirst()) && isState(params.getLast()),"invalid predicate signature");
        var p = pos(trees.getTree(m));
        if (action == null) bindings.put(params.getFirst(),new Ir.StateRef(Ty.STATE,0,p));
        else {
            bindings.put(params.getFirst(),new Ir.Prelude("old",List.of(),Ty.STATE,0,p));
            bindings.put(params.getLast(),new Ir.Prelude("next",List.of(),Ty.STATE,0,p));
            int i = 1;
            for (var arg : action.params()) {
                var e = params.get(i++);
                require(scalar(e).equals(arg.type),"wrong predicate argument");
                bindings.put(e,new Ir.LocalRef(arg,arg.type,0,p));
            }
        }
        return body(m,!has(m,"Invariant"));
    }

    private Ir.Block body(ExecutableElement method, boolean pure) {
        var body = trees.getTree(method).getBody();
        require(body != null && !body.getStatements().isEmpty(),"missing method body");
        var out = new ArrayList<Ir.Stmt>();
        var stmts = body.getStatements();
        require(!pure || stmts.size() == 1,"expected a single return");
        for (var stmt : stmts) {
            if (stmt == stmts.getLast() && stmt instanceof ReturnTree r && r.getExpression() != null)
                return new Ir.Block(out,expr(r.getExpression(),0),pos(body));
            if (stmt instanceof VariableTree var && var.getInitializer() != null) {
                var value = expr(var.getInitializer(),0);
                var local = bind((VariableElement)symbol(var));
                out.add(new Ir.Let(local,value,pos(var)));
            } else if (stmt instanceof ExpressionStatementTree statement
                    && statement.getExpression() instanceof MethodInvocationTree call
                    && isStaticCall(call,API + "Require","that") && call.getArguments().size() == 2
                    && call.getArguments().get(1) instanceof LiteralTree msg && msg.getValue() instanceof String s) {
                out.add(new Ir.Require(expr(call.getArguments().getFirst(),0),s,pos(stmt)));
            } else throw unsupported(stmt);
        }
        throw unsupported(body);
    }

    // Static calls through an instance expression evaluate that expression too. Never discard it.
    private boolean staticTarget(Tree t) {
        return t instanceof IdentifierTree || t instanceof MemberSelectTree m && symbol(m.getExpression()) instanceof TypeElement;
    }

    private boolean isStaticCall(MethodInvocationTree call, String owner, String name) {
        var method = symbol(call);
        return method instanceof ExecutableElement && method.getModifiers().contains(Modifier.STATIC)
                && method.getEnclosingElement().toString().equals(owner) && method.getSimpleName().contentEquals(name)
                && staticTarget(call.getMethodSelect());
    }

    private static Ir.Lit integer(long n, Pos p) {
        return new Ir.Lit(BigInteger.valueOf(n), Ty.INT, p);
    }

    private Ir.Expr expr(ExpressionTree t, int depth) {
        if (depth > 128) throw unsupported(t);
        var p = pos(t);
        int d = depth + 1;
        return switch (t) {
            case ParenthesizedTree paren -> expr(paren.getExpression(),d);
            case LiteralTree value -> switch (value.getValue()) {
                case Boolean b -> new Ir.Lit(b,Ty.BOOL,p);
                case Integer i -> integer(i,p);
                case Long l -> integer(l,p);
                case null, default -> throw unsupported(t);
            };
            case IdentifierTree ignored -> {
                var e = symbol(t);
                var ref = bindings.get(e);
                yield ref != null ? ref : constant(t,e,p);
            }
            case MemberSelectTree ignored -> constant(t,symbol(t),p);
            case NewClassTree init -> {
                require(init.getClassBody() == null && init.getEnclosingExpression() == null
                        && symbol(init).getEnclosingElement().equals(state)
                        && init.getArguments().size() == fields.size(),"unsupported constructor");
                var values = init.getArguments().stream().map(a -> expr(a,d)).toList();
                yield new Ir.New("State",values,Ty.STATE,0,p);
            }
            case MethodInvocationTree call -> invocation(call,p,d);
            case UnaryTree u -> {
                if (u.getKind() == Tree.Kind.LOGICAL_COMPLEMENT)
                    yield new Ir.Not(expr(u.getExpression(),d),Ty.BOOL,0,p);
                // Hex literals can already be MIN_VALUE. Fold in Java's original width before lifting.
                if (u.getKind() == Tree.Kind.UNARY_MINUS && u.getExpression() instanceof LiteralTree n) {
                    if (n.getValue() instanceof Integer i) yield integer(-i,p);
                    if (n.getValue() instanceof Long l) yield integer(-l,p);
                }
                throw unsupported(t);
            }
            case BinaryTree b -> {
                var l = expr(b.getLeftOperand(),d);
                var r = expr(b.getRightOperand(),d);
                yield switch (b.getKind()) {
                    case CONDITIONAL_AND, CONDITIONAL_OR -> new Ir.Logic(
                            b.getKind() == Tree.Kind.CONDITIONAL_AND ? "&&" : "||",l,r,Ty.BOOL,0,p);
                    case EQUAL_TO, NOT_EQUAL_TO -> {
                        var lhs = trees.getTypeMirror(TreePath.getPath(unit,b.getLeftOperand()));
                        var rhs = trees.getTypeMirror(TreePath.getPath(unit,b.getRightOperand()));
                        require(lhs.getKind().isPrimitive() && rhs.getKind().isPrimitive(),"Java reference equality");
                        yield new Ir.Equals(b.getKind() == Tree.Kind.NOT_EQUAL_TO,l,r,l.type(),Ty.BOOL,0,p);
                    }
                    case LESS_THAN, LESS_THAN_EQUAL, GREATER_THAN, GREATER_THAN_EQUAL -> {
                        String op = switch (b.getKind()) {
                            case LESS_THAN -> "<";
                            case LESS_THAN_EQUAL -> "<=";
                            case GREATER_THAN -> ">";
                            default -> ">=";
                        };
                        yield new Ir.Compare(op,l,r,Ty.BOOL,0,p);
                    }
                    default -> throw unsupported(t); // never reinterpret overflowing primitive arithmetic
                };
            }
            case ConditionalExpressionTree c -> {
                var yes = expr(c.getTrueExpression(),d);
                var no = expr(c.getFalseExpression(),d);
                require(yes.type().equals(no.type()),"mixed Java conditional");
                yield new Ir.Cond(expr(c.getCondition(),d),yes,no,yes.type(),0,p);
            }
            default -> throw unsupported(t);
        };
    }

    private Ir.Expr constant(Tree t, Element e, Pos p) {
        if (e instanceof VariableElement && e.getEnclosingElement().toString().equals(BIG) && staticTarget(t)) {
            return switch (e.getSimpleName().toString()) {
                case "ZERO" -> integer(0,p);
                case "ONE" -> integer(1,p);
                case "TWO" -> integer(2,p);
                case "TEN" -> integer(10,p);
                default -> throw unsupported(t);
            };
        }
        throw unsupported(t);
    }

    private Ir.Expr invocation(MethodInvocationTree call, Pos p, int d) {
        var method = (ExecutableElement)symbol(call);
        var args = call.getArguments();
        if (isStaticCall(call,BIG,"valueOf") && args.size() == 1
                && (args.getFirst() instanceof LiteralTree || args.getFirst().getKind() == Tree.Kind.UNARY_MINUS))
            return expr(args.getFirst(),d);
        if (!(call.getMethodSelect() instanceof MemberSelectTree sel) || method.getModifiers().contains(Modifier.STATIC))
            throw unsupported(call);
        var receiver = sel.getExpression();
        String op = method.getSimpleName().toString();
        if (accessors.containsKey(method) && args.isEmpty())
            return new Ir.GetField(expr(receiver,d),"State",op,fields.get(op),0,p);
        if (context != null && context.equals(symbol(receiver)) && method.getEnclosingElement().toString().equals(API + "Ctx")
                && op.equals("caller") && args.isEmpty()) return new Ir.CtxRef(op,Ty.KEY,0,p);
        if (!method.getEnclosingElement().toString().equals(BIG) || args.size() > 1) throw unsupported(call);
        Ir.Expr x = expr(receiver,d);
        Ir.Expr y = args.isEmpty() ? integer(0,p) : expr(args.getFirst(),d);
        require(Ty.INT.equals(x.type()) && Ty.INT.equals(y.type()),"expected BigInteger operands");
        return switch (op) {
            case "add", "subtract", "multiply" -> new Ir.Arith(op.equals("add") ? "+" : op.equals("subtract") ? "-" : "*",
                    x,y,Ty.INT,0,p);
            case "negate" -> new Ir.Neg(x,Ty.INT,0,p);
            case "equals" -> {
                var arg = trees.getTypeMirror(TreePath.getPath(unit,args.getFirst()));
                require(arg.toString().equals(BIG),"BigInteger.equals requires a BigInteger");
                yield new Ir.Equals(false,x,y,Ty.INT,Ty.BOOL,0,p);
            }
            case "signum", "compareTo" -> new Ir.Cond(new Ir.Compare("<",x,y,Ty.BOOL,0,p),integer(-1,p),
                    new Ir.Cond(new Ir.Compare(">",x,y,Ty.BOOL,0,p),integer(1,p),integer(0,p),Ty.INT,0,p),Ty.INT,0,p);
            default -> throw unsupported(call);
        };
    }
}
