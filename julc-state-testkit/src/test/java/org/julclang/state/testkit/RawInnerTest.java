package org.julclang.state.testkit;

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
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r7 (the coordinator's condition on RawInner): the one ruling 4/B position the legs and the processor gate share is
 * given only for the inner-constructor edit of the spent input's InlineDatum payload, on an input that holds exactly the
 * own state's token; the edit may change nothing else but the two places that carry the same datum (the script info's
 * datum argument, which the ledger builds from the spent input's datum, and under ruling B the arm's continuing output's
 * InlineDatum payload, when it is that datum). The OutputDatum wrapper's tag ({@code resolved datum tag N}) is never such
 * an edit.
 */
class RawInnerTest {
    static final byte[] OWN = StateHarness.fill(28, 0x3C), ID = StateHarness.fill(32, 0x11);
    static final PlutusData STATE = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));
    static final String ONLY = "inputs 0: resolved datum inner constructor 1 (the spent input and its datum argument)";
    static final String CARRIED = "inputs 0: resolved datum inner constructor 1";

    static Address own() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
    }

    static Value lovelace() {
        return Value.lovelace(BigInteger.valueOf(2_000_000));
    }

    static Value token(byte[] name, long q) {
        return Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.valueOf(q));
    }

    /** A spend of the own input 0 holding {@code v}, continuing at output 0 with {@code out}. */
    static PlutusData spend(Value v, PlutusData out) {
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        return ScriptContextTestBuilder.spending(ref, STATE).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(ref, new TxOut(own(), v, new OutputDatum.OutputDatumInline(STATE), Optional.empty())))
                .output(new TxOut(own(), v, new OutputDatum.OutputDatumInline(out), Optional.empty())).buildPlutusData();
    }

    static RawArm arm(int continuing) {
        return new RawArm("spend0", List.of(), List.of(), null, false, false, false, null, continuing).withSpent("own state", -1);
    }

    static RawContexts.Variant inner(PlutusData ctx, String name) {
        return RawContextsExtra.variants(ctx).stream().filter(v -> v.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no variant " + name));
    }

    /** {@code v}'s edit, followed by {@code more} (a change outside the payload). */
    static RawContexts.Variant andThen(RawContexts.Variant v, java.util.function.UnaryOperator<PlutusData> more) {
        return new RawContexts.Variant(v.list(), v.name(), (c, k) -> more.apply(v.edit().apply(c, k)));
    }

    static PlutusData.ConstrData info(PlutusData ctx) {
        return (PlutusData.ConstrData) ((PlutusData.ConstrData) ctx).fields().get(0);
    }

    /** {@code ctx} with tx info field {@code f}'s list item {@code i} replaced by {@code g} of it. */
    static PlutusData withItem(PlutusData ctx, int f, int i, java.util.function.UnaryOperator<PlutusData> g) {
        var sc = (PlutusData.ConstrData) ctx;
        var in = info(ctx);
        var items = new java.util.ArrayList<>(((PlutusData.ListData) in.fields().get(f)).items());
        items.set(i, g.apply(items.get(i)));
        var fs = new java.util.ArrayList<>(in.fields());
        fs.set(f, new PlutusData.ListData(items));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, fs), sc.fields().get(1), sc.fields().get(2)));
    }

    static PlutusData withField(PlutusData d, int f, PlutusData to) {
        var c = (PlutusData.ConstrData) d;
        var fs = new java.util.ArrayList<>(c.fields());
        fs.set(f, to);
        return new PlutusData.ConstrData(c.constructorTag().intValueExact(), fs);
    }

    @Test
    void aPosition_onlyForTheInlinePayloadsInnerConstructor_atTheExactOwnStateToken() {
        PlutusData next = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(8));
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), next);
        var v = inner(ctx, ONLY);
        var p = RawInner.position(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE);
        assertNotNull(p, RawInner.whyNot(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE));
        assertEquals("2", p.klass());
        // Exactly what the edit changes: the spent input's InlineDatum payload, retagged (its wrapper, constructor 2, kept),
        // and the script info's datum argument with it; nothing else.
        PlutusData edited = v.edit().apply(ctx, k -> k);
        var r = PlutusData.constr(1, PlutusData.bytes(ID), PlutusData.integer(7));
        assertTrue(RawTranslation.same(edited, RawInner.retagged(ctx, 0, -1, r)), RawTranslation.difference(RawInner.retagged(ctx, 0, -1, r), edited, ""));
        var wrapper = (PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) info(edited).fields().get(0)).items().get(0)).fields().get(1)).fields().get(2);
        assertEquals(BigInteger.TWO, wrapper.constructorTag(), "the InlineDatum wrapper is kept");

        // The input not qualified: its token map under the own policy not exactly {ID: 1} (another 32-byte name beside it,
        // quantity 2, an intent's 0x49 name, no own token): no position. As TokenNames.exactInstance, the map is the own
        // policy's: another policy's token beside it leaves the identity as it is.
        byte[] intent = new byte[29];
        intent[0] = 0x49;
        for (Value held : List.of(lovelace().merge(token(ID, 1)).merge(token(StateHarness.fill(32, 0x77), 1)),
                lovelace().merge(token(ID, 2)), lovelace().merge(token(intent, 1)), lovelace())) {
            PlutusData c = spend(held, next);
            assertNull(RawInner.position(inner(c, ONLY), c, arm(0), 0, LedgerShape.Mintable.NONE), held.toString());
        }
        Value foreign = Value.singleton(new PolicyId(StateHarness.fill(28, 0x5A)), new TokenName(ID), BigInteger.ONE);
        PlutusData f = spend(lovelace().merge(token(ID, 1)).merge(foreign), next);
        assertNotNull(RawInner.position(inner(f, ONLY), f, arm(0), 0, LedgerShape.Mintable.NONE), "another policy's token beside the own state's");
        assertNotNull(TokenNames.exactInstance((PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) info(f).fields().get(0)).items().get(0)).fields().get(1), OWN));
    }

    @Test
    void theCarriedRetag_changesTheContinuingOutputsPayloadOnly_andAnythingMoreIsNoPosition() {
        // Ruling B: the continuing output's datum is the spent one; the family retags it alike (its payload only).
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        var v = inner(ctx, CARRIED);
        var p = RawInner.position(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE);
        assertNotNull(p, RawInner.whyNot(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE));
        assertTrue(p.description().contains("carried into the continuing output"), p.description());
        var r = PlutusData.constr(1, PlutusData.bytes(ID), PlutusData.integer(7));
        PlutusData edited = v.edit().apply(ctx, k -> k);
        assertTrue(RawTranslation.same(edited, RawInner.retagged(ctx, 0, 0, r)), RawTranslation.difference(RawInner.retagged(ctx, 0, 0, r), edited, ""));
        // The same retag with anything else changed is no position: the spent input's value, the continuing output's
        // address or value, the OutputDatum wrapper of the continuing output (a datum hash instead), the redeemer.
        List<java.util.function.UnaryOperator<PlutusData>> more = List.of(
                c -> withItem(c, 0, 0, in -> withField(in, 1, withField(((PlutusData.ConstrData) in).fields().get(1), 1,
                        PlutusData.map(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.map(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(1)))))))),
                c -> withItem(c, 2, 0, o -> withField(o, 0, PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(StateHarness.fill(28, 0x3D))), PlutusData.constr(1)))),
                c -> withItem(c, 2, 0, o -> withField(o, 2, PlutusData.constr(1, PlutusData.bytes(new byte[32])))),
                c -> withField(c, 1, PlutusData.constr(9)));
        for (var m : more) {
            var w = andThen(v, m);
            assertNull(RawInner.position(w, ctx, arm(0), 0, LedgerShape.Mintable.NONE), RawInner.whyNot(w, ctx, arm(0), 0, LedgerShape.Mintable.NONE));
        }
        // No continuing output resolved by the arm, or another index: the carried edit is no position.
        assertNull(RawInner.position(v, ctx, arm(-1), 0, LedgerShape.Mintable.NONE));
        assertNull(RawInner.position(v, ctx, arm(1), 0, LedgerShape.Mintable.NONE));
    }

    @Test
    void theOutputDatumWrappersTag_isNeverTheInnerFamily_norAPayloadEdit() {
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        var tags = RawContexts.variants(ctx).stream().filter(v -> v.list().equals("inputs") && v.name().matches("inputs 0: resolved datum tag \\d+")).toList();
        assertFalse(tags.isEmpty(), "the wrapper family edits the spent input");
        for (var v : tags) {
            assertFalse(RawInner.INNER.matcher(v.name()).matches(), v.name() + ": the inner family's name");
            assertNotNull(RawInner.whyNot(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE), v.name() + ": not a retag of the payload");
            assertNull(RawInner.position(v, ctx, arm(0), 0, LedgerShape.Mintable.NONE), v.name());
            assertFalse(RawArm.onlyInlinePayload(ctx, v.edit().apply(ctx, k -> k), 0, 0), v.name() + ": not inside the payload");
        }
    }

    /** {@code ctx} with the script info's Spending datum argument {@code Some(d)}. */
    static PlutusData withArgument(PlutusData ctx, PlutusData d) {
        var sc = (PlutusData.ConstrData) ctx;
        var p = (PlutusData.ConstrData) sc.fields().get(2);
        return new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                new PlutusData.ConstrData(1, List.of(p.fields().get(0), PlutusData.constr(0, d)))));
    }

    @Test
    void f66_theSpentInputsPayloadEdit_isAPositionOnlyWithTheDatumArgumentAlike() {
        // #253 r8 (ADR-0026 r37 F66): the spent input's payload edited with the argument set alike is one edit; the
        // payload edited alone (the argument left at the old datum) is not: off-ledger by (c), never a position.
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        PlutusData retagged = PlutusData.constr(1, PlutusData.bytes(ID), PlutusData.integer(7));
        PlutusData inputOnly = withItem(ctx, 0, 0, in -> {
            var c = (PlutusData.ConstrData) in;
            return new PlutusData.ConstrData(0, List.of(c.fields().get(0), withField(c.fields().get(1), 2, PlutusData.constr(2, retagged))));
        });
        PlutusData alike = RawContexts.argumentAlike(ctx, inputOnly, 0);
        assertNotSame(inputOnly, alike);
        assertTrue(RawTranslation.same(withArgument(inputOnly, retagged), alike), "the argument becomes Some of the edited payload");
        assertTrue(RawArm.onlyInlinePayload(ctx, alike, 0, 0));
        assertFalse(RawArm.onlyInlinePayload(ctx, inputOnly, 0, 0), "the payload alone: (c), no position");
        // A base whose argument is not the spent datum: argumentAlike leaves the edit as it is.
        PlutusData other = withArgument(ctx, PlutusData.integer(5));
        PlutusData otherEdit = withArgument(inputOnly, PlutusData.integer(5));
        assertSame(otherEdit, RawContexts.argumentAlike(other, otherEdit, 0));
    }

    @Test
    void f70_theTwinsLabel_saysWhatItsEditDoes_onEachContext() {
        // #253 r8 F70: where the argument is Some of the spent datum the twin sets it and says so; where it is not (an
        // off-ledger base by (c)) the twin cannot, and says "(the spent input only)". labelProblem checks each against its edit.
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        var both = inner(ctx, ONLY);
        PlutusData e = both.edit().apply(ctx, k -> k);
        assertNotEquals(((PlutusData.ConstrData) ctx).fields().get(2), ((PlutusData.ConstrData) e).fields().get(2));
        assertNull(RawInner.labelProblem(both.name(), ctx, e));
        PlutusData other = withArgument(ctx, PlutusData.integer(5));
        String only = "inputs 0: resolved datum inner constructor 1 (the spent input only)";
        var twin = inner(other, only);
        assertTrue(RawContextsExtra.variants(other).stream().noneMatch(v -> v.name().equals(ONLY)));
        PlutusData oe = twin.edit().apply(other, k -> k);
        assertNull(RawInner.labelProblem(twin.name(), other, oe));
        // A wrong label either way is a problem; the carried family's name (no parenthesis) is not checked.
        assertNotNull(RawInner.labelProblem(only, ctx, e));
        assertNotNull(RawInner.labelProblem(ONLY, other, oe));
        assertNull(RawInner.labelProblem(CARRIED, ctx, e));
    }

    @Test
    void c363_theSpentInputsBranch_neverFallsThroughToTheInputOnlyComparison() {
        // #253 r9 C363: the base's argument already equals the edited payload (not the base's): the input-only edit makes the
        // two equal but changed one place only. No position; nor where the base's argument is None or the spend has none.
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        PlutusData retagged = PlutusData.constr(1, PlutusData.bytes(ID), PlutusData.integer(7));
        PlutusData off = withArgument(ctx, retagged);
        PlutusData inputOnly = withItem(off, 0, 0, in -> {
            var c = (PlutusData.ConstrData) in;
            return new PlutusData.ConstrData(0, List.of(c.fields().get(0), withField(c.fields().get(1), 2, PlutusData.constr(2, retagged))));
        });
        assertSame(inputOnly, RawContexts.argumentAlike(off, inputOnly, 0));
        assertFalse(RawArm.onlyInlinePayload(off, inputOnly, 0, 0));
        var sc = (PlutusData.ConstrData) off;
        var p = (PlutusData.ConstrData) sc.fields().get(2);
        PlutusData none = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), new PlutusData.ConstrData(1, List.of(p.fields().get(0), PlutusData.constr(1)))));
        var ni = (PlutusData.ConstrData) inputOnly;
        PlutusData noneEdited = new PlutusData.ConstrData(0, List.of(ni.fields().get(0), ni.fields().get(1), ((PlutusData.ConstrData) none).fields().get(2)));
        assertFalse(RawArm.onlyInlinePayload(none, noneEdited, 0, 0), "an argument None: no position");
    }

    /** {@code spend}'s spent input with its datum {@code od} (an OutputDatum) in place of the inline one. */
    static PlutusData withSpentDatum(PlutusData ctx, PlutusData od) {
        return withItem(ctx, 0, 0, in -> {
            var c = (PlutusData.ConstrData) in;
            return new PlutusData.ConstrData(0, List.of(c.fields().get(0), withField(c.fields().get(1), 2, od)));
        });
    }

    @Test
    void c365_aDatumHash_isA32ByteHashOfTheArgumentsDatum_elseOffLedger() {
        // #253 r9 C365 (Codex): a datum-hash constructor holding anything but a 32-byte hash of the argument's datum is not
        // the ledger's (r37 (c)). Codex's base (Constr 1 [32 arbitrary bytes], the argument Some(STATE)) and its two
        // variants are off-ledger; the control (Constr 1 [blake2b-256 of STATE's CBOR]) is a ledger context, its variants not.
        PlutusData ctx = spend(lovelace().merge(token(ID, 1)), STATE);
        byte[] hash = com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(org.julclang.core.cbor.PlutusDataCborEncoder.encode(STATE));
        PlutusData valid = withSpentDatum(ctx, PlutusData.constr(1, PlutusData.bytes(hash)));
        assertNull(LedgerShape.offLedger(null, valid), "the control: Some of the hashed datum");
        PlutusData arbitrary = withSpentDatum(ctx, PlutusData.constr(1, PlutusData.bytes(StateHarness.fill(32, 0x5A))));
        assertNotNull(LedgerShape.offLedger(null, arbitrary), "a hash of another datum");
        assertNotNull(LedgerShape.offLedger(null, withSpentDatum(ctx, PlutusData.constr(1, PlutusData.bytes(java.util.Arrays.copyOf(hash, 31))))), "31 bytes");
        assertNotNull(LedgerShape.offLedger(null, withSpentDatum(ctx, PlutusData.constr(1, PlutusData.integer(1)))), "not bytes");
        for (PlutusData base : List.of(arbitrary, valid)) {
            for (String end : List.of("datum field replaced by an integer", "datum field replaced by an unknown constructor")) {
                var v = RawContexts.variants(base).stream().filter(x -> x.list().equals("inputs") && x.name().startsWith("inputs 0: resolved")
                        && x.name().endsWith(end)).findFirst().orElseThrow(() -> new AssertionError("no variant " + end));
                assertNotNull(LedgerShape.offLedger(null, v.edit().apply(base, k -> k)), end + (base == valid ? " (on the control)" : ""));
            }
        }
    }
}
