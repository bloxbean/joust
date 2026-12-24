package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;
import org.julclang.state.testkit.RawArm;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.RawI8;
import org.julclang.vm.EvalResult;
import org.julclang.vm.ExBudget;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 C307, C317, C324: rule 8's verdict on one raw edit ({@link AikenLeg#rawVerdict}, the shared
 * {@link org.julclang.state.testkit.RawVerdict}), on the evaluated arm ({@link RawArm})
 * and the testkit's exact-position classifier ({@code RawContextsD12.position}, whose negative cases RawContextsD12Test
 * holds). The regressions:
 * <ul>
 *   <li>both validators refuse with different trace lists outside a D12 position (Armory's take with a read entry's
 *       {@code present} retagged): a problem. Before C307, equal verdicts were enough;</li>
 *   <li>the Aiken validator refuses a reference input's datum that no read of the arm resolves to (here: an instance token of
 *       the read's policy and id, but at a key address, or the arm reads nothing): a problem. Before C317 any reference
 *       input holding a 32-byte token was D12's read-state class;</li>
 *   <li>a datum position counts only for an untraced (decode-at-entry) Aiken refusal; a both-refuse difference only as one of
 *       D12's crossed cases (RawI8.exception: Aiken untraced at the position's entry, JuLC later at a check of the same
 *       arm), each beside its well-typed control (equal trace lists: no exception taken).</li>
 * </ul>
 */
class AikenRawVerdictTest {

    static EvalResult ok() {
        return new EvalResult.Success(new org.julclang.core.Term.Const(org.julclang.core.Constant.unit()), new ExBudget(1, 1), List.of());
    }

    static EvalResult refused(String... traces) {
        return new EvalResult.Failure("error", new ExBudget(1, 1), List.of(traces));
    }

