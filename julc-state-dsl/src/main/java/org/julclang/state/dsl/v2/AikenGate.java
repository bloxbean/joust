package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.julclang.state.dsl.v2.Syntax.Pos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The dsl's gate in front of the Aiken backend (ADR-0026 D9): what a checked program may use to be built with
 * {@code onchain = aiken}, as <b>allow-lists</b>, run before anything is written. Everything outside the milestones
 * ported so far is refused with JSC1400, naming the feature, the milestone that ports it and the site; a {@code java:}
 * import is JSC1402 (its Java body has no Aiken twin, ADR-0026 D8). Never a silent fallback to JuLC (I7).
 * <p>
 * The walk is an exhaustive {@code switch} over the sealed {@link Ir.Stmt}, {@link Ir.Expr} and {@link Ty} node types and
 * over {@link Ir.Kind}, with no {@code default}: a node added to the IR does not compile until it is classified here.
 * Modifiers, contract options and {@code std} rows are strings, so each has an explicit allow-list (unknown ones refused).
 */
final class AikenGate {
    private AikenGate() {}

    /** The milestones ported so far (ADR-0026 §8): what this gate accepts is M1's to M4's (M4: BigMap, libraries). */
    static final int M1 = 1, M2 = 2, M3 = 3, M4 = 4;

    /**
     * The modifiers M1 to M3 port (the validator checks them: ADR-0026 D3a): M2 adds quorum and authorized (all of it in
     * the validator) and receives (the deposits' memos are decoded in the transition); M3 adds batched, admits, migrates
     * and retire, all of them the validator's (the M3 interface note: the transition is the direct call's).
     */
    static final Set<String> MODIFIERS = Set.of("payable", "open", "only", "after", "before", "quorum", "authorized", "receives",
            "batched", "admits", "migrates", "retire");

    /**
     * The contract options M1 to M3 port: the processor's limits (the validator's constants); M2 adds assetSlots, M3
     * stakeSelf (the state address's stake credential, the validator's).
     */
    static final Set<String> OPTIONS = Set.of("minAda", "maxDatumBytes", "maxValidityMs", "assetSlots", "stakeSelf");

    /** The prelude operations M1 ports. */
    static final Set<String> PRELUDE = Set.of("min", "max", "abs", "asKey", "asHash");

    /** The list properties, higher-order operations and count operations M1 ports. */
    static final Set<String> LIST_PROPS = Set.of("length", "isEmpty", "head", "sum", "reverse");
    static final Set<String> LIST_HOFS = Set.of("any", "all", "find", "filter", "map");
    static final Set<String> LIST_ARGS = Set.of("take", "drop");

    /** The transaction facts a call may read ({@code Ctx}). */
    static final Set<String> CTX = Set.of("caller", "received", "balance", "validFrom", "validTo");

    /** Checks that {@code p} is inside what the Aiken backend builds; else throws JSC1400 (or JSC1402). */
    static void check(Ir.Program p) {
        check(p, null);
    }

    /** {@link #check(Ir.Program)} with the file's {@code source}, which locates an unsupported import at its line (D46). */
    static void check(Ir.Program p, String source) {
        check(p, source, null, JscModules.NONE);
    }

    /**
     * {@link #check(Ir.Program, String)} for the module {@code id} of a build whose {@code .jsc} libraries {@code modules}
     * resolves: a refusal inside a library is placed at the import that brings that library ({@link #libraryImports}).
     */
    static void check(Ir.Program p, String source, String id, JscModules modules) {
        var g = new Walk(p, imports(source));
        g.libraryImports = libraryImports(source, id, modules);
        g.program();
    }

    /**
     * A refusal of a library's code or names, raised where the library's own position cannot be told from the importer's
     * (the names, {@link AikenNames}; the size limits, {@link AikenEmitter}): placed by the caller as {@link #inLibrary}.
     */
    static final class InLibrary extends RuntimeException {
        final Ir.Library library;
        final JscException refusal;

        InLibrary(Ir.Library library, JscException refusal) {
            super(refusal.getMessage(), refusal, false, false);
            this.library = library;
            this.refusal = refusal;
        }
    }

