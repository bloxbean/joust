package org.julclang.state.dsl.v2;

import java.util.*;

/**
 * The message keys of the generated checks (ADR-0018 D12, r12, r14), computed once from the IR for every emitter that
 * writes them: the {@link JavaEmitter} (the JuLC lowering) and the {@link AikenEmitter} (ADR-0026 D3: "one shared table
 * in the dsl produces the keys for both emitters"), so a refusal raises the same key on both backends (ADR-0026 I8).
 * <p>
 * A key is {@code #<kind>:<redeemer>.<n>}. The redeemer is the method's constructor in the ABI manifest ({@code spend2}:
 * the third spend constructor; {@code mint0}: the init's {@code CreateInstance}; {@code intent1}: the second
 * {@code IntentCall} variant, for a {@code batched only} action, which has none); {@code n} is the redeemer field an
 * input check guards ({@code input}), or the effect statement's ordinal per kind in the method, in source order from 1
 * ({@code pay}, {@code send}, …). Only ABI facts and source order.
 */
final class MessageKeys {
    private MessageKeys() {}

    /**
     * Each method's redeemer in the ABI manifest, by name: {@code spend<i>} for an action or destroy with a spend
     * constructor ({@link Abi#spendOrder}), {@code intent<k>} for a {@code batched only} action ({@link Abi#intentOrder}),
     * {@code mint<2+k>} for an owned init (after CreateInstance and BurnInstance).
     */
    static Map<String, String> redeemers(Ir.Program p) {
        var redeemers = new HashMap<String, String>();
        List<Ir.Method> spend = Abi.spendOrder(p), intents = Abi.intentOrder(p);
        for (int i = 0; i < spend.size(); i++) redeemers.put(spend.get(i).name(), "spend" + i);
        for (int k = 0; k < intents.size(); k++) redeemers.putIfAbsent(intents.get(k).name(), "intent" + k);
        // M3a: an owned init's key names its mint redeemer constructor, after CreateInstance and BurnInstance (D12).
        List<Ir.Method> creations = Abi.ownedInits(p);
        for (int k = 0; k < creations.size(); k++) redeemers.put(creations.get(k).name(), "mint" + (2 + k));
        return redeemers;
    }

    /** The redeemer a method's keys name ({@code redeemers} from {@link #redeemers}); null for a view. */
    static String redeemer(Ir.Program p, Map<String, String> redeemers, Ir.Method m) {
        return switch (m.kind()) {
            case INIT -> "mint0";
            case ACTION, DESTROY, OWNED_INIT, OWNED_ACTION, OWNED_DESTROY -> redeemers.get(m.name());
            case VIEW -> null;
            // M3c: a withdraw handler's redeemer is Rewards (the only constructor of its purpose); the others carry nothing;
            // the adoption's is the mint redeemer's Adopt, last in the Lifecycle.
            case WITHDRAW -> "withdraw0";
            case CERTIFY, VOTE, PROPOSE -> m.kind().name().toLowerCase() + "0";
            case MIGRATE -> "mint" + Abi.adoptIndex(p);
        };
    }

    /** {@code #<kind>:<redeemer>.<n>}. */
    static String key(String kind, String redeemer, int n) {
        return "#" + kind + ":" + redeemer + "." + n;
    }

    /**
     * The redeemer field a checked parameter of {@code m} is: a CreateInstance's fields start with the seed (ABI
     * manifest); M3a: an owned init's fields start with the seed and the instance, a move's with its destination; M3c: a
     * withdrawal's arguments follow Rewards' marker, an adoption's follow Adopt's seed.
     */
    static int inputField(Ir.Method m, Ir.Local l) {
        return m.params().indexOf(l) + (m.kind() == Ir.Kind.INIT || m.kind() == Ir.Kind.WITHDRAW || m.kind() == Ir.Kind.MIGRATE ? 1
                : m.kind() == Ir.Kind.OWNED_INIT ? 2 : m.owned() != null && m.owned().into() != null ? 1 : 0);
    }

    /**
     * The effect statements of a method body, by kind ({@code pay}, {@code send}, {@code mint} for mint and burn,
     * {@code accept}, {@code deposit}) and position, numbered per kind in source order from 1 (iterative: J18).
     */
    static Map<String, Map<Syntax.Pos, Integer>> ordinals(Ir.Block body) {
        var found = new TreeMap<String, List<Syntax.Pos>>();
        var work = new ArrayDeque<Ir.Block>();
        work.push(body);
        while (!work.isEmpty()) {
            Ir.Block b = work.pop();
            if (b == null) continue;
            for (Ir.Stmt st : b.stmts()) {
                switch (st) {
                    case Ir.Pay y -> found.computeIfAbsent("pay", k -> new ArrayList<>()).add(y.pos());
                    case Ir.Send y -> found.computeIfAbsent("send", k -> new ArrayList<>()).add(y.pos());
                    case Ir.Mint y -> found.computeIfAbsent("mint", k -> new ArrayList<>()).add(y.pos());
                    case Ir.Accept y -> found.computeIfAbsent("accept", k -> new ArrayList<>()).add(y.pos());
                    case Ir.Deposit y -> found.computeIfAbsent("deposit", k -> new ArrayList<>()).add(y.pos());
                    case Ir.If i -> {
                        for (Ir.Branch br : i.branches()) work.push(br.then());
                        if (i.otherwise() != null) work.push(i.otherwise());
                    }
                    case Ir.For f -> work.push(f.body());
                    case Ir.MatchStmt m -> m.arms().forEach(a -> work.push(a.body()));
                    default -> {
                    }
                }
            }
        }
        var out = new HashMap<String, Map<Syntax.Pos, Integer>>();
        found.forEach((kind, ps) -> {
            ps.sort(Comparator.comparingInt(Syntax.Pos::line).thenComparingInt(Syntax.Pos::col));
            var m = new HashMap<Syntax.Pos, Integer>();
            for (Syntax.Pos q : ps) m.putIfAbsent(q, m.size() + 1);
            out.put(kind, m);
        });
        return out;
    }
}
