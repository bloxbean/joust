package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.CredV;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r2 C101: the leg's translation of a context to another build ({@link AikenLeg#forBuild}, the one path every leg
 * evaluation takes) renames the script's hash at the ledger's typed positions and the runtime's (retargetWithRuntime), and
 * in the opaque payloads only where the running test encoded a reference to the script (a credential, or a value built
 * from the harness's policy). An undeclared mention or one in a map key is refused, never translated.
 */
class AikenLegOwnScriptTest {
    static final byte[] A = StateHarness.fill(28, 0xD0), B = StateHarness.fill(28, 0x99), OTHER = StateHarness.fill(28, 0x55);

    static PlutusData credential(byte[] h) {
        return PlutusData.constr(1, PlutusData.bytes(h));
    }

    /** A datum: a bytes field holding the hash, and an address whose payment credential is the script (Coins' beneficiary). */
    static PlutusData datum() {
        return PlutusData.constr(0, PlutusData.bytes(A), PlutusData.constr(0, credential(A), PlutusData.constr(1)));
    }

    /** A spend of the script's own UTxO: the datum in the input and the output, a foreign token named by B. */
    static PlutusData context(PlutusData redeemer) {
        return context(redeemer, B);
    }

    static PlutusData context(PlutusData redeemer, byte[] tokenName) {
        Value foreign = Value.lovelace(BigInteger.valueOf(2_000_000))
                .merge(Value.singleton(new PolicyId(OTHER), new TokenName(tokenName), BigInteger.ONE));
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var own = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(A)), Optional.empty()), foreign,
                new OutputDatum.OutputDatumInline(datum()), Optional.empty());
        return ScriptContextTestBuilder.spending(ref, datum()).redeemer(redeemer).input(new TxInInfo(ref, own)).output(own).buildPlutusData();
    }

    static List<PlutusData> payloads(PlutusData ctx) {
        var out = new java.util.ArrayList<PlutusData>();
        AikenLeg.mapOpaque(ctx, d -> {
            out.add(d);
            return d;
        });
        return out;
    }

    static long count(PlutusData d, byte[] x) {
        return switch (d) {
            case PlutusData.BytesData b -> java.util.Arrays.equals(b.value(), x) ? 1 : 0;
            case PlutusData.ConstrData c -> c.fields().stream().mapToLong(f -> count(f, x)).sum();
            case PlutusData.ListData l -> l.items().stream().mapToLong(f -> count(f, x)).sum();
            case PlutusData.MapData m -> m.entries().stream().mapToLong(e -> count(e.key(), x) + count(e.value(), x)).sum();
            default -> 0;
        };
    }

    @Test
    void aDeclaredReference_isRenamedInThePayloads_andNothingElse() {
        AikenLeg.typedCredential(new CredV(true, Bytes.of(A)));
        PlutusData redeemer = PlutusData.constr(0, PlutusData.bytes(A));
        PlutusData moved = AikenLeg.forBuild(context(redeemer), A, B);
        var payloads = payloads(moved);
        assertFalse(payloads.isEmpty());
        // The test named its own script (a credential): every payload mention is that reference, renamed.
        PlutusData expected = PlutusData.constr(0, PlutusData.bytes(B), PlutusData.constr(0, credential(B), PlutusData.constr(1)));
        assertTrue(payloads.contains(PlutusData.constr(0, PlutusData.bytes(B))), "the redeemer's reference renamed");
        for (PlutusData p : payloads) if (!p.equals(PlutusData.constr(0, PlutusData.bytes(B)))) assertEquals(expected, p, "a datum's references renamed");
        // Outside the payloads only the retargeting acts: a foreign token named B stays.
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(0);
        var outs = (PlutusData.ListData) info.fields().get(2);
        var value = (PlutusData.MapData) ((PlutusData.ConstrData) outs.items().get(0)).fields().get(1);
        var tokens = value.entries().stream().filter(e -> e.key().equals(PlutusData.bytes(OTHER))).findFirst().orElseThrow();
        assertEquals(List.of(PlutusData.bytes(B)), ((PlutusData.MapData) tokens.value()).entries().stream().map(PlutusData.Pair::key).toList());
        // A foreign token named by the script's own hash is refused by the retargeting (never renamed): no duplicate name
        // can appear on one leg alone (C101's case).
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(redeemer, A), A, B));
        assertTrue(e.getMessage().contains("not retargeted"), e.getMessage());
    }

    @Test
    void anUndeclaredMention_isRefused_neverRenamed() {
        // The datum's credential and bytes field, and a byte argument: this test encoded no reference to A.
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(PlutusData.constr(0, PlutusData.integer(0))), A, B));
        assertTrue(e.getMessage().contains("no such reference encoded"), e.getMessage());
    }

    /** #245 r2 V506: a mention in a map key of a payload is refused (its place among the keys could change). */
    @Test
    void aMentionInAMapKey_isRefused() {
        AikenLeg.typedOwnBytes(A);
        PlutusData keyed = new PlutusData.MapData(List.of(new PlutusData.Pair(credential(A), PlutusData.integer(1))));
        var e = assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(context(PlutusData.constr(0, keyed)), A, B));
        assertTrue(e.getMessage().contains("map key"), e.getMessage());
    }

    /**
     * ScriptContextsTest's runtime vectors through the observer's path: the runtime's wire value is renamed (the
     * retargeting's); a bytes argument or a token name equal to the hash, which this test did not encode as a reference, is
     * refused (never renamed).
     */
    @Test
    void scriptContextsVectors_throughTheObserverPath() {
        PlutusData wire = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(3)))))));
        PlutusData plain = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), wire)).buildPlutusData();
        var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) AikenLeg.forBuild(plain, A, B)).fields().get(1);
        assertEquals(0, count(r, A));
        assertEquals(1, count(r, B));
        PlutusData call = PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(3), wire);
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(call).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(ctx, A, B), "an undeclared bytes argument");

        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        byte[] high = StateHarness.fill(28, 0xFF);
        PlutusData nameA = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), PlutusData.integer(1))));
        PlutusData unsortedNameOnly = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), nameA),
                new PlutusData.Pair(PlutusData.bytes(OTHER), one)));
        PlutusData ctxName = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), unsortedNameOnly)).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> AikenLeg.forBuild(ctxName, A, B), "a token name naming the script");
        assertEquals(ctx, AikenLeg.forBuild(ctx, A, A.clone()), "to itself is the identity");
    }
}