    /**
     * ADR-0026 M4 (F45 on ADR r26): a refusal {@code e} of the library {@code l}'s code, as the importer {@code p} reports it:
     * at the import of {@code source} that names {@code l}, or, for a library the source never names, at the first import
     * that brings it (through other libraries); with the library's own file, line and column in the message. Refusals
     * other than the backend's (JSC14xx) pass unchanged.
     */
    static JscException inLibrary(Ir.Program p, String source, String id, JscModules modules, Ir.Library l, JscException e) {
        return placedAt(libraryImportAt(imports(source), libraryImports(source, id, modules), l), l, e);
    }

    /** {@code e}, a refusal of {@code l}'s code, at {@code at} (the importer's import of {@code l}); others unchanged. */
    private static JscException placedAt(Pos at, Ir.Library l, JscException e) {
        if (!e.code.startsWith("JSC14")) return e;
        return new JscException(at.line(), at.col(), e.code, "the imported library " + l.fileName() + " cannot be built by the Aiken backend ("
                + l.fileName() + ":" + e.line + ":" + e.col + ": " + e.getMessage() + "), so neither can a contract that imports it");
    }

    /**
     * Each library's import in {@code source} (the module {@code id}), by the library's module id: the import that names
     * it, else the first import that brings it through other libraries. Empty without the build's modules.
     */
    static Map<String, Pos> libraryImports(String source, String id, JscModules modules) {
        var out = new LinkedHashMap<String, Pos>();
        if (source == null || modules == null || modules == JscModules.NONE) return out;
        var direct = new ArrayList<Map.Entry<Syntax.Import, JscModules.Source>>();
        for (Syntax.Import im : imports(source)) {
            JscModules.Source s = library(modules, id, im);
            if (s == null) continue;
            direct.add(Map.entry(im, s));
            out.putIfAbsent(s.id(), im.pos());
        }
        for (var d : direct) {
            var queue = new ArrayDeque<JscModules.Source>(List.of(d.getValue()));
            var seen = new HashSet<String>();
            while (!queue.isEmpty()) {
                JscModules.Source s = queue.poll();
                if (!seen.add(s.id())) continue;
                out.putIfAbsent(s.id(), d.getKey().pos());
                for (Syntax.Import im : imports(s.text())) {
                    JscModules.Source t = library(modules, s.id(), im);
                    if (t != null) queue.add(t);
                }
            }
        }
        return out;
    }

    /** The {@code .jsc} library {@code im} (an import of the module {@code from}) resolves to, or null. */
    private static JscModules.Source library(JscModules modules, String from, Syntax.Import im) {
        if (im.contract() || im.from() == null || !Checker.isModuleSpec(im.from())) return null;
        if (!JscModules.isRelative(im.from()) && !JscModules.isPackage(im.from())) return null;
        try {
            return modules.resolve(from, im.from());
        } catch (RuntimeException unresolved) {
            return null;
        }
    }

    /**
     * The import of {@code l} ({@link #libraryImports}); without its module id, the import whose path ends in its file name
     * (a build's libraries have distinct file names); else the first library import; else 1:1.
     */
    static Pos libraryImportAt(List<Syntax.Import> imports, Map<String, Pos> byId, Ir.Library l) {
        if (l.id() != null && byId.containsKey(l.id())) return byId.get(l.id());
        Pos first = null;
        for (Syntax.Import i : imports) {
            if (i.pos() == null || i.from() == null || i.contract() || !Checker.isModuleSpec(i.from())) continue;
            if (i.from().equals(l.fileName()) || i.from().endsWith("/" + l.fileName())) return i.pos();
            if (first == null) first = i.pos();
        }
        return first != null ? first : new Pos(1, 1);
    }

    /**
     * Every type {@code p}'s IR names, at each position the gate checks: signatures, records, locals, match bindings and
     * every expression's type (review C12 on #243: the binding's ledger types are collected from these, so a container
     * only a body builds, a {@code List<Vote>}, is listed too). {@code p} passed {@link #check}.
     */
    static Set<Ty> types(Ir.Program p) {
        var g = new Walk(p, List.of());
        g.seen = new LinkedHashSet<>();
        g.program();
        return g.seen;
    }

