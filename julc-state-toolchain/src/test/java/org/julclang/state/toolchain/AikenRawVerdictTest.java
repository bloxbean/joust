package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.PlutusData.Pair;
import org.julclang.state.testkit.RawContexts;
import org.julclang.vm.EvalResult;
import org.julclang.vm.ExBudget;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 C307: rule 8's verdict on one raw edit ({@link AikenLeg#rawVerdict}) fails both regressions the review names, which
 * the gate passed before:
 * <ul>
 *   <li>both validators refuse with different trace lists: JuLC reaches a require ("not that many in the vault", Armory's
 *       take with a read entry's {@code present} retagged, which JuLC's Bool reading takes as false) while a strict Bool
 *       decoder would fail earlier, untraced. Before, equal verdicts were enough;</li>
 *   <li>the Aiken validator refuses a reference input's datum that no read selects (no instance token in its value), which a
 *       faulty reader decoded eagerly: before, any reference datum edit was D12's read-state class. It is in the class only
 *       for the input a read selects (an instance token) and an untraced (decode-at-entry) refusal.</li>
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

    /** A TxOut at a key address holding {@code value}. */
    static PlutusData out(MapData value) {
        var address = new ConstrData(0, List.of(new ConstrData(0, List.of(new BytesData(fill(28, 1)))), new ConstrData(1, List.of())));
        return new ConstrData(0, List.of(address, value, new ConstrData(2, List.of(new IntData(BigInteger.ONE))), new ConstrData(1, List.of())));
    }

    static MapData value(byte[] tokenName) {
        var ada = new Pair(new BytesData(new byte[0]), new MapData(List.of(new Pair(new BytesData(new byte[0]), new IntData(BigInteger.valueOf(2_000_000))))));
        if (tokenName == null) return new MapData(List.of(ada));
        return new MapData(List.of(ada, new Pair(new BytesData(fill(28, 7)), new MapData(List.of(new Pair(new BytesData(tokenName), new IntData(BigInteger.ONE)))))));
    }

    /** A mint context whose one reference input resolves to {@code ref}. */
    static PlutusData context(PlutusData ref) {
        var in = new ConstrData(0, List.of(new ConstrData(0, List.of(new BytesData(fill(32, 9)), new IntData(BigInteger.ZERO))), ref));
        var fields = new java.util.ArrayList<PlutusData>();
        fields.add(new ListData(List.of()));
        fields.add(new ListData(List.of(in)));
        for (int i = 2; i < 16; i++) fields.add(new ListData(List.of()));
        return new ConstrData(0, List.of(new ConstrData(0, fields), new ConstrData(0, List.of()), new ConstrData(0, List.of(new BytesData(fill(28, 3))))));
    }

    static final RawContexts.Variant READ = new RawContexts.Variant("reference inputs", "reference inputs 0: resolved datum tag 9", (c, k) -> c);
    static final RawContexts.Variant PRESENT = new RawContexts.Variant("redeemers", "a read entry's present retagged 2", (c, k) -> c);

    @Test
    void bothRefusingWithDifferentTraceLists_isAProblem() {
        PlutusData c = context(out(value(fill(32, 5))));
        String v = AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, refused("not that many in the vault"), refused());
        assertNotNull(v);
        assertTrue(v.contains("both refuse, with different trace lists"), v);
        assertNull(AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, refused("not that many in the vault"), refused("not that many in the vault")));
        assertNull(AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, refused(), refused()));
        // A read entry's present retagged is no D12 datum class: never an earlier refusal.
        assertTrue(AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, refused("not that many in the vault"), refused()).contains("different trace lists"));
        assertNull(AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, ok(), ok()));
        assertTrue(AikenLeg.rawVerdict("Armory SPEND #1", PRESENT, c, refused(), ok()).contains("ACCEPTS"));
    }

    @Test
    void aRefusalOfAnUnselectedReferenceDatum_isNotD12() {
        // The read state's UTxO (an instance token): D12 class 1/2 when the Aiken refusal is untraced.
        PlutusData selected = context(out(value(fill(32, 5))));
        assertEquals("REFUSE-MORE: D12 class 1/2: a read state decoded at entry", AikenLeg.rawVerdict("Reader SPEND #0", READ, selected, ok(), refused()));
        // The same with an Aiken trace: not a decode at entry.
        assertTrue(AikenLeg.rawVerdict("Reader SPEND #0", READ, selected, ok(), refused("a check")).contains("refuses what the JuLC validator accepts"));
        // A reference input with no instance token (an unrelated datum), or a token of another length: no class.
        for (PlutusData unrelated : List.of(context(out(value(null))), context(out(value(fill(28, 5)))))) {
            String v = AikenLeg.rawVerdict("Reader SPEND #0", READ, unrelated, ok(), refused());
            assertTrue(v != null && v.contains("refuses what the JuLC validator accepts"), v);
        }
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

    /** Class 2 only for the input the arm selects: the spent one (or one with a token it reads), at this script's address. */
    @Test
    void aClass2RefuseMore_isOnlyTheSelectedInputsDatum() {
        byte[] script = fill(28, 0x5C);
        var address = new ConstrData(0, List.of(new ConstrData(1, List.of(new BytesData(script))), new ConstrData(1, List.of())));
        PlutusData refA = new ConstrData(0, List.of(new BytesData(fill(32, 0xA0)), new IntData(BigInteger.ZERO)));
        PlutusData refB = new ConstrData(0, List.of(new BytesData(fill(32, 0xB0)), new IntData(BigInteger.ONE)));
        var datum = new ConstrData(2, List.of(new ConstrData(0, List.of(new IntData(BigInteger.ONE)))));
        PlutusData spent = new ConstrData(0, List.of(refA, new ConstrData(0, List.of(address, value(fill(32, 5)), datum, new ConstrData(1, List.of())))));
        PlutusData junk = new ConstrData(0, List.of(refB, new ConstrData(0, List.of(address, value(null), datum, new ConstrData(1, List.of())))));
        var fields = new java.util.ArrayList<PlutusData>();
        fields.add(new ListData(List.of(spent, junk)));
        for (int i = 1; i < 16; i++) fields.add(new ListData(List.of()));
        PlutusData c = new ConstrData(0, List.of(new ConstrData(0, fields), new ConstrData(0, List.of()),
                new ConstrData(1, List.of(refA, new ConstrData(0, List.of())))));
        var own = new RawContexts.Variant("inputs", "inputs 0: resolved datum inner constructor 1", (x, k) -> x);
        var other = new RawContexts.Variant("inputs", "inputs 1: resolved datum inner constructor 1", (x, k) -> x);
        assertEquals("REFUSE-MORE: D12 class 2: a datum at this script's address, decoded at entry", AikenLeg.rawVerdict("Safes SPEND #0", own, c, ok(), refused()));
        String v = AikenLeg.rawVerdict("Safes SPEND #0", other, c, ok(), refused());
        assertTrue(v != null && v.contains("refuses what the JuLC validator accepts"), v);
        // Both refuse, the Aiken validator earlier (a traced build: JuLC decodes lazily and refuses at a named check): the
        // trace difference is allowed only for the selected datum and an untraced Aiken refusal.
        assertEquals("EARLIER: D12 class 2: a datum at this script's address, decoded at entry",
                AikenLeg.rawVerdict("Safes SPEND #0", own, c, refused("SetOpen: continues"), refused()));
        String o = AikenLeg.rawVerdict("Safes SPEND #0", other, c, refused("SetOpen: continues"), refused());
        assertTrue(o != null && o.contains("both refuse, with different trace lists"), o);
        String t = AikenLeg.rawVerdict("Safes SPEND #0", own, c, refused("SetOpen: continues"), refused("another check"));
        assertTrue(t != null && t.contains("both refuse, with different trace lists"), t);
    }
}
