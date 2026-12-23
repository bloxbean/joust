package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADR-0026 D12's refuse-more classes that a rule 8 edit ({@link RawContexts}, {@link RawContextsExtra},
 * {@link RawContextsMaps}) can reach: where the Aiken validator may refuse an edited context that the JuLC validator
 * accepts. Every rule 8 gate (the processor's, the examples' and the toolchain's legs) uses this one definition, m3c's
 * exact-position classifier (#245 r4 C118, review F48 and F49, #253's migrate), established on the evaluated arm
 * ({@link RawArm}): the arm, the reads it declares, the own policy, the instance or object id, and the selected input's
 * position. #262 C317, V1006: no class is decided by shape (a datum at the script's address, a reference input holding
 * some 32-byte token).
 * <ul>
 *   <li>Class 1/2: the datum of the reference input a read state of the arm resolves to (its read number n: the entry key
 *   {@code #read:<word>.<n>}).</li>
 *   <li>Class 2: the own input's datum (the own state's typed decode); and M3's positions: an owned call's shared state, a
 *   creation's instance state, a migrate's prior state, a move's destination, an intent on the batch.</li>
 *   <li>Class 3: a deposit claim's {@code by} in the arm's output registry.</li>
 *   <li>Class 4 (#244 r3 V105's positions): what the ledger builds for a Publish, Vote or Propose purpose, which the
 *   Aiken handler decodes at entry and JuLC reads only as far as its method reads it. That is the script info's argument
 *   (the certificate, the voter, the proposal procedure) and this voter's action ids.</li>
 * </ul>
 * Each edit that falls outside these classes must get equal verdicts. The edits inside the map verifier's MapClaims
 * redeemer are in no class.
 */
public final class RawContextsD12 {
    private RawContextsD12() {}

    static final Pattern SCRIPT_INFO = Pattern.compile("^script info \\(purpose ([345])\\): field (\\d+) with a field more$");
    static final Pattern ACTION_ID = Pattern.compile("^voter (\\d+)'s action id (\\d+) with a field more$");
    /** The datum edits: RawContexts' ({@code tag 3}, {@code field replaced by ...}) and RawContextsExtra's spent datum's. */
    static final Pattern DATUM = Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag 3|inner constructor \\d+|field replaced by .*)$");
    static final Pattern DEPOSIT_BY = Pattern.compile("^redeemer (\\d+) list \\[1\\]: element (\\d+) field 1 replaced by .*$");

    /**
     * The D12 position of the edit {@code v} of {@code context} (the context it edits) on its evaluated arm {@code arm}, or
     * null when it is in none. An arm without a word (no redeemer constructor) has only class 4's positions, which are the
     * purpose's (a certify, vote or propose handler is the purpose's one arm, whatever its redeemer: a quorum's approvals,
     * for one); no datum or registry position.
     */
    public static RawI8.Position position(RawContexts.Variant v, PlutusData context, RawArm arm) {
        if (arm == null) return null;
        var sc = (PlutusData.ConstrData) context;
        int tag = ((PlutusData.ConstrData) sc.fields().get(2)).constructorTag().intValueExact();
        // #262 (M4, MapVotes): a quorum-governed purpose's redeemer is no constructor, so its arm has no word; class 4 names the
        // purpose's handler by the purpose's own word.
        String word = arm.word() != null ? arm.word() : tag < RawArm.WORDS.size() ? RawArm.WORDS.get(tag) : null;
        Matcher si = SCRIPT_INFO.matcher(v.name());
        if (v.list().equals("script info") && si.matches()) {
            int purpose = Integer.parseInt(si.group(1)), field = Integer.parseInt(si.group(2));
            return purpose == tag && word != null && field == (purpose == 4 ? 0 : 1)
                    ? new RawI8.Position("4", "D12 class 4: the script info's argument, decoded at entry", word, null, 0) : null;
        }
        Matcher va = ACTION_ID.matcher(v.name());
        if (v.list().equals("votes") && va.matches()) {
            var info = (PlutusData.ConstrData) sc.fields().get(0);
            var votes = (PlutusData.MapData) info.fields().get(12);
            PlutusData voter = votes.entries().get(Integer.parseInt(va.group(1))).key();
            var scriptInfo = (PlutusData.ConstrData) sc.fields().get(2);
            boolean own = scriptInfo.tag() == 4 && scriptInfo.fields().get(0).equals(voter);
            return own && word != null ? new RawI8.Position("4", "D12 class 4: this voter's action ids, decoded at entry", word, null, 0) : null;
        }
        if (arm.word() == null) return null;
        var claim = depositClaimBy(v, context, arm);
        if (claim != null) return claim;
        Matcher m = DATUM.matcher(v.name());
        if (!m.matches()) return null;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        int at = Integer.parseInt(m.group(2));
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        boolean spend = purpose.constructorTag().equals(BigInteger.ONE);
        List<PlutusData> ins = ((PlutusData.ListData) info.fields().get(0)).items();
        // The spent input's script hash: the own policy (a spend's: its instance and objects are under it).
        byte[] own = null;
        if (purpose.constructorTag().signum() == 0 && purpose.fields().get(0) instanceof PlutusData.BytesData pol) own = pol.value();   // a mint: its policy
        if (spend) {
            for (PlutusData i : ins) {
                var c = (PlutusData.ConstrData) i;
                if (c.fields().get(0).equals(purpose.fields().get(0))) own = RawArm.scriptHash((PlutusData.ConstrData) c.fields().get(1));
            }
        }
        if (m.group(1).equals("reference inputs")) {
            var ri = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(1)).items().get(at);
            int n = arm.reads().indexOf(ri.fields().get(0)) + 1;
            if (n > 0) {
                return new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", arm.word(), "#read:" + arm.word() + "." + n, n);
            }
            // #245 r4 (M3): an owned call's shared state (policies.shared): the reference input at the own address holding
            // the own instance token (D12 class 2, "shared ... object state").
            var o = (PlutusData.ConstrData) ri.fields().get(1);
            if (arm.shared() && spend && own != null && Arrays.equals(RawArm.scriptHash(o), own) && RawArm.holdsInstance(o, own)) {
                return new RawI8.Position("2", "D12 class 2: an owned call's shared state (M3)", arm.word(), null, 0);
            }
            // #245 r4 (M3, coordinator r30 (a)): an owned or keyed creation's instance state: the reference input at the own
            // address holding the own instance token. Only init's and the instance's continuing outputs write that datum,
            // each deep-checked (inline datum == the result). Review F48: only a creation reading the instance
            // (recipe.shared), and only the instance its redeemer names.
            if (arm.creation() && !spend && own != null && arm.instanceField() >= 0 && Arrays.equals(RawArm.scriptHash(o), own)
                    && sc.fields().get(1) instanceof PlutusData.ConstrData r && r.fields().size() > arm.instanceField()
                    && r.fields().get(arm.instanceField()) instanceof PlutusData.BytesData named
                    && Arrays.equals(RawArm.instanceName(o, own), named.value())) {
                return new RawI8.Position("2", "D12 class 2: a creation's instance state (M3)", arm.word(), null, 0);
            }
            return null;   // a reference input no read or shared state of this arm resolves to
        }
        // #253 (M3, D12 class 2: a migrate's prior state): the adopted instance's input, the one the redeemer's seed names, at
        // the script address of the instance the migrate's read names, holding its token (RawArm.migrated). The prior
        // state is written by the previous version's JOUST validator, whose outputs are deep-checked.
        if (arm.migrated() != null && ((PlutusData.ConstrData) ins.get(at)).fields().get(0).equals(arm.migrated())) {
            return new RawI8.Position("2", "D12 class 2: a migrate's prior state (M3)", arm.word(), null, 0);
        }
        if (!spend) return null;
        var in = (PlutusData.ConstrData) ins.get(at);
        // The own input's datum: the own state's typed decode (class 2).
        if (in.fields().get(0).equals(purpose.fields().get(0))) {
            return new RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0);
        }
        // #245 r4 (M3): a move's destination (policies.into): the input at the own address holding the own instance token the
        // redeemer's field 0 names (D12 class 2, "a move's destination").
        var o = (PlutusData.ConstrData) in.fields().get(1);
        if (arm.into() && own != null && sc.fields().get(1) instanceof PlutusData.ConstrData r && !r.fields().isEmpty()
                && r.fields().get(0) instanceof PlutusData.BytesData into && Arrays.equals(RawArm.scriptHash(o), own)
                && Arrays.equals(RawArm.instanceName(o, own), into.value())) {
            return new RawI8.Position("2", "D12 class 2: a move's destination (M3)", arm.word(), null, 0);
        }
        // #245 r4 (M3, coordinator r30 (b)): an intent's datum on the batch arm: an input at the own address holding an own
        // 0x49 token. Only CreateIntent writes it: the output's datum == the MINT redeemer's intent, which JuLC's strict
        // boundary check (Lifecycle) and Aiken's typed redeemer check whole (PoolTest#createIntent_aMalformedIntent...).
        // Review F49: only an intent whose field 0 (its instance) is the instance being batched (the spent input's).
        byte[] batched = null;
        for (PlutusData i : ins) {
            var c = (PlutusData.ConstrData) i;
            if (c.fields().get(0).equals(purpose.fields().get(0)) && own != null) batched = RawArm.instanceName((PlutusData.ConstrData) c.fields().get(1), own);
        }
        PlutusData intent = RawArm.inline(o);
        if (arm.batch() && own != null && batched != null && Arrays.equals(RawArm.scriptHash(o), own) && RawArm.holdsIntent(o, own)
                && intent instanceof PlutusData.ConstrData id && !id.fields().isEmpty() && id.fields().get(0) instanceof PlutusData.BytesData of
                && Arrays.equals(of.value(), batched)) {
            return new RawI8.Position("2", "D12 class 2: an intent on the batch (M3)", arm.word(), null, 0);
        }
        return null;   // another input's datum is no state this arm decodes in a D12 class
    }

    /**
     * D12 class 3 (#245 C87's edits; #245 r4 C118): a deposit claim's {@code by} (field 1) replaced inside the arm's output
     * registry: the redeemer of the Rewarding purpose of the registry's credential ({@link RawArm#outputVerifier}), which
     * the transaction withdraws from, on an arm that reads the registry; its value {@code OutputClaims}
     * ({@code Constr 0 [sends, deposits]}), its deposits (list 1) holding {@code DepositClaim}s ({@code Constr 0 [I output,
     * by, value, memo]}). Or null (an unrelated Rewarding redeemer of that shape, no withdrawal, an arm that reads none).
     */
    public static RawI8.Position depositClaimBy(RawContexts.Variant v, PlutusData context, RawArm arm) {
        if (!v.list().equals("redeemer values") || arm == null || arm.word() == null || !arm.readsRegistry()) return null;
        var m = DEPOSIT_BY.matcher(v.name());
        if (!m.matches()) return null;
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
        if (!(info.fields().get(9) instanceof PlutusData.MapData rs) || !(info.fields().get(6) instanceof PlutusData.MapData withdrawals)) return null;
        var entry = rs.entries().get(Integer.parseInt(m.group(1)));
        if (!(entry.key() instanceof PlutusData.ConstrData purpose) || !RawContexts.is(purpose, 2) || purpose.fields().size() != 1
                || !purpose.fields().get(0).equals(arm.outputVerifier())
                || withdrawals.entries().stream().noneMatch(e -> e.key().equals(arm.outputVerifier()))) return null;
        if (!(entry.value() instanceof PlutusData.ConstrData oc) || !RawContexts.is(oc, 0) || oc.fields().size() != 2
                || !(oc.fields().get(1) instanceof PlutusData.ListData ds)) return null;
        if (!(ds.items().get(Integer.parseInt(m.group(2))) instanceof PlutusData.ConstrData dc) || dc.fields().size() != 4
                || !(dc.fields().get(1) instanceof PlutusData.ConstrData by) || by.fields().size() != 2) return null;
        return new RawI8.Position("3", "D12 class 3: a deposit claim with a malformed by", arm.word(), null, 0);
    }
}
