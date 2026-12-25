package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Typed edits of a Plutus V3 script context, as {@link StateHarness} encodes it, for running one transaction against two
 * builds of the same contract. ADR-0026 D10 uses them to compare the Aiken and the JuLC validator.
 * <ul>
 *   <li>{@link #retarget}: the context of the same transaction for a script with another hash, in three steps (#234 r12):
 *     <ol>
 *       <li>{@link #validate}: the whole context is checked against the ledger's PlutusV3 definitions (every constructor's
 *           tag, arity and field types: TxInfo's sixteen fields, TxInInfo, TxOutRef, TxOut, Address, Credential,
 *           StakingCredential, Value, OutputDatum, Maybe, the interval, the withdrawals' integer amounts, the six purposes
 *           and script infos with their payloads, certificates, voters, votes and proposal procedures). Anything else is
 *           refused ("not retargeted: malformed: ..."), never repaired.</li>
 *       <li>The positions the ledger fills with the script's hash are renamed: value policy ids (outputs, resolved and
 *           reference inputs, mint), credentials (payment and staking-hash parts of addresses, withdrawals; decided by
 *           position, a key credential holding the hash too: #253 V601), reference-script hashes, and the minting and
 *           rewarding purposes (the redeemer map's keys, the script info); ADR-0026 M3c (#253): a certificate's credentials (and a
 *           delegatee's DRep), a voter's credential (the votes' keys, the voting purpose), and a proposal procedure's return
 *           credential, guardrail scripts (a parameter change, a treasury withdrawal, a new constitution), treasury
 *           withdrawal credentials and a committee update's members. A value out of ledger order is never re-sorted
 *           (#253 V602): one naming {@code from} as a policy is refused, one that does not is kept as it is. A map that
 *           would hold a key twice (a value, the mint, the withdrawals, the redeemers) is refused.</li>
 *       <li>One residual check over the whole result, outside the opaque positions ({@link #OPAQUE}): the script's hash
 *           anywhere else (a pool certificate's key hashes, a stake pool voter, a parameter change's parameters, a
 *           signatory, a staking pointer, a token name, ...) is refused.</li>
 *     </ol></li>
 *   <li>{@link #ledgerOrdered}: every value in ledger order, policies ascending (lovelace's empty policy first) and each
 *       policy's token names ascending, as the ledger holds a value. The harness applies it where it builds a transaction
 *       (never to a context a test supplies as data).</li>
 * </ul>
 */
public final class ScriptContexts {
    private ScriptContexts() {}

    /**
     * The opaque positions, the only ones: their contents are user data (the ledger's BuiltinData), neither validated nor
     * checked for the script's hash. The script's redeemer (ScriptContext field 1), the redeemer map's values (TxInfo field
     * 9), the datum map's values (TxInfo field 10), an inline datum's payload (OutputDatum constructor 2, field 0, in inputs,
     * reference inputs and outputs) and the spending script info's datum payload (the Some's field 0, never its wrapper).
     * {@link #opaqueOut} is their one implementation. (A ParameterChange's changed parameters are BuiltinData too, but
     * they are not opaque here: a proposal is retargeted only at its typed positions, and its parameters are residual-checked
     * like the rest of it, #253 V605.)
     */
    public static final List<String> OPAQUE = List.of("ScriptContext.redeemer", "TxInfo.redeemers[*].value", "TxInfo.datums[*].value",
            "OutputDatum.inline.datum", "ScriptInfo.spending.datum.some");

    /** {@code scriptContext} for the script whose hash is {@code to} instead of {@code from} (typed positions only). */
    public static PlutusData retarget(PlutusData scriptContext, byte[] from, byte[] to) {
        validate(scriptContext);
        if (Arrays.equals(from, to)) return scriptContext;   // the identity (#234 review C24): nothing is renamed, nothing is left over
        PlutusData renamed;
        try {
            renamed = renameContext((ConstrData) scriptContext, from, to);
        } catch (ClassCastException | IndexOutOfBoundsException malformed) {
            // Unreachable after validate (a safety net): a shape no position expects is refused, never passed on half-renamed.
            throw new IllegalArgumentException("not retargeted: a malformed position (" + malformed.getMessage() + ")", malformed);
        }
        String where = where(opaqueOut(renamed), from, "ScriptContext");
        if (where != null) throw new IllegalArgumentException("not retargeted: the script's hash at a position not retargeted: " + where);
        return renamed;
    }

    /**
     * {@link #retarget}, and the positions in redeemers that JOUST's runtime fills with the script's hash (ADR-0026 M2): a
     * call redeemer's wire values (a top-level field shaped as a Value, such as {@code assetsIn}: the own policy renamed
     * and the value put in ledger order, as the runtime would build it for the other script; as in {@link #retarget}, a
     * wire value out of ledger order is never re-sorted: naming the script as a policy it is refused, else it stays), and a withdrawal redeemer
     * shaped as {@code Approvals} (each approval's policy). The script's own redeemer and the redeemer map are both
     * rewritten. A bytes argument or a datum that merely holds the same bytes is left alone (as in {@link #retarget}).
     * #245 r4 C117: an Approvals is retargeted only in its authorisation role: the redeemer of a Rewarding purpose whose
     * script credential this transaction withdraws from (as the script's own redeemer only when it evaluates that
     * purpose); an Approvals-shaped redeemer of any other purpose (a Minting look-alike) is left as it is.
     */
    public static PlutusData retargetWithRuntime(PlutusData scriptContext, byte[] from, byte[] to) {
        ConstrData sc = constr(retarget(scriptContext, from, to), 0, 3, "ScriptContext");
        if (Arrays.equals(from, to)) return sc;
        ConstrData info = constr(sc.fields().get(0), 0, -1, "TxInfo");
        var f = new ArrayList<>(info.fields());
        var withdrawn = new ArrayList<PlutusData>();
        for (Pair w : ((MapData) f.get(6)).entries()) withdrawn.add(w.key());
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) f.get(9)).entries()) entries.add(new Pair(p.key(), runtimeRedeemer(p.value(), from, to, approving(p.key(), withdrawn))));
        f.set(9, new MapData(entries));
        PlutusData si = sc.fields().get(2);
        return new ConstrData(0, List.of(new ConstrData(0, f), runtimeRedeemer(sc.fields().get(1), from, to, approving(si, withdrawn)), si));
    }

    /** #245 r4 C117: whether {@code purpose} (or a script info) is a Rewarding of a script credential in {@code withdrawn}. */
    static boolean approving(PlutusData purpose, List<PlutusData> withdrawn) {
        return purpose instanceof ConstrData c && c.constructorTag().equals(java.math.BigInteger.TWO) && c.fields().size() == 1
                && c.fields().get(0) instanceof ConstrData cred && cred.constructorTag().equals(java.math.BigInteger.ONE) && withdrawn.contains(cred);
    }

    /**
     * #245 r4 C115/C117: a wire value (a map of policy to a map of name to quantity) with the policy {@code from} renamed
     * {@code to} and then in ledger order, as {@link #retargetWithRuntime} renames one (one out of ledger order naming
     * {@code from} is refused, never re-sorted).
     */
    public static PlutusData renamedWireValue(PlutusData value, byte[] from, byte[] to) {
        return value(value, from, to);
    }

    /** {@link #runtimeRedeemer(PlutusData, byte[], byte[], boolean)} in an authorisation role (the testkit's vectors). */
    static PlutusData runtimeRedeemer(PlutusData r, byte[] from, byte[] to) {
        return runtimeRedeemer(r, from, to, true);
    }

    /** A redeemer with its Approvals (the whole redeemer, in an authorisation role only) or its top-level wire values retargeted. */
    static PlutusData runtimeRedeemer(PlutusData r, byte[] from, byte[] to, boolean approving) {
        if (!(r instanceof ConstrData c)) return r;
        if (approving && isApprovals(c)) {
            var approvals = new ArrayList<PlutusData>();
            for (PlutusData a : ((ListData) c.fields().get(0)).items()) {
                ConstrData x = (ConstrData) a;
                approvals.add(new ConstrData(0, List.of(hash(x.fields().get(0), from, to), x.fields().get(1), x.fields().get(2))));
            }
            return new ConstrData(0, List.of(new ListData(approvals)));
        }
        var fields = new ArrayList<PlutusData>();
        boolean changed = false;
        for (PlutusData x : c.fields()) {
            PlutusData y = isWireValue(x) && mentions(x, from) ? value(x, from, to) : x;
            changed |= y != x;
            fields.add(y);
        }
        return changed ? new ConstrData(c.constructorTag(), fields) : r;
    }

    /** A map of policy to a map of name to quantity. */
    static boolean isWireValue(PlutusData d) {
        return d instanceof MapData m && m.entries().stream().allMatch(e -> e.key() instanceof BytesData
                && e.value() instanceof MapData inner && inner.entries().stream()
                .allMatch(n -> n.key() instanceof BytesData && n.value() instanceof PlutusData.IntData));
    }

    /**
     * Approvals([Approval(policy, target, action)]). By the full tags (#234 r13 C194, on M2): a redeemer is opaque data, of
     * any constructor tag, and tag() refuses one outside an int.
     */
    static boolean isApprovals(ConstrData c) {
        return c.constructorTag().signum() == 0 && c.fields().size() == 1 && c.fields().get(0) instanceof ListData l && !l.items().isEmpty()
                && l.items().stream().allMatch(a -> a instanceof ConstrData x && x.constructorTag().signum() == 0 && x.fields().size() == 3
                && x.fields().get(0) instanceof BytesData && x.fields().get(1) instanceof BytesData
                && x.fields().get(2) instanceof PlutusData.IntData);
    }

    /**
     * {@code scriptContext} with every value (outputs, resolved inputs, reference inputs, mint) in ledger order. Only the order
     * is normalised: a value of another shape (a policy or a name that is no byte string, tokens that are no map, a quantity
     * that is no integer) is refused ("not retargeted: ..."), never repaired (#234 r11 C183, C184).
     */
    public static PlutusData ledgerOrdered(PlutusData scriptContext) {
        ConstrData sc = constr(scriptContext, 0, 3, "ScriptContext");
        ConstrData info = constr(sc.fields().get(0), 0, -1, "TxInfo");
        var f = new ArrayList<>(info.fields());
        f.set(0, map(f.get(0), ScriptContexts::orderedInput));
        f.set(1, map(f.get(1), ScriptContexts::orderedInput));
        f.set(2, map(f.get(2), ScriptContexts::orderedOutput));
        f.set(4, orderedValue(f.get(4)));
        return new ConstrData(0, List.of(new ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
    }

    // ------------------------------------------------------------------ validate (the ledger's PlutusV3 definitions)

    /**
     * Refuses ({@code IllegalArgumentException}, "not retargeted: malformed: ...") a {@code scriptContext} that is not a
     * PlutusV3 ScriptContext: every constructor's tag and exact arity, every field's type, outside {@link #OPAQUE}.
     */
    public static void validate(PlutusData scriptContext) {
        // #234 r14, r15 (C201): first, how deep the data outside the opaque positions nests, measured without recursion, so
        // excessive depth takes precedence over any structural diagnostic of the data it nests. The opaque payloads are cut
        // out by position (where the shape around them is a V3 one; elsewhere nothing is cut and all is measured), never
        // walked, however deep. The typed shapes are shallow (~12 levels), so only data a V3 context leaves arbitrary
        // outside the opaque positions (a parameter change's parameters) or data malformed by nesting can be this deep.
        // Every later walk (the shape checks, renaming, the redeemer keys' encodings, the residual check) visits bounded data.
        if (depth(opaqueOutLoose(scriptContext), MAX_DEPTH) > MAX_DEPTH) {
            throw new IllegalArgumentException("not retargeted: too deep: the data outside the opaque positions nests deeper than "
                    + MAX_DEPTH + " levels");
        }
        ConstrData sc = con(scriptContext, "a ScriptContext", 0, 3);
        txInfoShape(sc.fields().get(0));
        // field 1: the redeemer, opaque
        scriptInfoShape(sc.fields().get(2));
    }

    /**
     * {@link #opaqueOut} for data not yet validated: each opaque position replaced by a leaf where the shape around it is the
     * V3 one, everything else kept as it is (positionally, never by identity: the same object elsewhere is measured).
     */
    static PlutusData opaqueOutLoose(PlutusData scriptContext) {
        // #234 r16 C205: each enclosing constructor by its full tag and its arity (ScriptContext, TxInfo, TxInInfo, TxOut 0;
        // OutputDatum inline 2; ScriptInfo spending 1; Some 0); any other shape is cut nowhere and measured whole.
        if (!(scriptContext instanceof ConstrData sc) || !shaped(sc, 0, 3)) return scriptContext;
        PlutusData info = sc.fields().get(0);
        if (info instanceof ConstrData ti && shaped(ti, 0, 16)) {
            var f = new ArrayList<>(ti.fields());
            for (int i : new int[]{0, 1}) {
                if (f.get(i) instanceof ListData l) {
                    f.set(i, new ListData(l.items().stream().map(in -> in instanceof ConstrData c && shaped(c, 0, 2)
                            ? new ConstrData(c.constructorTag(), List.of(c.fields().get(0), datumOutLoose(c.fields().get(1)))) : in).toList()));
                }
            }
            if (f.get(2) instanceof ListData l) f.set(2, new ListData(l.items().stream().map(ScriptContexts::datumOutLoose).toList()));
            for (int i : new int[]{9, 10}) {
                if (f.get(i) instanceof MapData m) f.set(i, new MapData(m.entries().stream().map(e -> new Pair(e.key(), HIDDEN)).toList()));
            }
            info = new ConstrData(ti.constructorTag(), f);
        }
        PlutusData si = sc.fields().get(2);
        if (si instanceof ConstrData c && shaped(c, 1, 2) && c.fields().get(1) instanceof ConstrData m && shaped(m, 0, 1)) {
            si = new ConstrData(c.constructorTag(), List.of(c.fields().get(0), new ConstrData(m.constructorTag(), List.of(HIDDEN))));
        }
        return new ConstrData(sc.constructorTag(), List.of(info, HIDDEN, si));
    }

    /** Whether {@code c} has the full constructor tag {@code tag} and {@code arity} fields. */
    private static boolean shaped(ConstrData c, int tag, int arity) {
        return c.constructorTag().equals(java.math.BigInteger.valueOf(tag)) && c.fields().size() == arity;
    }

    private static PlutusData datumOutLoose(PlutusData txOut) {
        if (!(txOut instanceof ConstrData o) || !shaped(o, 0, 4)) return txOut;
        if (!(o.fields().get(2) instanceof ConstrData d) || !shaped(d, 2, 1)) return txOut;
        var f = new ArrayList<>(o.fields());
        f.set(2, new ConstrData(d.constructorTag(), List.of(HIDDEN)));
        return new ConstrData(o.constructorTag(), f);
    }

    /** The deepest nesting {@link #validate} lets the walks visit outside the opaque positions (a V3 context's typed part is ~12). */
    public static final int MAX_DEPTH = 256;

    /**
     * {@code d}'s nesting depth (a leaf is 1), or {@code limit + 1} as soon as it is deeper than {@code limit}: an explicit
     * stack, so no data is too deep to measure.
     */
    public static int depth(PlutusData d, int limit) {
        var stack = new java.util.ArrayDeque<Object[]>();
        stack.push(new Object[]{d, 1});
        int max = 0;
        while (!stack.isEmpty()) {
            Object[] top = stack.pop();
            int level = (Integer) top[1];
            if (level > limit) return limit + 1;
            max = Math.max(max, level);
            switch ((PlutusData) top[0]) {
                case ConstrData c -> c.fields().forEach(x -> stack.push(new Object[]{x, level + 1}));
                case ListData l -> l.items().forEach(x -> stack.push(new Object[]{x, level + 1}));
                case MapData m -> m.entries().forEach(e -> {
                    stack.push(new Object[]{e.key(), level + 1});
                    stack.push(new Object[]{e.value(), level + 1});
                });
                default -> { }
            }
        }
        return max;
    }

    /**
     * Whether every value of a validated context (resolved inputs, reference inputs, outputs, the mint) is in ledger order:
     * {@code ledgerOrdered(sc).equals(sc)}, comparing only the values (#234 r14: never an equality walk of the opaque
     * payloads, which may be arbitrarily deep).
     */
    public static boolean valuesInLedgerOrder(PlutusData scriptContext) {
        ConstrData info = constr(constr(scriptContext, 0, 3, "ScriptContext").fields().get(0), 0, -1, "TxInfo");
        var values = new ArrayList<PlutusData>();
        for (int field : new int[]{0, 1}) {
            for (PlutusData in : ((ListData) info.fields().get(field)).items()) values.add(((ConstrData) ((ConstrData) in).fields().get(1)).fields().get(1));
        }
        for (PlutusData out : ((ListData) info.fields().get(2)).items()) values.add(((ConstrData) out).fields().get(1));
        values.add(info.fields().get(4));
        for (PlutusData v : values) if (!orderedValue(v).equals(v)) return false;
        return true;
    }

    private static void txInfoShape(PlutusData d) {
        var f = con(d, "a TxInfo", 0, 16).fields();
        list(f.get(0), "TxInfo's inputs", ScriptContexts::txInInfoShape);
        list(f.get(1), "TxInfo's reference inputs", ScriptContexts::txInInfoShape);
        list(f.get(2), "TxInfo's outputs", ScriptContexts::txOutShape);
        integer(f.get(3), "TxInfo's fee");
        valueShape(f.get(4));                                                       // the mint
        list(f.get(5), "TxInfo's certificates", ScriptContexts::txCertShape);
        mapOf(f.get(6), "TxInfo's withdrawals", ScriptContexts::credentialShape, x -> integer(x, "a withdrawal's amount"));
        intervalShape(f.get(7));
        list(f.get(8), "TxInfo's signatories", x -> bytes(x, "a signatory"));
        mapOf(f.get(9), "TxInfo's redeemers", ScriptContexts::purposeShape, x -> { });          // values opaque
        mapOf(f.get(10), "TxInfo's datums", x -> bytes(x, "a datum hash"), x -> { });           // values opaque
        bytes(f.get(11), "TxInfo's id");
        mapOf(f.get(12), "TxInfo's votes", ScriptContexts::voterShape,
                v -> mapOf(v, "a voter's votes", ScriptContexts::actionIdShape, x -> sum(x, "a vote", 0, 0, 0)));
        list(f.get(13), "TxInfo's proposal procedures", ScriptContexts::proposalShape);
        maybeShape(f.get(14), "TxInfo's current treasury amount", x -> integer(x, "a treasury amount"));
        maybeShape(f.get(15), "TxInfo's treasury donation", x -> integer(x, "a treasury donation"));
    }

    private static void txInInfoShape(PlutusData d) {
        var f = con(d, "a TxInInfo", 0, 2).fields();
        outRefShape(f.get(0));
        txOutShape(f.get(1));
    }

    private static void outRefShape(PlutusData d) {
        var f = con(d, "a TxOutRef", 0, 2).fields();
        bytes(f.get(0), "a TxOutRef's transaction id");
        integer(f.get(1), "a TxOutRef's index");
    }

    private static void txOutShape(PlutusData d) {
        var f = con(d, "a TxOut", 0, 4).fields();
        addressShape(f.get(0));
        valueShape(f.get(1));
        ConstrData datum = sum(f.get(2), "an OutputDatum", 0, 1, 1);
        if (datum.tag() == 1) bytes(datum.fields().get(0), "an output's datum hash");
        // constructor 2: an inline datum, its payload opaque
        maybeShape(f.get(3), "an output's reference script", x -> bytes(x, "a reference script hash"));
    }

    private static void addressShape(PlutusData d) {
        var f = con(d, "an Address", 0, 2).fields();
        credentialShape(f.get(0));
        maybeShape(f.get(1), "an address's staking part", ScriptContexts::stakingShape);
    }

    private static void credentialShape(PlutusData d) {
        bytes(sum(d, "a Credential", 1, 1).fields().get(0), "a credential's hash");
    }

    private static void stakingShape(PlutusData d) {
        ConstrData s = sum(d, "a StakingCredential", 1, 3);
        if (s.tag() == 0) credentialShape(s.fields().get(0));
        else for (PlutusData i : s.fields()) integer(i, "a staking pointer's index");
    }

    private static void intervalShape(PlutusData d) {
        for (PlutusData bound : con(d, "an Interval", 0, 2).fields()) {
            var f = con(bound, "an interval bound", 0, 2).fields();
            ConstrData extended = sum(f.get(0), "an extended bound", 0, 1, 0);
            if (extended.tag() == 1) integer(extended.fields().get(0), "a finite bound");
            sum(f.get(1), "a bound's closure (Bool)", 0, 0);
        }
    }

    /** TxCert, V3: RegStaking, UnRegStaking, DelegStaking, RegDeleg, RegDRep, UpdateDRep, UnRegDRep, PoolRegister, PoolRetire, AuthHotCommittee, ResignColdCommittee. */
    private static void txCertShape(PlutusData d) {
        ConstrData c = sum(d, "a TxCert", 2, 2, 2, 3, 2, 1, 2, 2, 2, 2, 1);
        var f = c.fields();
        switch (c.tag()) {
            case 0, 1 -> { credentialShape(f.get(0)); maybeShape(f.get(1), "a certificate's deposit", x -> integer(x, "a deposit")); }
            case 2 -> { credentialShape(f.get(0)); delegateeShape(f.get(1)); }
            case 3 -> { credentialShape(f.get(0)); delegateeShape(f.get(1)); integer(f.get(2), "a certificate's deposit"); }
            case 4, 6 -> { credentialShape(f.get(0)); integer(f.get(1), "a certificate's deposit"); }
            case 5, 10 -> credentialShape(f.get(0));
            case 7 -> { bytes(f.get(0), "a pool id"); bytes(f.get(1), "a pool's VRF key hash"); }
            case 8 -> { bytes(f.get(0), "a pool id"); integer(f.get(1), "an epoch"); }
            default -> { credentialShape(f.get(0)); credentialShape(f.get(1)); }   // 9
        }
    }

    private static void delegateeShape(PlutusData d) {
        ConstrData c = sum(d, "a Delegatee", 1, 1, 2);
        if (c.tag() != 1) bytes(c.fields().get(0), "a delegatee's pool id");
        if (c.tag() != 0) drepShape(c.fields().get(c.tag() == 1 ? 0 : 1));
    }

    private static void drepShape(PlutusData d) {
        ConstrData c = sum(d, "a DRep", 1, 0, 0);
        if (c.tag() == 0) credentialShape(c.fields().get(0));
    }

    private static void voterShape(PlutusData d) {
        ConstrData c = sum(d, "a Voter", 1, 1, 1);
        if (c.tag() == 2) bytes(c.fields().get(0), "a stake pool voter's id");
        else credentialShape(c.fields().get(0));
    }

    private static void actionIdShape(PlutusData d) {
        var f = con(d, "a GovernanceActionId", 0, 2).fields();
        bytes(f.get(0), "a governance action's transaction id");
        integer(f.get(1), "a governance action's index");
    }

    private static void proposalShape(PlutusData d) {
        var f = con(d, "a ProposalProcedure", 0, 3).fields();
        integer(f.get(0), "a proposal's deposit");
        credentialShape(f.get(1));
        ConstrData a = sum(f.get(2), "a GovernanceAction", 3, 2, 2, 1, 4, 2, 0);
        var g = a.fields();
        java.util.function.Consumer<PlutusData> previous = x -> maybeShape(x, "a governance action's previous id", ScriptContexts::actionIdShape);
        java.util.function.Consumer<PlutusData> guardrail = x -> maybeShape(x, "a governance action's guardrail script", y -> bytes(y, "a guardrail script hash"));
        switch (a.tag()) {
            case 0 -> { previous.accept(g.get(0)); guardrail.accept(g.get(2)); }   // field 1: the changed parameters (BuiltinData)
            case 1 -> { previous.accept(g.get(0)); pairOfIntegers(g.get(1), "a protocol version"); }
            case 2 -> { mapOf(g.get(0), "a treasury withdrawal's amounts", ScriptContexts::credentialShape, x -> integer(x, "a treasury withdrawal's amount"));
                        guardrail.accept(g.get(1)); }
            case 3 -> previous.accept(g.get(0));
            case 4 -> { previous.accept(g.get(0)); list(g.get(1), "a committee's removed members", ScriptContexts::credentialShape);
                        mapOf(g.get(2), "a committee's added members", ScriptContexts::credentialShape, x -> integer(x, "a member's term"));
                        pairOfIntegers(g.get(3), "a quorum (Rational)"); }
            case 5 -> { previous.accept(g.get(0)); guardrail.accept(con(g.get(1), "a Constitution", 0, 1).fields().get(0)); }
            default -> { }                                                         // 6: InfoAction
        }
    }

    private static void pairOfIntegers(PlutusData d, String what) {
        for (PlutusData x : con(d, what, 0, 2).fields()) integer(x, what + "'s part");
    }

    /** ScriptPurpose, V3: Minting, Spending, Rewarding, Certifying, Voting, Proposing. */
    private static void purposeShape(PlutusData d) {
        ConstrData p = sum(d, "a ScriptPurpose", 1, 1, 1, 2, 1, 2);
        payload(p, p.fields().get(0));
    }

    /** ScriptInfo, V3: as the purpose, but Spending also carries the datum (a Maybe; its payload opaque). */
    private static void scriptInfoShape(PlutusData d) {
        ConstrData p = sum(d, "a ScriptInfo", 1, 2, 1, 2, 1, 2);
        if (p.tag() == 1) maybeShape(p.fields().get(1), "a spending script info's datum", x -> { });
        payload(p, p.fields().get(0));
    }

    private static void payload(ConstrData p, PlutusData first) {
        switch (p.tag()) {
            case 0 -> bytes(first, "a minting purpose's policy");
            case 1 -> outRefShape(first);
            case 2 -> credentialShape(first);
            case 3 -> { integer(first, "a certifying purpose's index"); txCertShape(p.fields().get(1)); }
            case 4 -> voterShape(first);
            default -> { integer(first, "a proposing purpose's index"); proposalShape(p.fields().get(1)); }   // 5
        }
    }

    private static void maybeShape(PlutusData d, String what, java.util.function.Consumer<PlutusData> some) {
        ConstrData c = sum(d, what + " (a Maybe)", 1, 0);
        if (c.tag() == 0) some.accept(c.fields().get(0));
    }

    private static void list(PlutusData d, String what, java.util.function.Consumer<PlutusData> item) {
        if (!(d instanceof ListData l)) throw malformed(what + " is no list: " + brief(d));
        l.items().forEach(item);
    }

    private static void mapOf(PlutusData d, String what, java.util.function.Consumer<PlutusData> key, java.util.function.Consumer<PlutusData> value) {
        if (!(d instanceof MapData m)) throw malformed(what + " is no map: " + brief(d));
        for (Pair p : m.entries()) {
            key.accept(p.key());
            value.accept(p.value());
        }
    }

    private static void integer(PlutusData d, String what) {
        if (!(d instanceof PlutusData.IntData)) throw malformed(what + " is no integer: " + brief(d));
    }

    /** {@code d} when it is a byte string, else refused as malformed. */
    private static BytesData bytes(PlutusData d, String what) {
        if (!(d instanceof BytesData b)) throw malformed(what + " is no byte string: " + brief(d));
        return b;
    }

    /** {@code d} as a constructor {@code tag} with exactly {@code arity} fields, else refused as malformed. */
    private static ConstrData con(PlutusData d, String what, int tag, int arity) {
        if (!(d instanceof ConstrData c) || !c.constructorTag().equals(java.math.BigInteger.valueOf(tag)) || c.fields().size() != arity) {
            throw malformed(what + " of another shape: " + brief(d));
        }
        return c;
    }

    /**
     * {@code d} as a constructor of a sum: its tag in {@code [0, arities.length)}, with exactly {@code arities[tag]} fields.
     */
    private static ConstrData sum(PlutusData d, String what, int... arities) {
        // By the full tag (constructorTag), range-checked on both sides before it is narrowed or indexes (#234 r13 C193):
        // tag() refuses one past an int with an ArithmeticException, and a negative tag would index below the table.
        if (!(d instanceof ConstrData c) || c.constructorTag().signum() < 0
                || c.constructorTag().compareTo(java.math.BigInteger.valueOf(arities.length)) >= 0
                || c.fields().size() != arities[c.constructorTag().intValueExact()]) {
            throw malformed(what + " of another shape: " + brief(d));
        }
        return c;
    }

    private static IllegalArgumentException malformed(String what) {
        return new IllegalArgumentException("not retargeted: malformed: " + what);
    }

    private static String brief(PlutusData d) {
        // #234 r14: rendered to a bounded depth and length (the data may be arbitrarily deep: no toString of all of it).
        var out = new StringBuilder();
        render(d, 6, out);
        return out.length() > 160 ? out.substring(0, 160) + "..." : out.toString();
    }

    private static void render(PlutusData d, int depth, StringBuilder out) {
        if (out.length() > 200) return;
        if (depth == 0) {
            out.append("…");
            return;
        }
        switch (d) {
            case ConstrData c -> {
                out.append("Constr ").append(c.constructorTag()).append(" [");
                for (int i = 0; i < c.fields().size() && out.length() <= 200; i++) {
                    if (i > 0) out.append(", ");
                    render(c.fields().get(i), depth - 1, out);
                }
                out.append("]");
            }
            case ListData l -> {
                out.append("[");
                for (int i = 0; i < l.items().size() && out.length() <= 200; i++) {
                    if (i > 0) out.append(", ");
                    render(l.items().get(i), depth - 1, out);
                }
                out.append("]");
            }
            case MapData m -> {
                out.append("{");
                for (int i = 0; i < m.entries().size() && out.length() <= 200; i++) {
                    if (i > 0) out.append(", ");
                    render(m.entries().get(i).key(), depth - 1, out);
                    out.append(": ");
                    render(m.entries().get(i).value(), depth - 1, out);
                }
                out.append("}");
            }
            case BytesData b -> out.append("#").append(java.util.HexFormat.of().formatHex(b.value(), 0, Math.min(b.value().length, 40)));
            default -> out.append(d);
        }
    }

    // ------------------------------------------------------------------ rename (a validated context)

    private static PlutusData renameContext(ConstrData sc, byte[] from, byte[] to) {
        var f = new ArrayList<>(((ConstrData) sc.fields().get(0)).fields());
        f.set(0, map(f.get(0), x -> input(x, from, to)));     // inputs
        f.set(1, map(f.get(1), x -> input(x, from, to)));     // reference inputs
        f.set(2, map(f.get(2), x -> output(x, from, to)));    // outputs
        f.set(4, value(f.get(4), from, to));                  // mint
        f.set(6, keys(f.get(6), k -> credential(k, from, to), "the withdrawals"));
        f.set(9, keys(f.get(9), k -> purpose(k, from, to), "the redeemers"));
        // ADR-0026 M3c (#253): certificates (5), the votes' voters (12) and proposal procedures (13), at their typed positions.
        f.set(5, map(f.get(5), c -> cert(c, from, to)));
        f.set(12, renamedKeys(f.get(12), v -> voter(v, from, to), "the votes"));
        f.set(13, map(f.get(13), x -> proposal(x, from, to)));
        return new ConstrData(0, List.of(new ConstrData(0, f), sc.fields().get(1), purpose(sc.fields().get(2), from, to)));
    }

    private static PlutusData input(PlutusData d, byte[] from, byte[] to) {
        ConstrData in = (ConstrData) d;
        return new ConstrData(0, List.of(in.fields().get(0), output(in.fields().get(1), from, to)));
    }

    private static PlutusData output(PlutusData d, byte[] from, byte[] to) {
        var f = ((ConstrData) d).fields();
        return new ConstrData(0, List.of(address(f.get(0), from, to), value(f.get(1), from, to), f.get(2),
                some(f.get(3), h -> hash(h, from, to))));
    }

    private static PlutusData address(PlutusData d, byte[] from, byte[] to) {
        var f = ((ConstrData) d).fields();
        // A StakingHash's credential is renamed; a pointer is three integers.
        return new ConstrData(0, List.of(credential(f.get(0), from, to),
                some(f.get(1), s -> ((ConstrData) s).tag() == 0 ? at(s, 0, c -> credential(c, from, to)) : s)));
    }

    /** A credential's hash, under the same constructor (#253 V601: by position; a key credential holding it too). */
    private static PlutusData credential(PlutusData d, byte[] from, byte[] to) {
        return at(d, 0, h -> hash(h, from, to));
    }

    /**
     * The minting purpose's policy and the rewarding purpose's credential (as a purpose and as a script info); ADR-0026 M3c:
     * the certifying purpose's certificate, the voting purpose's voter, the proposing purpose's procedure (each index kept).
     */
    private static PlutusData purpose(PlutusData d, byte[] from, byte[] to) {
        return switch (((ConstrData) d).tag()) {
            case 0 -> at(d, 0, h -> hash(h, from, to));
            case 2 -> at(d, 0, c -> credential(c, from, to));
            case 3 -> at(d, 1, c -> cert(c, from, to));
            case 4 -> at(d, 0, v -> voter(v, from, to));
            case 5 -> at(d, 1, x -> proposal(x, from, to));
            default -> d;   // spending names an input
        };
    }

    /**
     * A certificate (V3 TxCert, validated): the credential of a staking (de)registration or delegation (0-3) and of a DRep's
     * certificates (4-6), both committee credentials (9, 10), and a delegatee's DRep (2, 3). A pool certificate (7, 8) names
     * key hashes and a pool delegatee a pool id: not renamed (the residual check refuses the script's hash there).
     */
    private static PlutusData cert(PlutusData d, byte[] from, byte[] to) {
        return switch (((ConstrData) d).tag()) {
            case 0, 1, 4, 5, 6, 10 -> at(d, 0, x -> credential(x, from, to));
            case 2, 3 -> at(at(d, 0, x -> credential(x, from, to)), 1, x -> delegatee(x, from, to));
            case 9 -> at(at(d, 0, x -> credential(x, from, to)), 1, x -> credential(x, from, to));
            default -> d;   // 7, 8: pool certificates
        };
    }

    /** A delegatee: stake (0) to a pool, vote (1) to a DRep, both (2): the DRep renamed. */
    private static PlutusData delegatee(PlutusData d, byte[] from, byte[] to) {
        return switch (((ConstrData) d).tag()) {
            case 1 -> at(d, 0, x -> drep(x, from, to));
            case 2 -> at(d, 1, x -> drep(x, from, to));
            default -> d;
        };
    }

    /** A DRep: a credential (0), or always abstain (1) or no confidence (2). */
    private static PlutusData drep(PlutusData d, byte[] from, byte[] to) {
        return ((ConstrData) d).tag() == 0 ? at(d, 0, x -> credential(x, from, to)) : d;
    }

    /** A voter: a committee member (0) or a DRep (1) by credential; a stake pool (2) by key hash, not renamed. */
    private static PlutusData voter(PlutusData d, byte[] from, byte[] to) {
        return ((ConstrData) d).tag() == 2 ? d : at(d, 0, x -> credential(x, from, to));
    }

    /**
     * A proposal procedure (deposit, return credential, governance action): the return credential; the guardrail script of
     * a parameter change (0), a treasury withdrawal (2, its withdrawal credentials too) and a new constitution (5, #253
     * V601); a committee update's (4, #253 C123) removed and added members. A parameter change's parameters and every other
     * position are not renamed (#253 V605: the residual check refuses the script's hash there).
     */
    private static PlutusData proposal(PlutusData d, byte[] from, byte[] to) {
        PlutusData a = ((ConstrData) d).fields().get(2);
        java.util.function.UnaryOperator<PlutusData> guardrail = m -> some(m, h -> hash(h, from, to));
        switch (((ConstrData) a).tag()) {
            case 0 -> a = at(a, 2, guardrail);
            case 2 -> a = at(at(a, 0, m -> renamedKeys(m, k -> credential(k, from, to), "a treasury withdrawal")), 1, guardrail);
            case 4 -> a = at(at(a, 1, l -> renamedItems(l, k -> credential(k, from, to), "a committee update's removed members")),
                    2, m -> renamedKeys(m, k -> credential(k, from, to), "a committee update's added members"));
            case 5 -> a = at(a, 1, c -> at(c, 0, guardrail));
            default -> { }
        }
        var f = ((ConstrData) d).fields();
        return new ConstrData(0, List.of(f.get(0), credential(f.get(1), from, to), a));
    }

    /**
     * A map with its keys renamed by {@code f}: refused when a renamed key equals a key that was not renamed (the map would
     * hold it twice where the original held two keys); keys the map already repeats are carried as they are (a vector's).
     */
    private static PlutusData renamedKeys(PlutusData d, java.util.function.UnaryOperator<PlutusData> f, String what) {
        var entries = new ArrayList<Pair>();
        var unchanged = new java.util.HashSet<String>();
        var renamed = new java.util.HashSet<String>();
        for (Pair p : ((MapData) d).entries()) {
            PlutusData k = f.apply(p.key());
            String enc = encoding(k);
            (enc.equals(encoding(p.key())) ? unchanged : renamed).add(enc);
            entries.add(new Pair(k, p.value()));
        }
        for (String r : renamed) {
            if (unchanged.contains(r)) throw new IllegalArgumentException("not retargeted: " + what + " would hold a renamed key twice");
        }
        return new MapData(entries);
    }

    /** {@code d}'s CBOR as hex: PlutusData compared by value (a BytesData's array is not). */
    private static String encoding(PlutusData d) {
        return java.util.HexFormat.of().formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(d));
    }

    /** A list with its items renamed by {@code f}: refused as {@link #renamedKeys} (a set of members). */
    private static PlutusData renamedItems(PlutusData d, java.util.function.UnaryOperator<PlutusData> f, String what) {
        var items = new ArrayList<PlutusData>();
        var unchanged = new java.util.HashSet<String>();
        var renamed = new java.util.HashSet<String>();
        for (PlutusData x : ((ListData) d).items()) {
            PlutusData y = f.apply(x);
            String enc = encoding(y);
            (enc.equals(encoding(x)) ? unchanged : renamed).add(enc);
            items.add(y);
        }
        for (String r : renamed) {
            if (unchanged.contains(r)) throw new IllegalArgumentException("not retargeted: " + what + " would hold a renamed member twice");
        }
        return new ListData(items);
    }

    /** A Maybe's payload rewritten by {@code f} (Some = constructor 0); a None as it is. */
    private static PlutusData some(PlutusData d, java.util.function.UnaryOperator<PlutusData> f) {
        return ((ConstrData) d).tag() == 0 ? at(d, 0, f) : d;
    }

    /** {@code d} with its field {@code i} replaced by {@code f} of it, every other field kept. */
    private static PlutusData at(PlutusData d, int i, java.util.function.UnaryOperator<PlutusData> f) {
        var fs = new ArrayList<>(((ConstrData) d).fields());
        fs.set(i, f.apply(fs.get(i)));
        return new ConstrData(((ConstrData) d).tag(), fs);
    }

    /**
     * A value with policy {@code from} renamed {@code to} and then in ledger order. #253 V602: a value out of ledger order is
     * never re-sorted (that would repair a malformation for one script only): naming {@code from} as a policy, it is refused
     * (its order depends on the hash's bytes); else it stays as it is. Its shape is checked first (#234 r11 C183): only a
     * well-formed value can be out of order.
     */
    static PlutusData value(PlutusData d, byte[] from, byte[] to) {
        MapData m = valueShape(d);
        if (!inLedgerOrder(m)) {
            for (Pair p : m.entries()) {
                if (Arrays.equals(((BytesData) p.key()).value(), from)) {
                    throw new IllegalArgumentException("not retargeted: a value out of ledger order naming the script as a policy (whether"
                            + " it is in order depends on the hash's bytes; #253 V602)");
                }
            }
            return m;
        }
        collision(m, from, to, "a value");
        var entries = new ArrayList<Pair>();
        for (Pair p : m.entries()) entries.add(new Pair(hash(p.key(), from, to), p.value()));
        return orderedValue(new MapData(entries));
    }

    static PlutusData hash(PlutusData d, byte[] from, byte[] to) {
        return d instanceof BytesData b && Arrays.equals(b.value(), from) ? new BytesData(to.clone()) : d;
    }

    // ------------------------------------------------------------------ residual (outside the opaque positions)

    private static final PlutusData HIDDEN = new PlutusData.IntData(java.math.BigInteger.ZERO);

    /** A validated {@code scriptContext} with each of {@link #OPAQUE}'s positions replaced by a placeholder. */
    static PlutusData opaqueOut(PlutusData scriptContext) {
        ConstrData sc = (ConstrData) scriptContext;
        var f = new ArrayList<>(((ConstrData) sc.fields().get(0)).fields());
        f.set(0, map(f.get(0), in -> at(in, 1, ScriptContexts::datumOut)));          // inputs' inline datums
        f.set(1, map(f.get(1), in -> at(in, 1, ScriptContexts::datumOut)));          // reference inputs' inline datums
        f.set(2, map(f.get(2), ScriptContexts::datumOut));                           // outputs' inline datums
        f.set(9, valuesOut(f.get(9)));                                                // the redeemer map's values
        f.set(10, valuesOut(f.get(10)));                                              // the datum map's values
        PlutusData info = sc.fields().get(2);
        if (((ConstrData) info).tag() == 1) info = at(info, 1, m -> some(m, x -> HIDDEN));   // the spending datum's payload
        return new ConstrData(0, List.of(new ConstrData(0, f), HIDDEN, info));      // the redeemer
    }

    private static PlutusData datumOut(PlutusData txOut) {
        return at(txOut, 2, d -> ((ConstrData) d).tag() == 2 ? new ConstrData(2, List.of(HIDDEN)) : d);
    }

    private static PlutusData valuesOut(PlutusData d) {
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) d).entries()) entries.add(new Pair(p.key(), HIDDEN));
        return new MapData(entries);
    }

    /**
     * The path of the first place {@code d} holds the bytes {@code h} ({@code .i} a field, {@code [i]} an item, {@code {i}} an
     * entry), in depth-first order, or null. #234 r15 C200: an explicit stack, so no data is too deep to search.
     */
    static String where(PlutusData d, byte[] h, String path) {
        var stack = new java.util.ArrayDeque<Object[]>();
        stack.push(new Object[]{d, path});
        while (!stack.isEmpty()) {
            Object[] top = stack.pop();
            String at = (String) top[1];
            switch ((PlutusData) top[0]) {
                case BytesData b -> {
                    if (Arrays.equals(b.value(), h)) return at;
                }
                case ConstrData c -> {
                    for (int i = c.fields().size() - 1; i >= 0; i--) stack.push(new Object[]{c.fields().get(i), at + "." + i});
                }
                case ListData l -> {
                    for (int i = l.items().size() - 1; i >= 0; i--) stack.push(new Object[]{l.items().get(i), at + "[" + i + "]"});
                }
                case MapData m -> {
                    for (int i = m.entries().size() - 1; i >= 0; i--) {
                        stack.push(new Object[]{m.entries().get(i).value(), at + "{" + i + "}.value"});
                        stack.push(new Object[]{m.entries().get(i).key(), at + "{" + i + "}.key"});
                    }
                }
                default -> { }
            }
        }
        return null;
    }

    /** Whether {@code d} holds the bytes {@code h} anywhere (iterative, as {@link #where}). */
    static boolean mentions(PlutusData d, byte[] h) {
        return where(d, h, "") != null;
    }

    // ------------------------------------------------------------------ ledger order

    private static PlutusData orderedInput(PlutusData d) {
        ConstrData in = constr(d, 0, 2, "TxInInfo");
        return new ConstrData(0, List.of(in.fields().get(0), orderedOutput(in.fields().get(1))));
    }

    private static PlutusData orderedOutput(PlutusData d) {
        ConstrData out = constr(d, 0, 4, "TxOut");
        var f = new ArrayList<>(out.fields());
        f.set(1, orderedValue(f.get(1)));
        return new ConstrData(0, f);
    }

    /** Whether {@code m} is a value in ledger order: byte-string policies and names, each strictly ascending. */
    public static boolean inLedgerOrder(MapData m) {
        PlutusData prev = null;
        for (Pair p : m.entries()) {
            if (!(p.key() instanceof BytesData) || !(p.value() instanceof MapData tokens)) return false;
            if (prev != null && compare(prev, p.key()) >= 0) return false;
            prev = p.key();
            PlutusData prevName = null;
            for (Pair t : tokens.entries()) {
                if (!(t.key() instanceof BytesData)) return false;
                if (prevName != null && compare(prevName, t.key()) >= 0) return false;
                prevName = t.key();
            }
        }
        return true;
    }

    /**
     * {@code d} as a value: a map of byte-string policies to maps of byte-string names to integers (#234 r11 C183), else
     * refused as malformed (never read as an ordering problem, never repaired).
     */
    static MapData valueShape(PlutusData d) {
        if (!(d instanceof MapData m)) throw malformed("a value that is no map: " + brief(d));
        for (Pair p : m.entries()) {
            if (!(p.key() instanceof BytesData)) throw malformed("a value's policy is no byte string: " + brief(p.key()));
            if (!(p.value() instanceof MapData tokens)) throw malformed("a value's tokens are no map: " + brief(p.value()));
            for (Pair t : tokens.entries()) {
                if (!(t.key() instanceof BytesData)) throw malformed("a value's token name is no byte string: " + brief(t.key()));
                if (!(t.value() instanceof PlutusData.IntData)) throw malformed("a value's quantity is no integer: " + brief(t.value()));
            }
        }
        return m;
    }

    /** A value's policies ascending, and each policy's token names ascending (unsigned byte order, shorter first). */
    static PlutusData orderedValue(PlutusData d) {
        MapData m = valueShape(d);
        var entries = new ArrayList<Pair>();
        for (Pair p : m.entries()) {
            var tokens = new ArrayList<>(((MapData) p.value()).entries());
            tokens.sort((x, y) -> compare(x.key(), y.key()));
            entries.add(new Pair(p.key(), new MapData(tokens)));
        }
        entries.sort((x, y) -> compare(x.key(), y.key()));
        return new MapData(entries);
    }

    private static int compare(PlutusData a, PlutusData b) {
        return Arrays.compareUnsigned(((BytesData) a).value(), ((BytesData) b).value());
    }

    // ------------------------------------------------------------------ structure

    private static ConstrData constr(PlutusData d, int tag, int fields, String what) {
        if (!(d instanceof ConstrData c) || !c.constructorTag().equals(java.math.BigInteger.valueOf(tag)) || (fields >= 0 && c.fields().size() != fields)) {
            throw new IllegalArgumentException("not retargeted: not a V3 " + what + ": " + brief(d));
        }
        return c;
    }

    private static PlutusData map(PlutusData list, java.util.function.UnaryOperator<PlutusData> f) {
        if (!(list instanceof ListData)) throw new IllegalArgumentException("not retargeted: not a list: " + brief(list));
        return new ListData(((ListData) list).items().stream().map(f).toList());
    }

    private static PlutusData keys(PlutusData d, java.util.function.UnaryOperator<PlutusData> f, String what) {
        var entries = new ArrayList<Pair>();
        for (Pair p : ((MapData) d).entries()) entries.add(new Pair(f.apply(p.key()), p.value()));
        var seen = new java.util.HashSet<String>();   // by encoding: a BytesData's array is not compared by value
        for (Pair p : entries) {
            if (!seen.add(java.util.HexFormat.of().formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(p.key())))) {
                throw new IllegalArgumentException("not retargeted: " + what + " would hold " + brief(p.key()) + " twice");
            }
        }
        return new MapData(entries);
    }

    /** Refuses a map holding both {@code from} and {@code to} as keys: renamed, it would hold {@code to} twice. */
    private static void collision(MapData m, byte[] from, byte[] to, String what) {
        if (Arrays.equals(from, to)) return;   // retargeting to itself renames nothing (#234 review C24)
        boolean f = false, t = false;
        for (Pair p : m.entries()) {
            if (p.key() instanceof BytesData b) {
                f |= Arrays.equals(b.value(), from);
                t |= Arrays.equals(b.value(), to);
            }
        }
        if (f && t) throw new IllegalArgumentException("not retargeted: " + what + " holds both policies");
    }
}