    static byte[] fill(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static final byte[] OWN = fill(28, 0x5C), READ_POLICY = fill(28, 7), READ_ID = fill(32, 5), ID = fill(32, 0x11);

    static ConstrData address(PlutusData payment) {
        return new ConstrData(0, List.of(payment, new ConstrData(1, List.of())));
    }

    static ConstrData script(byte[] h) {
        return new ConstrData(1, List.of(new BytesData(h)));
    }

    static MapData value(byte[] policy, byte[] tokenName) {
        var ada = new Pair(new BytesData(new byte[0]), new MapData(List.of(new Pair(new BytesData(new byte[0]), new IntData(BigInteger.valueOf(2_000_000))))));
        if (tokenName == null) return new MapData(List.of(ada));
        return new MapData(List.of(ada, new Pair(new BytesData(policy), new MapData(List.of(new Pair(new BytesData(tokenName), new IntData(BigInteger.ONE)))))));
    }

    static PlutusData out(ConstrData address, MapData value) {
        return new ConstrData(0, List.of(address, value, new ConstrData(2, List.of(new ConstrData(0, List.of(new IntData(BigInteger.ONE))))),
                new ConstrData(1, List.of())));
    }

    static final PlutusData OWN_REF = new ConstrData(0, List.of(new BytesData(fill(32, 0xA0)), new IntData(BigInteger.ZERO)));
    static final PlutusData SIBLING_REF = new ConstrData(0, List.of(new BytesData(fill(32, 0xB0)), new IntData(BigInteger.ONE)));
    static final PlutusData READ_REF = new ConstrData(0, List.of(new BytesData(fill(32, 9)), new IntData(BigInteger.ZERO)));

    /** A spend of the own input (redeemer constructor 0) with a sibling at the own address and one reference input {@code ref}. */
    static PlutusData context(PlutusData ref) {
        PlutusData own = new ConstrData(0, List.of(OWN_REF, out(address(script(OWN)), value(OWN, ID))));
        PlutusData sibling = new ConstrData(0, List.of(SIBLING_REF, out(address(script(OWN)), value(OWN, fill(32, 0x22)))));
        var fields = new java.util.ArrayList<PlutusData>();
        fields.add(new ListData(List.of(own, sibling)));
        fields.add(new ListData(List.of(new ConstrData(0, List.of(READ_REF, ref)))));
        for (int i = 2; i < 16; i++) fields.add(new ListData(List.of()));
        return new ConstrData(0, List.of(new ConstrData(0, fields), new ConstrData(0, List.of()),
                new ConstrData(1, List.of(OWN_REF, new ConstrData(0, List.of())))));
    }

    /** The arm: spend #0, reading the state at {@code READ_REF} (as RawArm.of resolves a read), or none. */
    static RawArm arm(boolean reads) {
        return new RawArm("spend0", reads ? List.of(READ_REF) : List.of(), List.of(), null, false, false, false, OWN_REF, -1);
    }

    static final RawContexts.Variant READ = new RawContexts.Variant("reference inputs", "reference inputs 0: resolved datum tag 3", (c, k) -> c);
    static final RawContexts.Variant PRESENT = new RawContexts.Variant("redeemers", "a read entry's present retagged 2", (c, k) -> c);
    static final RawContexts.Variant OWN_DATUM = new RawContexts.Variant("inputs", "inputs 0: resolved datum tag 3", (x, k) -> x);
    static final RawContexts.Variant SIBLING_DATUM = new RawContexts.Variant("inputs", "inputs 1: resolved datum tag 3", (x, k) -> x);

    /** The arm's check inventory (RawI8.Inventory): the checks these fixtures' JuLC refusals name. */
    static final RawI8.Inventory INVENTORY = new RawI8.Inventory(Set.of("not that many in the vault", "SetOpen: continues", "another check",
            "#read:spend0.1", "#read:spend0.2", "#params:mint0.0"));

    /** {@link AikenLeg#rawVerdict} on the arm's inventory: the decision every rule 8 gate shares (RawVerdict, #262 C324). */
    static String verdict(String what, RawContexts.Variant v, PlutusData c, RawArm arm, EvalResult j, EvalResult a) {
        return AikenLeg.rawVerdict(what, v, c, arm, INVENTORY, j, a);
    }

    @Test
    void bothRefusingWithDifferentTraceLists_isAProblem() {
        PlutusData c = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        RawArm a = arm(true);
        String v = verdict("Armory SPEND #1", PRESENT, c, a, refused("not that many in the vault"), refused());
        assertNotNull(v);
        assertTrue(v.contains("both refuse, naming different checks"), v);
        assertNull(verdict("Armory SPEND #1", PRESENT, c, a, refused("not that many in the vault"), refused("not that many in the vault")));
        assertNull(verdict("Armory SPEND #1", PRESENT, c, a, refused(), refused()));
        assertNull(verdict("Armory SPEND #1", PRESENT, c, a, ok(), ok()));
        assertTrue(verdict("Armory SPEND #1", PRESENT, c, a, refused(), ok()).contains("ACCEPTS"));
    }

    /**
     * #262 C324 (Codex r3's first example): both accept with different complete trace lists (a trace only the Aiken build
     * emits) is a problem on every gate; equal lists agree.
     */
    @Test
    void bothAcceptingWithDifferentTraceLists_isAProblem() {
        PlutusData c = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        RawArm a = arm(true);
        String v = verdict("Armory SPEND #1", PRESENT, c, a, ok(), new EvalResult.Success(new org.julclang.core.Term.Const(org.julclang.core.Constant.unit()),
                new ExBudget(1, 1), List.of("extra")));
        assertTrue(v != null && v.contains("both accept, with different trace lists"), v);
        var traced = new EvalResult.Success(new org.julclang.core.Term.Const(org.julclang.core.Constant.unit()), new ExBudget(1, 1), List.of("extra"));
        assertNull(verdict("Armory SPEND #1", PRESENT, c, a, traced, traced), "the control: equal lists");
    }

    /**
     * #262 C324: a refuse-more at an otherwise eligible datum (the own state, a read state) counts only with that position's
     * entry failure: an Aiken refusal traced by a downstream check is a problem, beside its untraced control.
     */
    @Test
    void aTracedDownstreamRefusalAtAnEligibleDatum_isAProblem() {
        PlutusData c = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        RawArm a = arm(true);
        assertEquals("REFUSE-MORE: D12 class 2: the own state's typed decode", verdict("Safes SPEND #0", OWN_DATUM, c, a, ok(), refused()));
        String v = verdict("Safes SPEND #0", OWN_DATUM, c, a, ok(), refused("SetOpen: continues"));
        assertTrue(v != null && v.contains("but traced") && v.contains("not the position's entry failure"), v);
        // A read state: untraced, or the read's own entry key alone, is its entry failure; a later check is not.
        assertEquals("REFUSE-MORE: D12 class 1/2: a read state decoded at entry", verdict("Reader SPEND #0", READ, c, a, ok(), refused("#read:spend0.1")));
        assertTrue(verdict("Reader SPEND #0", READ, c, a, ok(), refused("#read:spend0.2")).contains("but traced"));
    }

    @Test
    void aRefusalOfAReferenceDatumNoReadResolvesTo_isNotD12() {
        // The read state's UTxO (the arm's read): D12 class 1/2 when the Aiken refusal is untraced.
        PlutusData selected = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        assertEquals("REFUSE-MORE: D12 class 1/2: a read state decoded at entry", verdict("Reader SPEND #0", READ, selected, arm(true), ok(), refused()));
        // The same with an Aiken trace: not a decode at entry.
        assertTrue(verdict("Reader SPEND #0", READ, selected, arm(true), ok(), refused("a check")).contains("but traced"));
        // The same UTxO on an arm that reads nothing; and a look-alike the arm's read does not resolve to (the read's token at a
        // key address, which RawArm.of never takes for a read): no class.
        assertTrue(verdict("Reader SPEND #0", READ, selected, arm(false), ok(), refused()).contains("refuses what the JuLC validator accepts"));
        PlutusData atKey = context(out(address(new ConstrData(0, List.of(new BytesData(READ_POLICY)))), value(READ_POLICY, READ_ID)));
        RawArm resolved = RawArm.of(null, null, atKey, null);
        assertTrue(verdict("Reader SPEND #0", READ, atKey, resolved, ok(), refused()).contains("refuses what the JuLC validator accepts"));
    }

    /** The coordinator's correction on #262 r1: an edit that carries the JuLC script's hash into the Aiken context fails. */
    @Test
    void aResidueOfTheJulcHashInTheAikenContext_isAProblem() {
        byte[] julc = fill(28, 0x4A), aiken = fill(28, 0x41);
        var cred = new ConstrData(1, List.of(new BytesData(aiken)));
        PlutusData clean = new ConstrData(0, List.of(new ListData(List.of(cred)), new MapData(List.of())));
        assertNull(AikenLeg.residue("the edit", clean, julc));
        // A front input captured from the JuLC context: its address names the JuLC script.
        PlutusData front = new ConstrData(0, List.of(new ListData(List.of(new ConstrData(1, List.of(new BytesData(julc))), cred)), new MapData(List.of())));
        String r = AikenLeg.residue("the edit", front, julc);
        assertTrue(r != null && r.contains("/0/0/0"), r);
        // In a map key (a mint policy).
        PlutusData mint = new ConstrData(0, List.of(new MapData(List.of(new Pair(new BytesData(julc), new IntData(BigInteger.ONE))))));
        assertNotNull(AikenLeg.residue("the edit", mint, julc));
    }

    /** Class 2 only for the input the arm selects: the spent one, never a sibling at the own address with an own token. */
    @Test
    void aClass2RefuseMore_isOnlyTheSelectedInputsDatum() {
        PlutusData c = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        RawArm a = arm(true);
        assertEquals("REFUSE-MORE: D12 class 2: the own state's typed decode", verdict("Safes SPEND #0", OWN_DATUM, c, a, ok(), refused()));
        String v = verdict("Safes SPEND #0", SIBLING_DATUM, c, a, ok(), refused());
        assertTrue(v != null && v.contains("refuses what the JuLC validator accepts"), v);
    }

    /**
     * #262 V1005, C317: RAW_EARLIER's crossed cases (both refuse, the Aiken validator earlier), each beside its well-typed
     * control. A crossed case is the Aiken validator untraced at the position's entry and JuLC later at a check of the same
     * arm; anything else is a problem.
     */
    @Test
    void aBothRefuseEarlier_isOnlyD12sCrossedCase_besideItsWellTypedControl() {
        PlutusData c = context(out(address(script(READ_POLICY)), value(READ_POLICY, READ_ID)));
        RawArm a = arm(true);
        // The own state: JuLC decodes it lazily and refuses at the transition's check; the Aiken decode fails at entry.
        assertEquals("EARLIER: a crossed case of D12 class 2: the own state's typed decode",
                verdict("Safes SPEND #0", OWN_DATUM, c, a, refused("SetOpen: continues"), refused()));
        // Its well-typed control (the state wrong but well typed): both refuse at the same check, no exception taken.
        assertNull(verdict("Safes SPEND #0", OWN_DATUM, c, a, refused("SetOpen: continues"), refused("SetOpen: continues")));
        assertNull(verdict("Safes SPEND #0", OWN_DATUM, c, a, refused(), refused()));
        // Not crossed: another input's datum; the Aiken validator traced; JuLC refusing by another arm's key.
        for (String[] x : new String[][]{{"sibling", "SetOpen: continues", null}, {"own", "SetOpen: continues", "another check"},
                {"own", "#params:mint0.0", null}}) {
            var variant = x[0].equals("own") ? OWN_DATUM : SIBLING_DATUM;
            String v = verdict("Safes SPEND #0", variant, c, a, refused(x[1]), x[2] == null ? refused() : refused(x[2]));
            assertTrue(v != null && v.contains("both refuse, naming different checks"), Arrays.toString(x) + ": " + v);
        }
        // A read state: the Aiken validator untraced (or with that read's entry key alone), JuLC at a later read's key.
        assertEquals("EARLIER: a crossed case of D12 class 1/2: a read state decoded at entry",
                verdict("Reader SPEND #0", READ, c, a, refused("#read:spend0.2"), refused("#read:spend0.1")));
        assertTrue(verdict("Reader SPEND #0", READ, c, a, refused("#read:spend0.1"), refused()).contains("both refuse, naming different checks"),
                "JuLC refusing at that read's own entry: not a later check");
        assertTrue(verdict("Reader SPEND #0", READ, c, arm(false), refused("#read:spend0.2"), refused()).contains("both refuse, naming different checks"),
                "an arm without the read");
        assertNull(verdict("Reader SPEND #0", READ, c, a, refused("#read:spend0.1"), refused("#read:spend0.1")), "the control");
    }
}