    /**
     * ADR-0026 D9 (#236 r1): a contract whose imported contract ({@code import contract}) the Aiken backend refuses is
     * refused too, at the import, naming the imported contract's refusal: a build under {@code aiken} lowers every file
     * of its sources, so the imported one could never build beside it. Imports of imports are checked the same way, and
     * every check of the imported contract's own lowering applies (#262 C306: {@link JscV2#lowerAiken}).
     */
    static void imports(String source, String id, JscModules modules, JavaLibraries javaLibraries) {
        // The imports alone (M4: a full parse needs the imported types, a library's variant patterns among them).
        for (Syntax.Import im : Parser.imports(source)) {
            if (!im.contract()) continue;
            JscModules.Source src = modules.resolve(id, im.from());
            if (src == null) continue;   // the checker refused it already
            try {
                // #262 C306: the imported contract's whole Aiken eligibility, as its own build under aiken would decide it: the
                // gate, its own imports (recursively), the mark (markable) and the emitted shape limits (the emitter's
                // depth, statement, branch and grouping counts), so the refusal is reported here, at the import.
                JscV2.lowerAiken(src.text(), src.fileName(), src.id(), modules, javaLibraries);
            } catch (JscException e) {
                if (!e.code.startsWith("JSC14")) throw e;
                throw im.pos().error("JSC1400", "the imported contract " + im.names().get(0) + " is not supported by the Aiken backend yet ("
                        + src.fileName() + ":" + e.line + ":" + e.col + ": " + e.getMessage() + "), so neither is a contract that imports it"
                        + " (import contract { " + im.names().get(0) + " })");
            }
        }
    }

    /** The gate's walk of one expression of {@code p} (tests: nodes the checker does not make today, review r1 M3). */
    static void expr(Ir.Program p, Ir.Expr e) {
        new Walk(p, List.of()).expr(e);
    }

    /**
     * The allow-lists of the nodes whose operation or field is a name (review r1 on #236, M3): each is exactly what the
     * emitter (and the support library) implements, so an operation added to the checker later, or read from IR JSON,
     * is JSC1400 here rather than a crash or unchecked text in the emitter.
     */
    static final Set<String> MAP_OPS = Set.of("get", "has", "delete", "set", "size", "isEmpty", "keys", "values");
    static final Set<String> MAP_HOFS = Set.of("any", "all");
    /** M4: a BigMap's operations (JavaEmitter.bigOp's): reads, writes, and isEmpty in a destroy. */
    static final Set<String> BIG_OPS = Set.of("at", "has", "get", "set", "delete", "isEmpty");
    /** M3: a LedgerMap's operations (read only): {@code aiken/collection/pairs} and the list walks, in the ledger's order. */
    static final Set<String> LEDGER_MAP_OPS = Set.of("get", "has", "size", "isEmpty", "keys", "values");
    static final Set<String> FUNDS = Set.of("policy", "self", "received", "held", "deposits");
    static final Set<String> DEPOSIT_FIELDS = Set.of("value", "memo");

    /**
     * The file's imports as the parser records them, with their positions (#229 final pass D46); empty if {@code source} is
     * null or no longer lexes (it was checked already: then the refusal falls back to 1:1).
     */
    private static List<Syntax.Import> imports(String source) {
        if (source == null) return List.of();
        try {
            return Parser.imports(source);
        } catch (RuntimeException unexpected) {
            return List.of();
        }
    }

