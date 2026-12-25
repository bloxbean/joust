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

    // #253 r7 C-kind: an instance-kind arm (RawArm.of takes the kind from the description's call; a hand-built arm states it).
    static final RawArm READER = new RawArm("spend0", List.of(READ_REF), List.of(), null, false, false, false, null, -1).withSpent("own state", -1);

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

    static com.fasterxml.jackson.databind.JsonNode description(String contract) throws java.io.IOException {
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(java.nio.file.Files.readString(
                AikenLegs.AIKEN_CLASSES.resolve("META-INF/joust/org.julclang.state.examples.dsl." + contract + ".json")));
    }

    /**
     * #245 r7 (the coordinator's ruling on Settle SPEND #4): a base is off-ledger for rule 8 when an input, a reference input
     * or an output holds a token of the own policy that the policy cannot mint, by the contract's description. Settle's
     * ownHeld base (the instance token beside the own policy's {@code coin}; Settle mints no fungible kind) is excluded;
     * the same base with only the instance token stays a base; Coins (a fungible kind) may hold its coin; an object token
     * (0x4F) on a contract with no owned type is unmintable; a 0x4B name is a fungible kind's (reserved only when keyed);
     * another policy's tokens never count.
     */
    @Test
    void offLedger_anOwnPolicyTokenThePolicyCannotMint() throws Exception {
        var settle = description("Settle");
        byte[] coin = "coin".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var ownHeld = context(ADA.merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.ONE))
                .merge(Value.singleton(new PolicyId(OWN), new TokenName(coin), BigInteger.valueOf(5))), token(READ, READ_ID));
        String why = org.julclang.state.testkit.LedgerShape.unmintable(settle, ownHeld);
        assertNotNull(why, "Settle's ownHeld base");
        assertTrue(why.startsWith("inputs 0 holds the own policy's token 636f696e"), why);
        var instanceOnly = context(token(OWN, ID), token(READ, READ_ID));
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(settle, instanceOnly), "the instance token alone: a base");
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(description("Coins"), ownHeld), "a fungible kind mints its coin");
        byte[] object = StateHarness.fill(29, 0x4F);
        var withObject = context(token(OWN, ID).merge(Value.singleton(new PolicyId(OWN), new TokenName(object), BigInteger.ONE)), token(READ, READ_ID));
        assertNotNull(org.julclang.state.testkit.LedgerShape.unmintable(settle, withObject), "no owned type: no object token");
        assertNotNull(org.julclang.state.testkit.LedgerShape.unmintable(description("Coins"), withObject), "nor a fungible name");
        // A 0x4B name (29 bytes) is reserved only in keyed contracts: Coins (fungible, no keyed type) mints it by action
        // (ValueAdapter.mintable); Settle (neither) cannot.
        byte[] keyedName = StateHarness.fill(29, 0x4B);
        var withKeyed = context(token(OWN, ID).merge(Value.singleton(new PolicyId(OWN), new TokenName(keyedName), BigInteger.ONE)), token(READ, READ_ID));
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(description("Coins"), withKeyed), "Coins mints a 0x4B name by action");
        assertNotNull(org.julclang.state.testkit.LedgerShape.unmintable(settle, withKeyed), "Settle mints none");
        var foreign = context(token(OWN, ID).merge(Value.singleton(new PolicyId(StateHarness.fill(28, 0x33)), new TokenName(coin), BigInteger.ONE)),
                token(READ, READ_ID));
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(settle, foreign), "another policy's token");
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(null, ownHeld), "no description: nothing judged");
    }

    /**
     * #245 r8 C237 (Codex), by description: a 0x4B name beside the instance token is a fungible name of Coins (a fungible
     * kind, no keyed type: the own state's datum is class 2), and a keyed object's in a contract with a keyed type (a
     * reserved kind beside the instance: no own state, no position), fungible or not.
     */
    @Test
    void c237_a0x4BNameBesideTheInstance_byTheContractsKinds() throws Exception {
        var coins = org.julclang.state.testkit.LedgerShape.Mintable.of(description("Coins"));
        assertTrue(coins.fungible() && !coins.keyed(), coins.toString());
        var keyedDescription = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"definitions": {"p.V.Lifecycle": {"anyOf": [{"title": "ByAction"}]}},
                 "x-joust": {"package": "p", "validator": "V", "keyed": {"tags": {"Entry": 0}}}}
                """);
        var keyed = org.julclang.state.testkit.LedgerShape.Mintable.of(keyedDescription);
        assertTrue(keyed.fungible() && keyed.keyed(), keyed.toString());
        byte[] k = StateHarness.fill(29, 0x5C);
        k[0] = 0x4B;
        var ctx = context(token(OWN, ID).merge(Value.singleton(new PolicyId(OWN), new TokenName(k), BigInteger.valueOf(3))), token(READ, READ_ID));
        var v = variant(ctx, "inputs", PAYLOAD);
        assertEquals("2", AikenLegs.refuseMoreClass(v, ctx, READER, coins).klass(), "Coins: a fungible 0x4B name");
        assertNull(AikenLegs.refuseMoreClass(v, ctx, READER, keyed), "a keyed contract: a keyed object's name");
        assertNull(AikenLegs.refuseMoreClass(v, ctx, READER), "no kinds: no other name");
        // Off-ledger alike: Coins mints the 0x4B name, the keyed contract mints it as a keyed object, Settle neither.
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(description("Coins"), ctx));
        assertNull(org.julclang.state.testkit.LedgerShape.unmintable(keyedDescription, ctx));
        assertNotNull(org.julclang.state.testkit.LedgerShape.unmintable(description("Settle"), ctx));
    }

    /**
     * #245 r8 C234 (Codex): an off-ledger context excluding two names (Settle's coin and a one-byte 0x4F name, as
     * AikenProbeFourWayTest's ownHeld bases hold them) has both collected; a second distinct off-ledger context of the
     * same arm is a base of its own; the same context again is none, and every name is still collected for the proofs.
     */
    @Test
    void c234_everyExcludedName_andEveryDistinctOffLedgerBase() throws Exception {
        var settle = description("Settle");
        byte[] coin = "coin".getBytes(java.nio.charset.StandardCharsets.US_ASCII), oh = {0x4F};
        var one = context(token(OWN, ID).merge(Value.singleton(new PolicyId(OWN), new TokenName(coin), BigInteger.valueOf(5))), token(READ, READ_ID));
        var two = context(token(OWN, ID).merge(Value.singleton(new PolicyId(OWN), new TokenName(coin), BigInteger.valueOf(5)))
                .merge(Value.singleton(new PolicyId(OWN), new TokenName(oh), BigInteger.ONE)), token(READ, READ_ID));
        assertEquals(List.of("636f696e"), org.julclang.state.testkit.LedgerShape.unmintableNames(settle, one));
        assertEquals(java.util.Set.of("636f696e", "4f"), java.util.Set.copyOf(org.julclang.state.testkit.LedgerShape.unmintableNames(settle, two)));
        assertTrue(org.julclang.state.testkit.LedgerShape.unmintable(settle, two).endsWith("; and 1 more such name"),
                org.julclang.state.testkit.LedgerShape.unmintable(settle, two));
        var bases = new org.julclang.state.testkit.OffLedgerBases();
        String arm = "Settle SPEND #4";
        assertTrue(bases.take("Settle", arm, one, org.julclang.state.testkit.LedgerShape.unmintable(settle, one),
                org.julclang.state.testkit.LedgerShape.unmintableNames(settle, one)), "the arm's first off-ledger base");
        assertTrue(bases.take("Settle", arm, two, org.julclang.state.testkit.LedgerShape.unmintable(settle, two),
                org.julclang.state.testkit.LedgerShape.unmintableNames(settle, two)), "a second, distinct one of the same arm");
        assertFalse(bases.take("Settle", arm, two, "again", List.of("4f")), "the same context again is no new base");
        assertEquals(2, bases.count(arm));
        assertEquals(java.util.Map.of("Settle", java.util.Set.of("4f", "636f696e")), bases.names(), "both names, for the proofs");
        var rows = bases.rows("dsl", "default", java.util.Map.of(arm, 1), a -> true);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).startsWith("dsl\tdefault\tSettle SPEND #4\t2\t1\ta ledger base too\t"), rows.get(0));
        assertTrue(rows.get(0).contains("; and 1 more such name"), "each distinct reason: " + rows.get(0));
    }

    /**
     * #245 r8 C236 (Codex): in a mutation run the ledger shape decides the slot before it is taken. An off-ledger context
     * (Settle's give(COIN, 3)) and a ledger-shaped one (give(COIN, 0)) of one arm each take their own slot, in either
     * arrival order: the ledger-shaped base is never displaced.
     */
    @Test
    void c236_anOffLedgerContextNeverTakesTheLedgerBasesSlot_inEitherOrder() {
        String arm = "Settle SPEND #2", off = "inputs 0 holds the own policy's token 636f696e";
        for (boolean offFirst : new boolean[]{true, false}) {
            java.util.Set<String> done = new java.util.HashSet<>();
            var order = offFirst ? List.of(off, "") : List.of("", off);
            var taken = new java.util.ArrayList<String>();
            for (String why : order) {
                String w = why.isEmpty() ? null : why;
                if (done.add(org.julclang.state.testkit.LedgerShape.mutationSlot(arm, w))) taken.add(w == null ? "ledger" : "off-ledger");
            }
            assertEquals(java.util.Set.of("ledger", "off-ledger"), java.util.Set.copyOf(taken), (offFirst ? "off-ledger first" : "ledger first") + ": both taken");
            assertTrue(done.contains(arm), "the ledger base keeps the arm's own slot");
        }
    }

    // #253 r7 C-kind (the M1/M2 legs' half): AikenLegs' refuse-more position (the payload-field family; it gives the inner
    // family none) is the own state's only where the spent input's token kind is the arm's own kind (RawKindCases).
    @Test
    void cKind_theOwnStatesPosition_onlyWhereTheTokenKindIsTheArmsOwn() {
        var d = org.julclang.state.testkit.RawKindCases.descriptions(java.nio.file.Path.of("../../julc-state-testkit/src/test/resources/raw-kind"));
        var bad = org.julclang.state.testkit.RawKindCases.mismatches(d, (c, x) -> {
            var arm = RawArm.of(x, null, c.context(), null);
            var p = AikenLegs.refuseMoreClass(c.variant(), c.context(), arm, org.julclang.state.testkit.LedgerShape.Mintable.of(x));
            return p == null ? null : p.description();
        }, org.julclang.state.testkit.RawKindCases.FIELD);
        org.junit.jupiter.api.Assertions.assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** {@code ctx} with the script info's Spending datum argument {@code Some(d)}. */
    static PlutusData withArgument(PlutusData ctx, PlutusData d) {
        var sc = (PlutusData.ConstrData) ctx;
        var p = (PlutusData.ConstrData) sc.fields().get(2);
        return new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                new PlutusData.ConstrData(1, List.of(p.fields().get(0), PlutusData.constr(0, d)))));
    }

    /**
     * #253 r9 C363 (Codex's Vectors Pick([1,2,3], 0) SPEND #1 reproduction, at the observer's decision): a base whose datum
     * argument is the spent datum's fields under constructor 1 (off-ledger by (c)); the ordinary payload edit "its fields
     * under constructor 1" makes the input's datum equal the argument, so the edited context is a ledger one, but the edit
     * changed only one of the two places. It is no D12 position (the observer records an Aiken-only refusal there as a
     * problem), never class 2. The control: the same edit on the ledger base (argument Some of the payload) is class 2.
     */
    @Test
    void c363_anArgumentThatHappensToEqualTheEditedPayload_isNoPosition() {
        var ledger = context(token(OWN, ID), token(READ, READ_ID));
        PlutusData retagged = PlutusData.constr(1, PlutusData.integer(7));
        var off = withArgument(ledger, retagged);
        assertNotNull(org.julclang.state.testkit.LedgerShape.offLedger(null, off), "the base: off-ledger by (c)");
        var v = variant(off, "inputs", PAYLOAD);
        PlutusData edited = v.edit().apply(off, k -> k);
        assertNull(org.julclang.state.testkit.LedgerShape.offLedger(null, edited), "the edit removes (c): a ledger context");
        assertEquals(((PlutusData.ConstrData) off).fields().get(2), ((PlutusData.ConstrData) edited).fields().get(2), "the argument was not edited");
        assertFalse(RawArm.onlyInlinePayload(off, edited, 0, 0));
        assertNull(AikenLegs.refuseMoreClass(v, off, READER), "never class 2");
        assertNull(org.julclang.state.testkit.RawI8.refuseMore(AikenLegs.refuseMoreClass(v, off, READER), List.of()));
        assertEquals("2", AikenLegs.refuseMoreClass(variant(ledger, "inputs", PAYLOAD), ledger, READER).klass(), "the control");
    }
}
