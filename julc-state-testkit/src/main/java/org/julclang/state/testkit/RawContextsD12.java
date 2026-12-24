package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADR-0026 D12's refuse-more classes that a rule 8 edit ({@link RawContexts}, {@link RawContextsExtra},
 * {@link RawContextsMaps}) can reach: where the Aiken validator may refuse an edited context that the JuLC validator
 * accepts. Every rule 8 gate (the processor's, the examples' and the toolchain's legs) uses this one definition, m3c's
 * exact-position classifier (#245 r4 C118, review F48 and F49, #253's migrate, #253 r5's rulings 1-4, A and B, C192,
 * C196), established on the evaluated arm ({@link RawArm}): the arm, the reads it declares and the reference inputs they
 * select, the own policy, the instance or object id, and the selected input's position. #262 C317, V1006: no class is
 * decided by shape (a datum at the script's address, a reference input holding some 32-byte token).
 * <ul>
 *   <li>Class 1/2: the datum of the reference input a read state of the arm resolves to, as both validators select it
 *   ({@link RawArm#reads}; its read number n: the entry key {@code #read:<word>.<n>}).</li>
 *   <li>Class 2: the own input's datum (the own state's typed decode), only where the spent output is at a script and holds
 *   exactly one own instance or object token of quantity 1 ({@link #ownTokenKind}, ruling A's fungible tokens aside,
 *   #262 C323); the spent datum under another constructor (ruling 4, B: {@link #innerConstructor}); and M3's positions:
 *   an owned call's shared state and a creation's instance state (the reference input {@link RawArm#sharedAt} selects), a
 *   migrate's prior state ({@link RawArm#migratedAt}), a move's destination, an intent on the batch.</li>
 *   <li>Class 3: a deposit claim's {@code by} in the arm's output registry, the claim into the arm's continuing output.</li>
 *   <li>Class 4 (rulings 1-3): on the arm of the script info's own purpose, the Publishing purpose's certificate and the
 *   Proposing purpose's proposal procedure (field 1) with a field more, and an action id of this voter's ballot (the voter
 *   the Voting purpose names, by value) with a field more (#262 C327: both indices in range, the action id a
 *   {@code GovernanceActionId}).</li>
 * </ul>
 * An arm without a word (no description, a redeemer the description lists for no arm, #262 C323) has no position. A
 * purpose handler's arm is the description's one Unit handler for the purpose, whatever the redeemer (a quorum's
 * approvals, for one: RawArm.of). Each edit that falls outside these classes must get equal verdicts. The edits inside
 * the map verifier's MapClaims redeemer are in no class.
 */
public final class RawContextsD12 {
    private RawContextsD12() {}

    /** RawContextsExtra's inner-constructor family names (the retag carried into the continuing output, or the spent input's only). */
    public static final Pattern INNER = Pattern.compile("^inputs (\\d+): resolved datum inner constructor \\d+( \\(the spent input only\\))?$");
    static final Pattern ACTION_ID = Pattern.compile("^voter (\\d+)'s action id (\\d+) with a field more$");
    /** RawContexts' datum edits ({@code tag 3}, {@code field replaced by ...}). */
    static final Pattern DATUM = Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag 3|field replaced by .*)$");
    static final Pattern DEPOSIT_BY = Pattern.compile("^redeemer (\\d+) list \\[1\\]: element (\\d+) field 1 replaced by .*$");

    /** {@link #position(RawContexts.Variant, PlutusData, RawArm, boolean)} for a contract with no fungible kind. */
    public static RawI8.Position position(RawContexts.Variant v, PlutusData context, RawArm arm) {
        return position(v, context, arm, false);
    }

    /**
     * The D12 position of the edit {@code v} of {@code context} (the context it edits) on its evaluated arm {@code arm}, or
     * null when it is in none; {@code fungibleKind} whether the contract mints fungible tokens by action (ruling A).
     */
    public static RawI8.Position position(RawContexts.Variant v, PlutusData context, RawArm arm, boolean fungibleKind) {
        if (arm == null || arm.word() == null) return null;
        var purposeField = purposeField(v, context, arm);
        if (purposeField != null) return purposeField;
        var claim = depositClaimBy(v, context, arm);
        if (claim != null) return claim;
        var inner = INNER.matcher(v.name());
        if (inner.matches()) return innerConstructor(v, context, arm, Integer.parseInt(inner.group(1)), fungibleKind);
        Matcher m = DATUM.matcher(v.name());
        if (!m.matches()) return null;
        var sc = (ConstrData) context;
        var info = (ConstrData) sc.fields().get(0);
        int at = Integer.parseInt(m.group(2));
        var purpose = (ConstrData) sc.fields().get(2);
        boolean spend = purpose.constructorTag().equals(BigInteger.ONE);
        List<PlutusData> ins = ((ListData) info.fields().get(0)).items();
        // The spent input's script hash: the own policy (a spend's: its instance and objects are under it).
        byte[] own = null;
        if (purpose.constructorTag().signum() == 0 && purpose.fields().get(0) instanceof BytesData pol) own = pol.value();   // a mint: its policy
        if (spend) {
            for (PlutusData i : ins) {
                var c = (ConstrData) i;
                if (c.fields().get(0).equals(purpose.fields().get(0))) own = RawArm.scriptHash((ConstrData) c.fields().get(1));
            }
        }
        if (m.group(1).equals("reference inputs")) {
            var ri = (ConstrData) ((ListData) info.fields().get(1)).items().get(at);
            int n = arm.reads().indexOf(ri.fields().get(0)) + 1;
            if (n > 0) {
                return new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", arm.word(), "#read:" + arm.word() + "." + n, n);
            }
            // #245 r4 (M3): an owned call's shared state (policies.shared; D12 class 2, "shared ... object state"). #253 r5
            // C196: only the reference input both validators read it from (RawArm.sharedAt: the first holding exactly one
            // token of the instance the held object names, at the state address), never another instance's or a duplicate.
            if (arm.shared() && spend && arm.sharedAt() == at) {
                return new RawI8.Position("2", "D12 class 2: an owned call's shared state (M3)", arm.word(), null, 0);
            }
            // #245 r4 (M3, coordinator r30 (a)): an owned or keyed creation's instance state: the reference input at the own
            // address holding the own instance token. Only init's and the instance's continuing outputs write that datum,
            // each deep-checked (inline datum == the result). Review F48: only a creation reading the instance
            // (recipe.shared), and only the instance its redeemer names.
            // #253 r5 C196: the reference input sharedState selects for that instance (RawArm.sharedAt), as for a shared call.
            if (arm.creation() && !spend && arm.sharedAt() == at) {
                return new RawI8.Position("2", "D12 class 2: a creation's instance state (M3)", arm.word(), null, 0);
            }
            return null;   // a reference input no read or shared state of this arm resolves to
        }
        // #253 (M3, D12 class 2: a migrate's prior state): the adopted instance's input, the one the redeemer's seed names, at
        // the script address of the instance the migrate's read names, holding its token (RawArm.migrated). The prior
        // state is written by the previous version's JOUST validator, whose outputs are deep-checked.
        // #253 r5 C192: only the input the seed selects (the last under its out-ref, RawArm.migratedAt).
        if (arm.migrated() != null && arm.migratedAt() == at) {
            return new RawI8.Position("2", "D12 class 2: a migrate's prior state (M3)", arm.word(), null, 0);
        }
        if (!spend) return null;
        var in = (ConstrData) ins.get(at);
        var o = (ConstrData) in.fields().get(1);
        // The own input's datum: the own state's typed decode (class 2). #262 C323 (D12 r34): only where the spent output is at
        // a script and holds exactly one own instance or object token of quantity 1 (ruling A's fungible tokens aside), the
        // state the validator resolves; else no position.
        if (in.fields().get(0).equals(purpose.fields().get(0))) {
            return own != null && ownTokenKind(o, own, fungibleKind) != null
                    ? new RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0) : null;
        }
        // #245 r4 (M3): a move's destination (policies.into): the input at the own address holding the own instance token the
        // redeemer's field 0 names (D12 class 2, "a move's destination").
        if (arm.into() && own != null && sc.fields().get(1) instanceof ConstrData r && !r.fields().isEmpty()
                && r.fields().get(0) instanceof BytesData into && Arrays.equals(RawArm.scriptHash(o), own)
                && Arrays.equals(RawArm.instanceName(o, own), into.value())) {
            return new RawI8.Position("2", "D12 class 2: a move's destination (M3)", arm.word(), null, 0);
        }
        // #245 r4 (M3, coordinator r30 (b)): an intent's datum on the batch arm: an input at the own address holding an own
        // 0x49 token. Only CreateIntent writes it: the output's datum == the MINT redeemer's intent, which JuLC's strict
        // boundary check (Lifecycle) and Aiken's typed redeemer check whole (PoolTest#createIntent_aMalformedIntent...).
        // Review F49: only an intent whose field 0 (its instance) is the instance being batched (the spent input's).
        byte[] batched = null;
        for (PlutusData i : ins) {
            var c = (ConstrData) i;
            if (c.fields().get(0).equals(purpose.fields().get(0)) && own != null) batched = RawArm.instanceName((ConstrData) c.fields().get(1), own);
        }
        PlutusData intent = RawArm.inline(o);
        if (arm.batch() && own != null && batched != null && Arrays.equals(RawArm.scriptHash(o), own) && RawArm.holdsIntent(o, own)
                && intent instanceof ConstrData id && !id.fields().isEmpty() && id.fields().get(0) instanceof BytesData of
                && Arrays.equals(of.value(), batched)) {
            return new RawI8.Position("2", "D12 class 2: an intent on the batch (M3)", arm.word(), null, 0);
        }
        return null;   // another input's datum is no state this arm decodes in a D12 class
    }

    /**
     * #253 r5, the coordinator's rulings 1-3 (D12 class 4, a purpose's field): on the arm of the script info's own purpose
     * only, (1) the Publishing script info's field 1 (the certificate) with a field more, on a certify arm; (2) the
     * Proposing script info's field 1 (the proposal procedure) with a field more, on a propose arm; (3) a voter's action id
     * with a field more, on a vote arm, only where that voter is the one the Voting script info's field 0 names (resolved by
     * value in the context, never by index). The arm is the purpose's handler as {@link RawArm#of} resolves it (a Unit
     * handler, the description's one for its purpose, whatever the redeemer: MapVotes' quorum approvals); an arm without a
     * word has none (#262 C323). #262 C327: the voter's and the action id's indices in range, the voter's
     * ballot a map, and the action id a {@code GovernanceActionId} ({@code Constr 0 [transaction id, index]}). Else null.
     */
    public static RawI8.Position purposeField(RawContexts.Variant v, PlutusData context, RawArm arm) {
        var sc = (ConstrData) context;
        if (!(sc.fields().get(2) instanceof ConstrData si)) return null;
        int purpose = si.constructorTag().intValueExact();
        String w = arm.word();
        if (w == null) return null;
        if (v.list().equals("script info") && si.fields().size() == 2) {
            if (purpose == 3 && w.startsWith("certify") && v.name().equals("script info (purpose 3): field 1 with a field more")) {
                return new RawI8.Position("4", "D12 class 4: the Publishing purpose's certificate (field 1)", w, null, 0);
            }
            if (purpose == 5 && w.startsWith("propose") && v.name().equals("script info (purpose 5): field 1 with a field more")) {
                return new RawI8.Position("4", "D12 class 4: the Proposing purpose's proposal procedure (field 1)", w, null, 0);
            }
            return null;
        }
        Matcher m = ACTION_ID.matcher(v.name());
        if (v.list().equals("votes") && purpose == 4 && w.startsWith("vote") && si.fields().size() == 1 && m.matches()) {
            var info = (ConstrData) sc.fields().get(0);
            if (info.fields().size() <= 12 || !(info.fields().get(12) instanceof MapData votes)) return null;
            int at = Integer.parseInt(m.group(1)), action = Integer.parseInt(m.group(2));
            if (at >= votes.entries().size() || !RawTranslation.same(votes.entries().get(at).key(), si.fields().get(0))) return null;   // another voter's
            if (!(votes.entries().get(at).value() instanceof MapData ballot) || action >= ballot.entries().size()) return null;   // no such action id
            if (!(ballot.entries().get(action).key() instanceof ConstrData id) || !id.constructorTag().equals(BigInteger.ZERO)
                    || id.fields().size() != 2) return null;   // no GovernanceActionId at that position
            return new RawI8.Position("4", "D12 class 4: the Voting purpose's voter's action id", w, null, 0);
        }
        return null;
    }

    /**
     * #253 r5, the coordinator's ruling 4 (D12 class 2): the resolved datum under another constructor, admitted only at the
     * arm's own state as the validator resolves it: on a spend, the spent input (the script info's out-ref, at this index),
     * at the own script, holding the own state's token ({@link #ownTokenKind}: an instance's or an object's, quantity 1).
     * The edited context must be exactly the base with that input's inline datum {@code d} retagged to {@code r} (the same
     * fields, another constructor), the script info's datum argument with it, and (ruling B) at most one more position: the
     * arm's resolved continuing output ({@link RawArm#continuing}, the exact index) whose base
     * inline datum is {@code d} itself, retagged to {@code r} (the same retag at the same path: the own state carried
     * through by the method). Anything else: null ({@link #innerWhyNot} says why).
     */
    public static RawI8.Position innerConstructor(RawContexts.Variant v, PlutusData context, RawArm arm, int at, boolean fungibleKind) {
        if (innerWhyNot(v, context, arm, at, fungibleKind) != null) return null;
        var o = spentOutput(context, at);
        String kind = ownTokenKind(o, RawArm.scriptHash(o), fungibleKind);
        PlutusData edited = v.edit().apply(context, k -> k);
        boolean carried = !same(edited, retagged(context, at, -1, inlineDatum(spentOutput(edited, at))));
        return new RawI8.Position("2", "D12 class 2: the inner constructor of the " + kind + " (the spent input"
                + (carried ? ", carried into the continuing output" : "") + ")", arm.word(), null, 0);
    }

    public static RawI8.Position innerConstructor(RawContexts.Variant v, PlutusData context, RawArm arm, int at) {
        return innerConstructor(v, context, arm, at, false);
    }

    private static ConstrData spentOutput(PlutusData context, int at) {
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        return (ConstrData) ((ConstrData) ((ListData) info.fields().get(0)).items().get(at)).fields().get(1);
    }

    /** An output's inline datum, or null. */
    private static PlutusData inlineDatum(ConstrData o) {
        return o.fields().size() == 4 && o.fields().get(2) instanceof ConstrData od && od.constructorTag().equals(BigInteger.TWO)
                && od.fields().size() == 1 ? od.fields().get(0) : null;
    }

    private static ConstrData withInlineDatum(ConstrData o, PlutusData d) {
        var fs = new ArrayList<>(o.fields());
        fs.set(2, new ConstrData(2, List.of(d)));
        return new ConstrData(o.constructorTag().intValueExact(), fs);
    }

    /**
     * The base {@code context} with input {@code at}'s inline datum and the script info's datum argument as {@code r}, and
     * output {@code out}'s inline datum too when {@code out >= 0}.
     */
    public static PlutusData retagged(PlutusData context, int at, int out, PlutusData r) {
        var sc = (ConstrData) context;
        var info = (ConstrData) sc.fields().get(0);
        var ins = new ArrayList<>(((ListData) info.fields().get(0)).items());
        var in = (ConstrData) ins.get(at);
        var o = (ConstrData) in.fields().get(1);
        PlutusData to = Objects.requireNonNull(r);
        ins.set(at, new ConstrData(in.constructorTag().intValueExact(), List.of(in.fields().get(0), withInlineDatum(o, to))));
        var fs = new ArrayList<>(info.fields());
        fs.set(0, new ListData(ins));
        if (out >= 0) {
            var outs = new ArrayList<>(((ListData) info.fields().get(2)).items());
            outs.set(out, withInlineDatum((ConstrData) outs.get(out), to));
            fs.set(2, new ListData(outs));
        }
        var purpose = (ConstrData) sc.fields().get(2);
        var pf = new ArrayList<>(purpose.fields());
        pf.set(1, new ConstrData(0, List.of(to)));
        return new ConstrData(0, List.of(new ConstrData(info.constructorTag().intValueExact(), fs), sc.fields().get(1),
                new ConstrData(purpose.constructorTag().intValueExact(), pf)));
    }

    /** Why ruling 4 does not admit the edit (null: it does); reported with an unclassified refusal. */
    public static String innerWhyNot(RawContexts.Variant v, PlutusData context, RawArm arm, int at, boolean fungibleKind) {
        var sc = (ConstrData) context;
        var info = (ConstrData) sc.fields().get(0);
        var purpose = (ConstrData) sc.fields().get(2);
        if (!purpose.constructorTag().equals(BigInteger.ONE)) return "not a spend";
        List<PlutusData> ins = ((ListData) info.fields().get(0)).items();
        if (at >= ins.size()) return "no input " + at;
        var in = (ConstrData) ins.get(at);
        if (!same(in.fields().get(0), purpose.fields().get(0))) return "not the spent input";
        var o = (ConstrData) in.fields().get(1);
        byte[] own = RawArm.scriptHash(o);
        if (own == null) return "not at a script";
        if (ownTokenKind(o, own, fungibleKind) == null) {
            return "the spent input holds not exactly one own instance or object token (quantity 1) beside only the contract's fungible tokens";
        }
        PlutusData d = inlineDatum(o);
        if (!(d instanceof ConstrData dc)) return "the spent input has no inline constructor datum";
        if (!(purpose.fields().size() == 2 && purpose.fields().get(1) instanceof ConstrData sd && sd.constructorTag().equals(BigInteger.ZERO)
                && sd.fields().size() == 1 && same(sd.fields().get(0), d))) return "the script info's datum is not the spent input's";
        PlutusData edited = v.edit().apply(context, k -> k);
        var ei = (ConstrData) ((ConstrData) edited).fields().get(0);
        var eo = (ConstrData) ((ConstrData) ((ListData) ei.fields().get(0)).items().get(at)).fields().get(1);
        if (!(inlineDatum(eo) instanceof ConstrData r) || r.constructorTag().equals(dc.constructorTag())
                || !same(new ListData(r.fields()), new ListData(dc.fields()))) return "the spent datum is not retagged";
        if (same(edited, retagged(context, at, -1, r))) return null;
        // Ruling B: the only other position is the arm's resolved continuing output, whose base datum is d, retagged alike.
        int out = arm.continuing();
        if (out < 0) return "the edit changes another position too, and the arm resolves no continuing output (first: "
                + RawTranslation.difference(retagged(context, at, -1, r), edited, "") + ")";
        var outs = ((ListData) info.fields().get(2)).items();
        if (out >= outs.size() || !same(inlineDatum((ConstrData) outs.get(out)), d)) {
            return "the edit changes another position too, not the continuing output's datum equal to the spent one (first: "
                    + RawTranslation.difference(retagged(context, at, -1, r), edited, "") + ")";
        }
        if (same(edited, retagged(context, at, out, r))) return null;
        return "the edit changes a position besides the spent and continuing datums (first: "
                + RawTranslation.difference(retagged(context, at, out, r), edited, "") + ")";
    }

    public static String innerWhyNot(RawContexts.Variant v, PlutusData context, int at) {
        return innerWhyNot(v, context, RawArm.NONE, at, false);
    }

    /** Reserved kinds by name (CLAUDE.md, ADR-0016): instance 32 bytes; object 0x4F, intent 0x49, keyed 0x4B, 29 bytes. */
    public static boolean reservedName(byte[] b) {
        return b.length == 32 || b.length == 29 && (b[0] == 0x4F || b[0] == 0x49 || b[0] == 0x4B);
    }

    /**
     * "own state" or "Holding": the own-policy tokens of {@code o} are exactly one instance token (32 bytes) or one object
     * token (0x4F, 29 bytes), quantity 1. Ruling A (#253 r5): beside an instance token (and no 0x4F, 0x49 or 0x4B token),
     * further own-policy tokens are allowed when the contract has a fungible kind ({@code fungibleKind}: its Lifecycle mints
     * by action), each of a name no reserved kind's rule matches ({@link #reservedName}). Else null.
     */
    public static String ownTokenKind(ConstrData o, byte[] own, boolean fungibleKind) {
        if (!(o.fields().get(1) instanceof MapData value)) return null;
        int instances = 0, objects = 0, fungible = 0, other = 0;
        for (var e : value.entries()) {
            if (!(e.key() instanceof BytesData p) || !Arrays.equals(p.value(), own)) continue;
            if (!(e.value() instanceof MapData ts)) return null;
            for (var t : ts.entries()) {
                if (!(t.key() instanceof BytesData n) || !(t.value() instanceof IntData q)) return null;
                byte[] b = n.value();
                boolean one = q.value().equals(BigInteger.ONE);
                if (b.length == 32 && one) instances++;
                else if (b.length == 29 && b[0] == 0x4F && one) objects++;
                else if (!reservedName(b) && q.value().signum() > 0) fungible++;
                else other++;
            }
        }
        if (other > 0) return null;
        if (instances == 1 && objects == 0 && fungible == 0) return "own state";
        if (instances == 0 && objects == 1 && fungible == 0) return "Holding";
        if (instances == 1 && objects == 0 && fungibleKind) return "own state";
        return null;
    }

    public static String ownTokenKind(ConstrData o, byte[] own) {
        return ownTokenKind(o, own, false);
    }

    /**
     * D12 class 3 (#245 C87's edits; #245 r4 C118): a deposit claim's {@code by} (field 1) replaced inside the arm's output
     * registry: the redeemer of the Rewarding purpose of the registry's credential ({@link RawArm#outputVerifier}), which
     * the transaction withdraws from, on a receiving arm with a continuing output; its value {@code OutputClaims}
     * ({@code Constr 0 [sends, deposits]}), its deposits (list 1) holding {@code DepositClaim}s ({@code Constr 0 [I output,
     * by, value, memo]}), the claim into the arm's continuing output. Or null (an unrelated Rewarding redeemer of that
     * shape, no withdrawal, an arm that reads none, a claim into another output).
     */
    public static RawI8.Position depositClaimBy(RawContexts.Variant v, PlutusData context, RawArm arm) {
        if (!v.list().equals("redeemer values") || arm == null || arm.word() == null || !arm.readsRegistry() || !arm.receives()
                || arm.continuing() < 0) return null;
        var m = DEPOSIT_BY.matcher(v.name());
        if (!m.matches()) return null;
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        if (!(info.fields().get(9) instanceof MapData rs) || !(info.fields().get(6) instanceof MapData withdrawals)) return null;
        var entry = rs.entries().get(Integer.parseInt(m.group(1)));
        if (!(entry.key() instanceof ConstrData purpose) || !RawContexts.is(purpose, 2) || purpose.fields().size() != 1
                || !purpose.fields().get(0).equals(arm.outputVerifier())
                || withdrawals.entries().stream().noneMatch(e -> e.key().equals(arm.outputVerifier()))) return null;
        if (!(entry.value() instanceof ConstrData oc) || !RawContexts.is(oc, 0) || oc.fields().size() != 2
                || !(oc.fields().get(1) instanceof ListData ds)) return null;
        if (!(ds.items().get(Integer.parseInt(m.group(2))) instanceof ConstrData dc) || dc.fields().size() != 4
                || !(dc.fields().get(1) instanceof ConstrData by) || by.fields().size() != 2
                || !dc.fields().get(0).equals(PlutusData.integer(arm.continuing()))) return null;
        return new RawI8.Position("3", "D12 class 3: a deposit claim with a malformed by", arm.word(), null, 0);
    }

    /**
     * Ruling A's premise: whether the contract of {@code description} mints fungible tokens by action (its Lifecycle has
     * {@code ByAction}; ADR-0007 D4). No description, or one without that variant: false (fail closed).
     */
    public static boolean fungibleKind(com.fasterxml.jackson.databind.JsonNode description) {
        if (description == null) return false;
        var x = description.path("x-joust");
        String validator = x.path("package").asText() + "." + x.path("validator").asText();
        for (var k : description.path("definitions").path(validator + ".Lifecycle").path("anyOf")) {
            if (k.path("title").asText().equals("ByAction")) return true;
        }
        return false;
    }

    private static boolean same(PlutusData a, PlutusData b) {
        return RawTranslation.same(a, b);
    }
}