    /** JSC1400 at {@code pos}: {@code feature} is ported by milestone {@code m}. */
    static JscException refuse(Pos pos, String feature, int m) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1400", feature + " is not supported by the Aiken backend yet (ADR-0026 M" + m
                + "); build with onchain = julc");
    }

    /**
     * The std rows no milestone ports (by {@code module.name}), and why: refused with JSC1400 whatever the milestone
     * (ADR-0026 D9; the support library has no twin).
     */
    static final java.util.Map<String, String> NOT_PORTABLE = java.util.Map.of(
            "std/math.expMod", "expMod is not supported by the Aiken backend: Aiken v1.1.23 has no ExpModInteger builtin, and a loop"
                    + " cannot match its cost");

    /** JSC1400 at {@code pos} for a std row no milestone ports ({@link #NOT_PORTABLE}). */
    static JscException notPortable(Pos pos, String why) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1400", why + "; build with onchain = julc");
    }

    /** JSC1400 at {@code pos} for a name the generated Aiken cannot take ({@link AikenNames}): {@code why}, then the way out. */
    static JscException name(Pos pos, String what, String why) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1400", what + " not supported by the Aiken backend yet (" + why
                + "); or build with onchain = julc");
    }

    /**
     * JSC1400 when the contract's qualified name would shadow the fully qualified {@code @OnchainBinding} the Aiken
     * lowering writes on it (#230 r6 D28): a contract named {@code org} (a type named after the annotation's first segment
     * wins over the package {@code org}), or one whose qualified name is a prefix of the annotation's ({@code julclang} in
     * {@code org}, {@code state} in {@code org.julclang}, {@code api} in {@code org.julclang.state}, {@code OnchainBinding}
     * in {@code org.julclang.state.api}): its Java would not compile. Located at the contract's declaration.
     */
    static void markable(Ir.Program p, String source) {
        String annotation = JscV2.ONCHAIN_BINDING, first = annotation.substring(0, annotation.indexOf('.'));
        String qualified = p.pkg() == null || p.pkg().isEmpty() ? p.name() : p.pkg() + "." + p.name();
        if (!p.name().equals(first) && !annotation.equals(qualified) && !annotation.startsWith(qualified + ".")) return;
        // The contract declaration's position, as the parser records it (#230 r7 D37: a comment between `contract` and the
        // name is legal, so the source text is not searched); 1:1 only if the file no longer parses on its own.
        Pos at = new Pos(1, 1);
        try {
            Syntax.File file = Parser.parse(source);
            if (file.contract() != null && file.contract().pos() != null) at = file.contract().pos();
        } catch (JscException unexpected) {
            // checked already; keep 1:1
        }
        // A class named like one of the API's packages clashes with it under either backend (the JuLC lowering imports from
        // them too): only renaming helps there.
        String apiPackage = annotation.substring(0, annotation.lastIndexOf('.'));
        boolean clashes = apiPackage.equals(qualified) || apiPackage.startsWith(qualified + ".");
        throw new JscException(at.line(), at.col(), "JSC1400", "a contract named " + qualified + " cannot be built by the Aiken backend: its"
                + " generated Java would shadow the package " + (p.name().equals(first) ? first : qualified) + " in the fully qualified @"
                + annotation + " written on it (the mark is fully qualified, with no import, so that every other contract name stays"
                + " legal, OnchainBinding included: ADR-0026 D3a); " + (clashes ? "rename it (its class would also clash with the package " + qualified
                + " of JOUST's API under onchain = julc)" : "rename it, or build with onchain = julc"));
    }

    /** JSC1400 at {@code pos}: the generated Aiken would nest {@code depth} levels, past {@code max} (C19, {@link AikenEmitter#MAX_DEPTH}). */
    static JscException tooDeep(Pos pos, int depth, int max) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1400", "nesting too deep for the Aiken backend: " + depth + " > " + max
                + " levels of blocks and brackets in the generated Aiken (Aiken v1.1.23 overflows its stack on deep nesting);"
                + " split it into fns, or build with onchain = julc");
    }

    /** JSC1400 at {@code pos}: the generated Aiken would have {@code what}, past {@code max}, which Aiken cannot take ({@code why}; C25, C26). */
    static JscException tooLong(Pos pos, String what, int max, String why) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1400", "too large for the Aiken backend: " + what + " > " + max
                + " (" + why + "); split it into fns, or build with onchain = julc");
    }

    /** JSC1402 at {@code pos}: a {@code java:} import or a call of one. */
    static JscException javaImport(Pos pos, String what) {
        Pos at = pos == null ? new Pos(1, 1) : pos;
        return new JscException(at.line(), at.col(), "JSC1402", what + " cannot be built by the Aiken backend: a java: library's Java body"
                + " has no Aiken twin (ADR-0026 D8); build with onchain = julc");
    }

    /** The milestone that ports a {@code std} module's rows (ADR-0026 §8). */
    static int milestoneOf(String module) {
        return switch (module) {
            case "std/bits", "std/value", "std/address" -> 2;
            default -> 4;
        };
    }

    private static final class Walk {
        final Ir.Program p;
        final List<Syntax.Import> imports;

        Walk(Ir.Program p, List<Syntax.Import> imports) {
            this.p = p;
            this.imports = imports;
        }

        /**
         * The position of the import that brings what a refusal names (#229 final pass D46, D55), as the parser records it;
         * 1:1 when none matches (the source was not given, or no longer lexes).
         */
        Pos importAt(java.util.function.Predicate<Syntax.Import> brings) {
            for (Syntax.Import i : imports) if (i.pos() != null && i.from() != null && brings.test(i)) return i.pos();
            return new Pos(1, 1);
        }

        /** The {@code java:} import of {@code fqcn}. */
        Pos javaImportAt(String fqcn) {
            return importAt(i -> !i.contract() && i.from().equals("java:" + fqcn));
        }

        /** The contract import that brings {@code contract}. */
        Pos contractImportAt(String contract) {
            return importAt(i -> i.contract() && i.names().contains(contract));
        }

        void program() {
            Pos top = p.state() != null ? p.state().pos() : new Pos(1, 1);
            // M4: a .jsc library file is checked as its own program (its types and fns, below); its Aiken code is written into
            // each contract that imports it (JscV2.lowerAiken), never on its own.
            // java: first, with the site of a call when there is one (JSC1402 is the more precise refusal).
            if (!p.javaLibraries().isEmpty()) {
                Pos site = firstJavaCall();
                throw javaImport(site != null ? site : javaImportAt(p.javaLibraries().get(0).fqcn()), "the java: import of " + p.javaLibraries().get(0).fqcn());
            }
            // M4: the .jsc libraries a contract imports (transitively), each gated as the contract's own types and fns are: their
            // types are written into its types module and their fns into its transitions module (AikenEmitter).
            // M2c: an imported contract's types are written into this contract's types.ak (M4: a BigMap among them is a
            // MerkleMap, the support library's type; the imported contract's own build is gated through imports()).
            for (Ir.ContractOption o : p.options()) {
                if (OPTIONS.contains(o.name())) continue;
                throw refuse(top, "the contract option " + o.name(), 4);
            }
            // M3: owned types (keyed too) are records here; their Holding, ids and lists are the validator's.
            // Names (reserved type names, a fn and a method of one name): JSC1400 too. A library's names are refused at its
            // import, as its code is (F45).
            try {
                new AikenNames(p);
            } catch (InLibrary x) {
                throw placed(x.library, x.refusal);
            }
            if (p.state() != null) record(p.state());
            for (Ir.RecordType r : p.records().values()) record(r);
            for (Ir.EnumType e : p.enums().values()) for (Ir.RecordType v : e.variants().values()) record(v);
            if (p.params() != null) record(p.params());
            for (Ir.Foreign f : AikenEmitter.foreign(p)) {
                record(f.state());
                for (Ir.RecordType r : f.records().values()) record(r);
                for (Ir.EnumType e : f.enums().values()) for (Ir.RecordType v : e.variants().values()) record(v);
            }
            for (Ir.Invariant inv : p.invariants()) block(inv.body());
            for (Ir.Method m : p.methods()) method(m);
            for (Ir.Fn f : p.fns()) fn(f);
            for (Ir.Library l : p.libraries()) {
                try {
                    for (Ir.RecordType r : l.records().values()) record(r);
                    for (Ir.EnumType e : l.enums().values()) for (Ir.RecordType v : e.variants().values()) record(v);
                    for (Ir.Fn f : l.fns()) fn(f);
                } catch (JscException e) {
                    // A refusal inside a library is placed at the main source's import that brings that library (#229 D55,
                    // D60; F45 on ADR r26: the import that names it, else the first that brings it through other libraries),
                    // with the library's own file, line and column.
                    throw placed(l, e);
                }
            }
        }

        /** Each library's import in the main source, by module id ({@link AikenGate#libraryImports}); empty when unknown. */
        Map<String, Pos> libraryImports = Map.of();

        /** {@code e}, a refusal of {@code l}'s code or names, placed at {@code l}'s import ({@link AikenGate#inLibrary}). */
        JscException placed(Ir.Library l, JscException e) {
            return placedAt(libraryImportAt(imports, libraryImports, l), l, e);
        }

        private void fn(Ir.Fn f) {
            for (Ir.Local l : f.params()) type(l.type, l.pos);
            type(f.ret(), f.pos());
            block(f.body());
        }

        /**
         * A java: import's first call site, by a walk that refuses nothing else ({@code javaOnly}): JSC1402 there; at the
         * file's start when the import is never called.
         */
        Pos firstJavaCall() {
            var w = new Walk(p, imports);
            w.javaOnly = true;
            for (Ir.Method m : p.methods()) w.block(m.body());
            for (Ir.Fn f : p.fns()) w.block(f.body());
            return null;
        }

        /** Set for {@link #firstJavaCall}: only a java: call is refused, every other refusal is skipped. */
        boolean javaOnly;

        /** Throws {@code e}, unless this walk looks only for a java: call. */
        void fail(JscException e) {
            if (!javaOnly) throw e;
        }

        void record(Ir.RecordType r) {
            r.fields().values().forEach(t -> type(t, r.pos()));
        }

        void method(Ir.Method m) {
            // Every kind is ported (M3 adds the owned methods, the purposes' handlers and init migrate): exhaustive, so a
            // kind added to the IR does not compile until it is classified.
            switch (m.kind()) {
                case INIT, ACTION, DESTROY, VIEW, OWNED_INIT, OWNED_ACTION, OWNED_DESTROY, WITHDRAW, CERTIFY, VOTE, PROPOSE, MIGRATE -> { }
            }
            // M3 (the coordinator's decision 4): fail closed on ctx in a certify, vote or propose handler. These handlers take
            // the params and the purpose's data only (ADR-0010 D1: the checker refuses caller, the window and funds there and
            // never marks them as using ctx), and the binding names no ctx role for them, so the processor would have no Ctx
            // to pass. Should a later change mark one, it is refused here rather than emitted, until it is ported and tested.
            if (m.usesCtx() && (m.kind() == Ir.Kind.CERTIFY || m.kind() == Ir.Kind.VOTE || m.kind() == Ir.Kind.PROPOSE)) {
                Pos at = m.pos() == null ? new Pos(1, 1) : m.pos();
                String kind = m.kind().name().toLowerCase();
                throw new JscException(at.line(), at.col(), "JSC1400", "the " + kind + " handler " + m.name() + " uses ctx (caller, now, balance,"
                        + " received or a time check), which the Aiken backend does not support in a " + kind + " handler yet (ADR-0026 M3"
                        + " refuses it rather than build a handler without the Ctx the Java lowering reads); build with onchain = julc");
            }
            for (Ir.Mod mod : m.mods()) {
                if (MODIFIERS.contains(mod.name())) continue;
                throw refuse(m.pos(), "the modifier " + mod.name() + " (on " + m.name() + ")", 4);
            }
            for (Ir.Read r : m.reads()) type(r.local().type, r.local().pos);
            Ir.Mod rv = m.receives();
            if (rv != null && rv.type() != null) type(rv.type(), m.pos());
            // M3: an owned method's shared state, a move's destination, an admitted object; a migrate's prior state.
            if (m.owned() != null) {
                for (Ir.Local l : java.util.Arrays.asList(m.owned().shared(), m.owned().into(), m.owned().arriving())) if (l != null) type(l.type, l.pos);
            }
            if (m.migration() != null) type(m.migration().old().type, m.migration().old().pos);
            for (Ir.Local l : m.params()) type(l.type, l.pos);
            if (m.resultType() != null) type(m.resultType(), m.pos());
            block(m.body());
        }

        void block(Ir.Block b) {
            if (b == null) return;
            for (Ir.Stmt s : b.stmts()) stmt(s);
            if (b.result() != null) expr(b.result());
        }

        void stmt(Ir.Stmt s) {
            switch (s) {
                case Ir.Let l -> {
                    type(l.local().type, l.pos());
                    expr(l.value());
                }
                case Ir.Require r -> expr(r.cond());
                case Ir.Pay y -> {
                    expr(y.to());
                    expr(y.amount());
                }
                case Ir.If i -> {
                    for (Ir.Branch b : i.branches()) {
                        expr(b.cond());
                        block(b.then());
                    }
                    block(i.otherwise());
                }
                case Ir.For f -> {
                    type(f.var().type, f.pos());
                    expr(f.list());
                    block(f.body());
                }
                case Ir.MatchStmt m -> {
                    expr(m.scrutinee());
                    arms(m.arms());
                }
                case Ir.Send x -> {
                    expr(x.to());
                    expr(x.value());
                    if (x.datum() != null) expr(x.datum());
                }
                case Ir.Mint x -> {
                    expr(x.name());
                    expr(x.qty());
                }
                case Ir.Accept x -> expr(x.value());
                case Ir.Emit x -> expr(x.event());
                case Ir.Deposit x -> {
                    expr(x.target());
                    expr(x.value());
                    expr(x.memo());
                }
            }
        }

        void arms(List<Ir.Arm> arms) {
            for (Ir.Arm a : arms) {
                for (Ir.Local l : a.binds()) type(l.type, a.pos());
                block(a.body());
            }
        }

        void exprs(List<Ir.Expr> es) {
            for (Ir.Expr e : es) expr(e);
        }

        void expr(Ir.Expr e) {
            type(e.type(), e.pos());
            switch (e) {
                case Ir.Lit l -> { }
                case Ir.LocalRef r -> { }
                case Ir.StateRef s -> { }
                case Ir.StateField s -> { }
                case Ir.CtxRef c -> {
                    if (!CTX.contains(c.name())) fail(refuse(c.pos(), "the transaction fact " + c.name(), 4));
                }
                case Ir.NoneLit n -> { }
                case Ir.SomeOf s -> expr(s.value());
                case Ir.GetField g -> expr(g.target());
                case Ir.New n -> exprs(n.values());
                case Ir.CallFn c -> exprs(c.args());
                case Ir.CallStd c -> {
                    String why = NOT_PORTABLE.get(c.binding().module() + "." + c.binding().name());
                    if (why != null) fail(notPortable(c.pos(), why));
                    else if (AikenStd.row(c.binding()) == null) {
                        fail(refuse(c.pos(), c.binding().module() + "'s " + c.binding().name(), milestoneOf(c.binding().module())));
                    }
                    // M4: indexOf over a type holding a Value is ported: AikenEmitter's indexOf helper compares its elements as
                    // the Java lowering's indexOf__ does (a Value made canonical, D6).
                    exprs(c.args());
                }
                case Ir.CallJava c -> throw javaImport(c.pos(), "a call of the java: library " + c.library() + " (" + c.fn() + ")");
                case Ir.Prelude c -> {
                    if (!PRELUDE.contains(c.op())) fail(refuse(c.pos(), "the prelude's " + c.op(), 4));
                    exprs(c.args());
                }
                case Ir.TimePred t -> expr(t.threshold());
                case Ir.ListLit l -> {
                    exprs(l.items());
                    if (l.rest() != null) expr(l.rest());
                }
                case Ir.Neg n -> expr(n.operand());
                case Ir.Not n -> expr(n.operand());
                case Ir.Arith a -> {
                    expr(a.left());
                    expr(a.right());
                }
                case Ir.Compare c -> {
                    expr(c.left());
                    expr(c.right());
                }
                case Ir.Equals q -> {
                    type(q.operand(), q.pos());
                    expr(q.left());
                    expr(q.right());
                }
                case Ir.Logic l -> {
                    expr(l.left());
                    expr(l.right());
                }
                case Ir.Cond c -> {
                    expr(c.cond());
                    expr(c.then());
                    expr(c.otherwise());
                }
                case Ir.Coalesce c -> {
                    expr(c.option());
                    expr(c.dflt());
                }
                case Ir.BlockValue b -> block(b.block());
                case Ir.IfValue i -> {
                    for (Ir.Branch b : i.branches()) {
                        expr(b.cond());
                        block(b.then());
                    }
                    block(i.otherwise());
                }
                case Ir.ListProp l -> {
                    if (!LIST_PROPS.contains(l.op())) fail(refuse(l.pos(), "the list property " + l.op(), 4));
                    expr(l.list());
                }
                case Ir.Concat c -> {
                    expr(c.left());
                    expr(c.right());
                }
                case Ir.Contains c -> {
                    type(c.elem(), c.pos());
                    expr(c.list());
                    expr(c.value());
                }
                case Ir.Hof h -> {
                    if (!LIST_HOFS.contains(h.kind())) fail(refuse(h.pos(), "the list operation " + h.kind(), 4));
                    type(h.x().type, h.pos());
                    expr(h.list());
                    block(h.body());
                }
                case Ir.Fold f -> {
                    type(f.acc().type, f.pos());
                    type(f.x().type, f.pos());
                    expr(f.list());
                    expr(f.init());
                    block(f.body());
                }
                case Ir.Variant v -> exprs(v.values());
                case Ir.Match m -> {
                    expr(m.scrutinee());
                    arms(m.arms());
                }
                case Ir.Range r -> {
                    expr(r.from());
                    expr(r.to());
                }
                case Ir.ListArg l -> {
                    if (!LIST_ARGS.contains(l.op())) fail(refuse(l.pos(), "the list operation " + l.op(), 4));
                    expr(l.list());
                    expr(l.arg());
                }
                case Ir.MapEmpty m -> { }
                case Ir.MapOp m -> {
                    if (!MAP_OPS.contains(m.op())) fail(refuse(m.pos(), "the map operation " + m.op(), 4));
                    // M3: a LedgerMap is read only (the checker's), so only its reads have twins.
                    if (m.map().type() instanceof Ty.LedgerMapT && !LEDGER_MAP_OPS.contains(m.op())) fail(refuse(m.pos(), "the LedgerMap operation " + m.op(), 4));
                    expr(m.map());
                    exprs(m.args());
                }
                case Ir.MapHof m -> {
                    if (!MAP_HOFS.contains(m.kind())) fail(refuse(m.pos(), "the map operation " + m.kind(), 4));
                    expr(m.map());
                    block(m.body());
                }
                case Ir.MapFold m -> {
                    expr(m.map());
                    expr(m.init());
                    block(m.body());
                }
                // M4: BigMap state (the support library's joust/bigmap; the claims are the validator's, by the map
                // verifier's hash, ADR-0026 D8).
                case Ir.BigEmpty m -> { }
                case Ir.BigOp m -> {
                    if (!BIG_OPS.contains(m.op())) fail(refuse(m.pos(), "the BigMap operation " + m.op(), 4));
                    expr(m.map());
                    exprs(m.args());
                }
                case Ir.FundsRef f -> {
                    if (!FUNDS.contains(f.field())) fail(refuse(f.pos(), "funds." + f.field(), 4));
                }
                case Ir.LedgerOp o -> {
                    if (AikenStd.LEDGER.get(o.op()) == null) fail(refuse(o.pos(), "the ledger operation " + o.op(), 4));
                    exprs(o.args());
                }
                case Ir.ParamsRef r -> { }
                case Ir.DepositField d -> {
                    if (!DEPOSIT_FIELDS.contains(d.field())) fail(refuse(d.pos(), "a deposit's " + d.field(), 4));
                    expr(d.target());
                }
            }
        }

        /**
         * The types M1 to M3 port: Int, Bool, Bytes, Key, Hash, records, enums, Option and List of them (M1); inline
         * maps, Value, Address, Credential, instances, deposits and imported contracts' types (M2); the purposes' ledger
         * types and LedgerMaps (M3: joust/ledger's certificate types, review F19 on #226, and the stdlib's cardano/governance).
         */
        /** Set for {@link #types}: each type visited. */
        Set<Ty> seen;

        void type(Ty t, Pos pos) {
            if (t == null) return;
            if (seen != null) seen.add(t);
            switch (t) {
                case Ty.Prim pr -> { }
                case Ty.ListT l -> type(l.elem(), pos);
                case Ty.OptT o -> type(o.elem(), pos);
                case Ty.Rec r -> { }
                case Ty.EnumT en -> { }
                case Ty.MapT m -> {
                    type(m.key(), pos);
                    type(m.val(), pos);
                }
                case Ty.Ledger l -> { }
                case Ty.Instance i -> { }
                case Ty.DepositT d -> {
                    if (d.memo() != null) type(d.memo(), pos);
                }
                case Ty.BigMapT m -> {
                    // M4: keys are byte strings (Bytes, Key, Hash) and values Int or Bytes (the checker's D7 rule).
                    if (!Ty.isBytes(m.key()) || !(m.val().equals(Ty.INT) || m.val().equals(Ty.BYTES))) {
                        fail(refuse(pos, "a BigMap (" + Ty.show(t) + ")", 4));
                    }
                }
                case Ty.Gov g -> {
                    // An allow-list (review C7 on #243): the ledger types the emitter has a declaration for (AikenGov's
                    // table). The checker never binds a PlutusData field (JSC1320), and no other name reaches here today.
                    if (g.equals(Gov.DATA) || !AikenGov.supported(g.name())) fail(refuse(pos, "the ledger type " + g.name(), 4));
                }
                case Ty.LedgerMapT m -> {
                    type(m.key(), pos);
                    type(m.val(), pos);
                }
            }
        }
    }
}
