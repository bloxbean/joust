package org.julclang.state.examples.dsl;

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
import org.julclang.state.testkit.RawArm;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r7 C231 (Codex), dsl-aiken's admission path: AikenLegs' D12 datum positions are edits inside the inline state
 * payload, at the input's identity. The OutputDatum wrapper's edit ({@code resolved datum tag 3}) is no position; nor is a
 * payload edit at an input without the state's token (the spent input lovelace only, the read's reference input without
 * its instance token). The positive controls classify.
 */
class AikenLegsPositionTest {
    static final byte[] OWN = StateHarness.fill(28, 0xD0), READ = StateHarness.fill(28, 0xBB), ID = StateHarness.fill(32, 0x11),
            READ_ID = StateHarness.fill(32, 0x21);
    static final Value ADA = Value.lovelace(BigInteger.valueOf(2_000_000));
    static final PlutusData READ_REF = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x01)), PlutusData.integer(1));
    static final String PAYLOAD = "datum field replaced by its fields under constructor 1";

    static Value token(byte[] policy, byte[] name) {
        return ADA.merge(Value.singleton(new PolicyId(policy), new TokenName(name), BigInteger.ONE));
    }

    /** A spend of the own input holding {@code own}, reading the reference input holding {@code read}. */
    static PlutusData context(Value own, Value read) {
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var readRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ONE);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        var o = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty()), own,
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        var r = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(READ)), Optional.empty()), read,
                new OutputDatum.OutputDatumInline(state), Optional.empty());
        return ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0)).input(new TxInInfo(ownRef, o))
                .referenceInput(new TxInInfo(readRef, r)).output(o).buildPlutusData();
    }

    static RawContexts.Variant variant(PlutusData ctx, String list, String nameEnd) {
        return RawContexts.variants(ctx).stream().filter(v -> v.list().equals(list) && v.name().endsWith(nameEnd)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + list + " edit ending " + nameEnd));
    }

    static final RawArm READER = new RawArm("spend0", List.of(READ_REF), List.of(), null, false, false, false, null, -1);

    @Test
    void onlyAnEditInsideTheInlinePayload_atTheInputsIdentity() {
        var ctx = context(token(OWN, ID), token(READ, READ_ID));
        assertEquals("2", AikenLegs.refuseMoreClass(variant(ctx, "inputs", PAYLOAD), ctx, READER).klass());
        var read = AikenLegs.refuseMoreClass(variant(ctx, "reference inputs", PAYLOAD), ctx, READER);
        assertEquals("1/2", read.klass());
        assertEquals("#read:spend0.1", read.entryKey());
        // The wrapper only: OutputDatum's constructor 3, its payload kept.
        for (String list : List.of("inputs", "reference inputs")) {
            var v = variant(ctx, list, "resolved datum tag 3");
            assertNull(AikenLegs.refuseMoreClass(v, ctx, READER), list + ": a wrapper edit");
            assertNull(AikenLegs.i8Exception(v, ctx, READER, new org.julclang.state.testkit.RawI8.Inventory(java.util.Set.of("Go: x")),
                    List.of(), List.of("Go: x")), list + ": a wrapper edit");
            assertNull(org.julclang.state.testkit.RawI8.refuseMore(AikenLegs.refuseMoreClass(v, ctx, READER), List.of()), list);
        }
        // A missing token.
        var noOwn = context(ADA, token(READ, READ_ID));
        assertNull(AikenLegs.refuseMoreClass(variant(noOwn, "inputs", PAYLOAD), noOwn, READER), "the spent input holds no own state token");
        assertEquals("1/2", AikenLegs.refuseMoreClass(variant(noOwn, "reference inputs", PAYLOAD), noOwn, READER).klass());
        var noRead = context(token(OWN, ID), ADA);
        assertNull(AikenLegs.refuseMoreClass(variant(noRead, "reference inputs", PAYLOAD), noRead, READER), "the read's input holds no instance token");
        assertEquals("2", AikenLegs.refuseMoreClass(variant(noRead, "inputs", PAYLOAD), noRead, READER).klass());
        // Another policy's token on the spent input; the own instance token with quantity 2.
        var other = context(token(StateHarness.fill(28, 0x33), ID), token(READ, READ_ID));
        assertNull(AikenLegs.refuseMoreClass(variant(other, "inputs", PAYLOAD), other, READER), "another policy's token");
        var two = context(ADA.merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.TWO)), token(READ, READ_ID));
        assertNull(AikenLegs.refuseMoreClass(variant(two, "inputs", PAYLOAD), two, READER), "quantity 2");
    }
}
