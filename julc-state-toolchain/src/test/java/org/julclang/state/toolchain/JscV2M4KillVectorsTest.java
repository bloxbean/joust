package org.julclang.state.toolchain;

import org.julclang.core.types.JulcList;
import org.julclang.core.types.JulcMap;
import org.julclang.ledger.TxOutRef;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.MerkleMap;
import org.julclang.state.api.MerkleMaps;
import org.julclang.state.api.Payout;
import org.julclang.state.api.Payouts;
import org.julclang.state.examples.dsl.Armory;
import org.julclang.state.examples.dsl.ArmoryClient;
import org.julclang.state.examples.dsl.ArmoryValidator;
import org.julclang.state.examples.dsl.Fees;
import org.julclang.state.examples.dsl.Ledger;
import org.julclang.state.examples.dsl.LedgerClient;
import org.julclang.state.examples.dsl.LedgerValidator;
import org.julclang.state.examples.dsl.Points;
import org.julclang.state.examples.dsl.PointsClient;
import org.julclang.state.examples.dsl.PointsValidator;
import org.julclang.state.examples.dsl.Shelf;
import org.julclang.state.examples.dsl.ShelfClient;
import org.julclang.state.examples.dsl.ShelfValidator;
import org.julclang.state.examples.dsl.Shop;
import org.julclang.state.examples.dsl.ShopClient;
import org.julclang.state.examples.dsl.ShopValidator;
import org.julclang.state.examples.dsl.Token;
import org.julclang.state.examples.dsl.TokenClient;
import org.julclang.state.examples.dsl.TokenValidator;
import org.julclang.state.examples.dsl.SafesValidator;
import org.julclang.state.examples.dsl.Safes;
import org.julclang.state.examples.dsl.SafesClient;
import org.julclang.state.api.mpf.Mpf;
import org.julclang.state.runtime.InMemoryNodeStore;
import org.julclang.state.runtime.MerkleSupport;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #262 r12 (ADR-0026 D10 on M4): the vectors the M4 mutation run's groups are killed on (examples/dsl-aiken's
 * d10-m4-groups.tsv), each a raw transaction against the M4 contracts' validators (with the M4 leg on, the Aiken
 * validators too), beside an accepted control. Each hostile vector is refused by the JuLC validator; a group's mutant
 * (every member removed) accepts it, and each member kept alone refuses it.
 * <ul>
 *   <li>pay pairs: a destroy of a state input holding a negative balance (a context the ledger refuses and the harness
 *       allows, as M1RefusalsAikenTest's): #pay and payout.paid's positive-amount check each refuse it alone, and with
 *       both gone the transition's negative payout is covered by no output;</li>
 *   <li>allocation pairs (rule 4): a destroy that pays one lovelace less than the balance, against the transition
 *       rewritten to pay the balance less one: the allocation check refuses it with the original or the rewritten
 *       transition, payout.paid refuses it with the original, and with the check gone the rewritten transition
 *       accepts it.</li>
 * </ul>
 */
class JscV2M4KillVectorsTest {

    static final BigInteger ADA = BigInteger.valueOf(1_000_000);
    static final byte[] ADMIN = StateHarness.fill(28, 0xAD), ANN = StateHarness.fill(28, 0xA1), BEN = StateHarness.fill(28, 0xB1);

    static final Map<String, FourWay> LEGS = new LinkedHashMap<>();

    @BeforeAll
    static void crypto() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        if (!LEGS.isEmpty()) return;
        Map<String, String> files = new LinkedHashMap<>();
        for (String c : List.of("Points", "Ledger", "Locker", "Safes", "Shelf", "Armory")) {
            files.put("org/julclang/state/examples/dsl/" + c + ".jsc", Files.readString(JscV2M1aFourWayTest.DSL.resolve(c + ".jsc")));
        }
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        for (var c : r.contracts()) {
            LEGS.put(c.name(), new FourWay(c.name(), files.get("org/julclang/state/examples/dsl/" + c.name() + ".jsc"), c.transitions()));
        }
    }

    // ---------------------------------------------------------------- the interpreters' vectors (FourWay, every leg)
    //
    // Each a call the interpreter and the JVM refuse by one require; with the Aiken leg on, the validators meet the
    // call's proposal (its outcome without that require, its BigMap writes claimed: FourWay.proposalAfter), refused by the
    // require on both, accepted by the Aiken mutant without it.

    static final byte[] SHORT = new byte[27];   // a Key or Hash of 27 bytes: refused by its #input check

    static Tx at(byte[] caller, long received, long balance) {
        return FourWay.tx(caller, received, balance, StateHarness.T0, StateHarness.T0.add(StateHarness.WINDOW_MS));
    }

    static BigMapV bigmap(Object... kv) {
        var m = new LinkedHashMap<Bytes, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put(Bytes.of((byte[]) kv[i]), BigInteger.valueOf(((Number) kv[i + 1]).longValue()));
        return BigMapV.of(m);
    }

    static BigInteger n(long v) {
        return BigInteger.valueOf(v);
    }

    static void refused(String outcome, String what) {
        assertEquals("refused", outcome, what);
    }

    /** Points: #input:spend0.0 (award) and #input:spend2.0 (give), each to a 27-byte key. */
    @Test
    void points_inputs() throws Exception {
        var f = LEGS.get("Points");
        Rec empty = FourWay.rec("State", Bytes.of(ADMIN), n(0), bigmap());
        Rec held = FourWay.rec("State", Bytes.of(ADMIN), n(40), bigmap(ANN, 40));
        refused(f.check("award", empty, List.of(Bytes.of(SHORT), n(5)), at(ADMIN, 0, 0), ADMIN), "award to a 27-byte key");
        refused(f.check("award", held, List.of(Bytes.of(SHORT), n(5)), at(ADMIN, 0, 0), ADMIN), "award to a 27-byte key");
        refused(f.check("give", held, List.of(Bytes.of(SHORT), n(5)), at(ANN, 0, 0), ANN), "give to a 27-byte key");
    }

    /** Ledger: #input:spend2.0 (setLimit), spend3.0 (mint) and spend4.0 (transfer), each to a 27-byte key. */
    @Test
    void ledger_inputs() throws Exception {
        var f = LEGS.get("Ledger");
        var limits = new org.julclang.state.dsl.v2.Interpreter.MapV(List.of(Bytes.of(ANN)), List.of(n(100)));
        Rec s = FourWay.rec("State", Bytes.of(ADMIN), FourWay.rec("Open"), limits, bigmap(ANN, 40), n(40));
        refused(f.check("setLimit", s, List.of(Bytes.of(SHORT), n(5)), null, ADMIN), "setLimit of a 27-byte key");
        refused(f.check("mint", s, List.of(Bytes.of(SHORT), n(5)), null, ADMIN), "mint to a 27-byte key");
        refused(f.check("transfer", s, List.of(Bytes.of(SHORT), n(5)), at(ANN, 0, 0), ANN), "transfer to a 27-byte key");
    }

    static final byte[] POLICY = StateHarness.fill(28, 0x77), GOLD = "gold".getBytes();

    static ValueV gold(long q) {
        return JscV2M2FourWayTest.vv(POLICY, GOLD, BigInteger.valueOf(q));
    }

    /**
     * Locker: #input:mint0.1 (a 27-byte token policy), #pay:spend2.1 (a close with a negative balance, with payout.paid's
     * check its group), #funds:spend0.1 (a lock of 30 with 31 offered, with settle:acceptedOk its group).
     */
    @Test
    void locker_vectors() throws Exception {
        var f = LEGS.get("Locker");
        refused(f.check("init", null, List.of(Bytes.of(SHORT), Bytes.of(GOLD)), at(ADMIN, 0, 0), ADMIN), "a 27-byte token policy");
        Rec empty = FourWay.rec("State", Bytes.of(ADMIN), Bytes.of(POLICY), Bytes.of(GOLD), n(0), bigmap());
        refused(f.check("close", empty, List.of(), f.funds(at(ADMIN, 0, -5_000_000), ValueV.NONE, ValueV.NONE), ADMIN), "a negative balance");
        refused(f.check("lock", empty, List.of(n(30)), f.funds(at(ANN, 0, 0), gold(31), ValueV.NONE), ANN), "30 locked of 31 offered");
    }

    /**
     * Safes: #input:mint2.2 (a 27-byte token policy), #pay:spend1.1 (emptying with a negative balance, with payout.paid's
     * check its group), #funds:mint2.1 (70 accepted of 71 offered, with acceptedOk its group).
     */
    @Test
    void safes_vectors() throws Exception {
        var f = LEGS.get("Safes");
        Rec open = FourWay.rec("State", Bytes.of(ADMIN), true);
        f.defaultShared = open;
        refused(f.check("openSafe", null, List.of(Bytes.of(SHORT), Bytes.of(GOLD), n(70)),
                f.objectFunds(at(ANN, 0, 0), JscV2M2FourWayTest.vv(SHORT, GOLD, BigInteger.valueOf(70)), ValueV.NONE).withShared(open), ANN),
                "a 27-byte token policy");
        refused(f.check("openSafe", null, List.of(Bytes.of(POLICY), Bytes.of(GOLD), n(70)),
                f.objectFunds(at(ANN, 0, 0), gold(71), ValueV.NONE).withShared(open), ANN), "70 accepted of 71 offered");
        Rec made = FourWay.rec("Safe", Bytes.of(ANN), Bytes.of(POLICY), Bytes.of(GOLD), n(70), bigmap(GOLD, 70));
        refused(f.check("empty", made, List.of(), f.objectFunds(at(ANN, 0, -5_000_000), ValueV.NONE, gold(70)), ANN), "a negative balance");
        // Safes.empty's destroy value (rule 4's pair alloc-Safes-empty): pay(owner, balance) pays exactly the balance, so the
        // settle's destroy-value check is masked by the contract's code; the honest call with its payout one lovelace short
        // (the transaction only: what the transition rewritten to pay balance - 1 computes) is refused by the check alone and
        // accepted without it.
        long bal = 5_000_000;
        f.txTweak = tx -> {
            for (int i = 0; i < tx.outputs.size(); i++) {
                var o = tx.outputs.get(i);
                if (o.value().lovelaceOf().equals(BigInteger.valueOf(bal))) {   // the payout (tagged with the object ref)
                    tx.outputs.set(i, new org.julclang.ledger.TxOut(o.address(), o.value().merge(org.julclang.ledger.Value.lovelace(BigInteger.ONE.negate())), o.datum(), o.referenceScript()));
                    return;
                }
            }
            throw new AssertionError("no payout of the balance in " + tx.outputs);
        };
        try {
            f.transactionLevel("empty", made, List.of(), f.objectFunds(at(ANN, 0, bal), ValueV.NONE, gold(70)), ANN);
        } finally {
            f.txTweak = null;
        }
    }

    /**
     * #262 r12 (ruling 2): the per-build own-policy renaming of a state datum is exact and typed. A Locker state whose Hash
     * field (tokenPolicy) holds the own policy (FourWay.ownPolicy) is renamed to the other build's policy in the datum; one
     * holding a foreign policy there is left as it is; the own policy's bytes in the untyped Bytes field (tokenName), or
     * built without provenance in the Hash field, are refused (untranslated), never renamed. The same for arguments
     * (rawArg): the own policy is a reference at init's Hash parameter, not at its Bytes one.
     */
    @Test
    void ownPolicyRenaming_isTypedAndExact() throws Exception {
        var f = LEGS.get("Locker");
        byte[] own = f.harness.policy(), to = StateHarness.fill(28, 0x99), foreign = StateHarness.fill(28, 0x55);
        byte[] ab = {0x61, 0x62};
        java.util.function.Function<Rec, org.julclang.core.PlutusData> translated = state -> {
            f.own.clear();
            Object s = f.java(state);   // declares the state's own-policy references (by type and provenance)
            var out = f.harness.stateOut(s, BigInteger.valueOf(3_000_000));
            var ref = new TxOutRef(new org.julclang.ledger.TxId(new byte[32]), BigInteger.ZERO);
            var tx = new TxModel(TxModel.Kind.ACTION);
            tx.inputs.add(new org.julclang.ledger.TxInInfo(ref, out));
            tx.outputs.add(out);
            var refs = f.own.place(tx, List.of(), own);
            var datum = ((org.julclang.ledger.OutputDatum.OutputDatumInline) out.datum()).datum();
            var ctx = org.julclang.testkit.ScriptContextTestBuilder.spending(ref, datum).redeemer(org.julclang.core.PlutusData.integer(0))
                    .input(new org.julclang.ledger.TxInInfo(ref, out)).output(out).buildPlutusData();
            f.own.clear();
            return AikenLeg.forOther(ctx, own, to, null, AikenLeg.Authorizations.NONE, refs);
        };
        // The own policy at the Hash field: renamed in the datum (input, spending datum, output), nowhere left.
        var renamed = translated.apply(FourWay.rec("State", Bytes.of(ADMIN), f.ownPolicy(), Bytes.of(ab), n(0), bigmap()));
        assertEquals(0, AikenLegOwnScriptTest.payloads(renamed).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, own)).sum());
        assertEquals(3, AikenLegOwnScriptTest.payloads(renamed).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, to)).sum(),
                "the input's datum, the spending datum and the output's datum each name the other build's policy");
        // A foreign policy at the Hash field: never renamed (nor refused).
        var kept = translated.apply(FourWay.rec("State", Bytes.of(ADMIN), Bytes.of(foreign), Bytes.of(ab), n(0), bigmap()));
        assertEquals(3, AikenLegOwnScriptTest.payloads(kept).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, foreign)).sum());
        assertEquals(0, AikenLegOwnScriptTest.payloads(kept).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, to)).sum());
        // The own policy's bytes in the untyped Bytes field (even with provenance), or without provenance in the Hash field:
        // refused, never renamed.
        for (Rec untyped : List.of(FourWay.rec("State", Bytes.of(ADMIN), Bytes.of(foreign), f.ownPolicy(), n(0), bigmap()),
                FourWay.rec("State", Bytes.of(ADMIN), Bytes.of(own.clone()), Bytes.of(ab), n(0), bigmap()))) {
            var e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> translated.apply(untyped));
            assertTrue(e.getMessage().contains("not translated"), e.getMessage());
        }
        // Arguments, by the method's declared parameter types: init(tokenPolicy: Hash, tokenName: Bytes), each at its own field
        // of CreateInstance (seed, tokenPolicy, tokenName, ...: fields 1 and 2).
        var seed = org.julclang.core.PlutusData.bytes(new byte[32]);
        for (int i : new int[]{0, 1}) {
            f.own.clear();
            var tx = new TxModel(TxModel.Kind.CREATE);
            var args = new org.julclang.core.PlutusData[]{org.julclang.core.PlutusData.bytes(foreign), org.julclang.core.PlutusData.bytes(ab)};
            args[i] = f.rawArg("init", i, f.ownPolicy(), BigInteger.ZERO, 1 + i);
            tx.mintRedeemer = org.julclang.core.PlutusData.constr(0, seed, args[0], args[1]);
            var refs = f.own.place(tx, List.of(), own).refs();
            long declared = refs.stream().mapToLong(r -> r.paths().size()).sum();
            assertEquals(i == 0 ? 1 : 0, declared, "init's parameter " + i + (i == 0 ? " (Hash)" : " (Bytes)"));
            f.own.clear();
        }
        // #262 r13 C405 (Codex's relocations, Locker's init with a foreign tokenPolicy): the own policy placed in tokenName
        // (Bytes, field 2) declares nothing, however it was encoded: typed as tokenName itself, untyped (raw: provenance
        // alone, no declaration), or typed as tokenPolicy (argument 0, field 1) and moved into field 2. A context holding it
        // is refused as untranslated, never renamed. (Each context is the retargeted one ownScript is given: its purpose the
        // other build's policy.)
        java.util.List<java.util.function.Supplier<org.julclang.core.PlutusData>> relocated = List.of(
                () -> f.rawArg("init", 1, f.ownPolicy(), BigInteger.ZERO, 2),
                () -> f.raw(f.ownPolicy()),
                () -> f.rawArg("init", 0, f.ownPolicy(), BigInteger.ZERO, 1));
        for (int k = 0; k < relocated.size(); k++) {
            f.own.clear();
            var tx = new TxModel(TxModel.Kind.CREATE);
            tx.mintRedeemer = org.julclang.core.PlutusData.constr(0, seed, org.julclang.core.PlutusData.bytes(foreign), relocated.get(k).get());
            var refs = f.own.place(tx, List.of(), own);
            assertEquals(0, refs.refs().stream().mapToLong(r -> r.paths().size()).sum(), "relocation " + k + " declares no reference");
            var ctx = org.julclang.testkit.ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(to)).redeemer(tx.mintRedeemer).buildPlutusData();
            var e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> AikenLeg.ownScript(ctx, own, to, refs));
            assertTrue(e.getMessage().contains("not translated"), "relocation " + k + ": " + e.getMessage());
            f.own.clear();
        }
        // The control: the same encoding at its own place (tokenPolicy, field 1) is renamed there.
        f.own.clear();
        var tx = new TxModel(TxModel.Kind.CREATE);
        tx.mintRedeemer = org.julclang.core.PlutusData.constr(0, seed, f.rawArg("init", 0, f.ownPolicy(), BigInteger.ZERO, 1), org.julclang.core.PlutusData.bytes(ab));
        var refs = f.own.place(tx, List.of(), own);
        var ctx = org.julclang.testkit.ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(to)).redeemer(tx.mintRedeemer).buildPlutusData();
        var r = AikenLeg.ownScript(ctx, own, to, refs);
        assertEquals(0, AikenLegOwnScriptTest.payloads(r).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, own)).sum(), "the own policy at its place: renamed");
        assertTrue(AikenLegOwnScriptTest.payloads(r).stream().mapToLong(d -> AikenLegOwnScriptTest.count(d, to)).sum() > 0, "the other build's policy there");
        f.own.clear();
    }

    static final byte[] OTHER_INSTANCE = StateHarness.fill(32, 0x3C);   // another instance's token name under the own policy

    /**
     * #accept and #send of the own policy's reserved names (groups accept-Locker-lock, send-Locker-unlock,
     * accept-Safes-openSafe): the own policy as the contract stores or receives it (FourWay.ownPolicy at a Hash field or
     * parameter: each build sees its own script's policy there, AikenLeg's typed renaming, #262 r12). A Locker of another
     * instance's thread token of its own policy (a 32-byte name: reserved, and one the policy mints, so the context is one a
     * ledger can hold): locking it is refused by #accept and by the settle's method_value, unlocking it (the token from the
     * caller's input) by #send and the settle's per-send method_value; a Safe opened on one is refused by #accept and the
     * creation's method_value. Each is
     * refused with the same whole trace list by both builds only because each build sees its own policy (without the
     * renaming the Aiken build saw a foreign policy and refused at the settle instead). No accepted control here: every
     * name of the own policy a ledger can hold is reserved (an ordinary name of the own policy is off-ledger: the policy
     * cannot mint it); ownPolicyRenaming_isTypedAndExact is the renaming's positive test.
     */
    @Test
    void reservedNamesOfTheOwnPolicy() throws Exception {
        var locker = LEGS.get("Locker");
        Bytes own = locker.ownPolicy();
        ValueV v = JscV2M2FourWayTest.vv(own.bytes(), OTHER_INSTANCE, BigInteger.ONE);
        Rec empty = FourWay.rec("State", Bytes.of(ADMIN), own, Bytes.of(OTHER_INSTANCE), n(0), bigmap());
        Rec some = FourWay.rec("State", Bytes.of(ADMIN), own, Bytes.of(OTHER_INSTANCE), n(1), bigmap(ANN, 1));
        refused(locker.check("lock", empty, List.of(n(1)), locker.funds(at(ANN, 0, 0), v, ValueV.NONE), ANN), "locking another instance's token");
        assertEquals("domain:accept", locker.lastRefusal);
        // The state cannot hold another of its policy's tokens (effects.lifecycle_token_of: exactly one; such an input is
        // junk, refused before any arm on both builds), so the token sent comes from the caller's own input: the call's
        // proposal (the outcome without #send) with the state output's value left whole and the caller's input holding the
        // token, a balanced transaction a ledger can hold. #send refuses it on both builds; without #send the settle's
        // per-send method_value does; without both it is accepted (group send-Locker-unlock).
        var token = org.julclang.ledger.Value.singleton(new org.julclang.ledger.PolicyId(own.bytes()), new org.julclang.ledger.TokenName(OTHER_INSTANCE), BigInteger.ONE);
        locker.txTweak = tx -> {
            var st = tx.outputs.get(0);
            tx.outputs.set(0, new org.julclang.ledger.TxOut(st.address(), st.value().merge(token), st.datum(), st.referenceScript()));
            var w = tx.inputs.get(1);
            assertTrue(w.resolved().address().credential() instanceof org.julclang.ledger.Credential.PubKeyCredential, "the caller's input: " + w);
            tx.inputs.set(1, new org.julclang.ledger.TxInInfo(w.outRef(), new org.julclang.ledger.TxOut(w.resolved().address(),
                    w.resolved().value().merge(token), w.resolved().datum(), w.resolved().referenceScript())));
        };
        try {
            refused(locker.check("unlock", some, List.of(n(1)), locker.funds(at(ANN, 0, 0), ValueV.NONE, ValueV.NONE), ANN), "unlocking another instance's token");
        } finally {
            locker.txTweak = null;
        }
        assertEquals("domain:send", locker.lastRefusal);
        assertTrue(locker.lastVerdict.toString().contains("#send:spend1.1"), "the validator refuses it by #send: " + locker.lastVerdict);
        var safes = LEGS.get("Safes");
        Rec open = FourWay.rec("State", Bytes.of(ADMIN), true);
        safes.defaultShared = open;
        Bytes sown = safes.ownPolicy();
        refused(safes.check("openSafe", null, List.of(sown, Bytes.of(OTHER_INSTANCE), n(1)),
                safes.objectFunds(at(ANN, 0, 0), JscV2M2FourWayTest.vv(sown.bytes(), OTHER_INSTANCE, BigInteger.ONE), ValueV.NONE).withShared(open), ANN),
                "a safe of another instance's token");
        assertEquals("domain:accept", safes.lastRefusal);
    }

    static final byte[] LONG = new byte[65];   // a BigMap key of 65 bytes: refused by its library's key limit

    /**
     * The BigMap key limit (64 bytes) of each keyed write: Shelf's put_key (note) and remove_key (forget, of a 65-byte key
     * the map holds), Safes' and Armory's set_int_key (note, stash).
     */
    @Test
    void bigMapKeyLimits() throws Exception {
        var shelf = LEGS.get("Shelf");
        var none = org.julclang.state.dsl.v2.Interpreter.Opt.NONE;
        var notes = new LinkedHashMap<Bytes, Object>();
        notes.put(Bytes.of(LONG), Bytes.of("x".getBytes()));
        Rec t = FourWay.rec("State", Bytes.of(ADMIN), org.julclang.state.dsl.v2.Interpreter.MapV.EMPTY, BigMapV.of(Map.of()), none);
        Rec held = FourWay.rec("State", Bytes.of(ADMIN), org.julclang.state.dsl.v2.Interpreter.MapV.EMPTY, BigMapV.of(notes), none);
        refused(shelf.check("note", t, List.of(Bytes.of(LONG), Bytes.of("!".getBytes())), at(ANN, 0, 0), ANN), "a note under a 65-byte key");
        refused(shelf.check("forget", held, List.of(Bytes.of(LONG)), null, ADMIN), "forgetting a 65-byte key");
        var safes = LEGS.get("Safes");
        safes.defaultShared = FourWay.rec("State", Bytes.of(ADMIN), true);
        Rec made = FourWay.rec("Safe", Bytes.of(ANN), Bytes.of(POLICY), Bytes.of(GOLD), n(70), bigmap(GOLD, 70));
        refused(safes.check("note", made, List.of(Bytes.of(LONG), n(7)), safes.objectFunds(at(ANN, 0, 0), ValueV.NONE, gold(70)), ANN),
                "a safe's note under a 65-byte key");
        var armory = LEGS.get("Armory");
        armory.defaultShared = FourWay.rec("State", Bytes.of(ADMIN), true);
        Rec vault = FourWay.rec("Vault", Bytes.of(ANN), n(0), bigmap());
        refused(armory.check("stash", vault, List.of(Bytes.of(LONG), n(2)), null, ANN), "stashing a 65-byte item");
    }

    /**
     * #262 r13 (C404, V716): a negative BigMap value where no require of the contract refuses it first: Safes.note writes
     * any integer (its value -1, under a short key), and Bounds' write and discarded compute one (JscV2M1aFourWayTest).
     * BigMap.set's own check refuses it ("BigMap.set: a value cannot be negative") on every leg; without that check the
     * write still fails, in integer_to_bytearray (untraced): bigmap.set_int's mutant is killed by its trace (rule 2).
     */
    @Test
    void negativeBigMapWrites() throws Exception {
        var safes = LEGS.get("Safes");
        safes.defaultShared = FourWay.rec("State", Bytes.of(ADMIN), true);
        Rec made = FourWay.rec("Safe", Bytes.of(ANN), Bytes.of(POLICY), Bytes.of(GOLD), n(70), bigmap(GOLD, 70));
        refused(safes.check("note", made, List.of(Bytes.of("k".getBytes()), n(-1)), safes.objectFunds(at(ANN, 0, 0), ValueV.NONE, gold(70)), ANN),
                "a safe's note of -1");
        refused(safes.check("note", made, List.of(Bytes.of(GOLD), n(-1)), safes.objectFunds(at(ANN, 0, 0), ValueV.NONE, gold(70)), ANN),
                "a safe's note of -1 over a key the map holds");
    }

    /** MapVotes: a vote with no votes under its voter (check:any); creations under ill-formed params (#params, paramsQuorum). */
    @Test
    void mapVotes_vectors() throws Exception {
        JscV2M3MatrixTest.build();
        byte[] a = JscV2M3MatrixTest.A, b = JscV2M3MatrixTest.B, c = JscV2M3MatrixTest.C;
        var f = JscV2M3MatrixTest.legs("MapVotes", FourWay.rec("Config", JscV2M3cFourWayTest.keys(a, b, c), n(2)));
        var p = new PurposeLegs(f);
        var self = PurposeLegs.scriptCred(f.harness.policy());
        refused(p.as(List.of(a, b), List.of()).check("decide", List.of(PurposeLegs.voter("DRepVoter", self), List.of()), null), "no votes");
        // The params: a 27-byte council key (#params), a quorum over the council, a zero quorum, an unsorted council.
        for (Rec params : List.of(FourWay.rec("Config", JscV2M3cFourWayTest.keys(a, SHORT, c), n(2)),
                FourWay.rec("Config", JscV2M3cFourWayTest.keys(a, b, c), n(4)),
                FourWay.rec("Config", JscV2M3cFourWayTest.keys(a, b, c), n(0)),
                FourWay.rec("Config", JscV2M3cFourWayTest.keys(b, a, c), n(2)))) {
            var g = JscV2M3MatrixTest.legs("MapVotes", params);
            Rec made = FourWay.rec("State", Bytes.of(a), BigMapV.of(Map.of()));
            refused(g.check("init", null, List.of(), at(a, 0, 0), a, made), "created under " + params);
        }
    }

    /**
     * MapInbox's #read (REDECODE, as M2's): a quote reading an oracle state whose publisher has 27 bytes is refused with
     * #read:spend1.1 (the check, and the decoder after it with the same key: the mutant's refusal is the validator's).
     */
    @Test
    void mapInbox_readOfAnotherShape() throws Exception {
        JscV2M3MatrixTest.build();
        var f = JscV2M3MatrixTest.legs("MapInbox", FourWay.rec("Config", JscV2M3MatrixTest.FEED));
        Rec s = FourWay.rec("State", Bytes.of(JscV2M3MatrixTest.A), n(0), bigmap());
        Rec bad = FourWay.rec("Oracle.State", Bytes.of(SHORT), n(5), JscV2M1aFourWayTest.T0.subtract(n(1000)));
        refused(f.check("quote", s, List.of(), at(JscV2M3MatrixTest.B, 0, 0).withReads(Map.of("feed", bad)), null), "a read state with a 27-byte publisher");
        assertEquals("input:p", f.lastRefusal);
    }

    /** The harness of a spec on the M4 legs, its negative payouts unpaid in a mutation run (as FourWay's). */
    static <S> StateHarness<S> harness(org.julclang.state.runtime.ContractSpec<S> spec) {
        StateHarness<S> h = AikenLeg.of(spec);
        h.unpaidNegativePayouts(FourWay.MUTATION_RUN).unsentNegativeSends(FourWay.MUTATION_RUN);
        return h;
    }

    /** A destroy of {@code before} (its maps' claims attached), holding {@code lovelace} in all, paying {@code payouts}. */
    static <S> TxModel destroy(StateHarness<S> h, Class<S> type, S before, BigInteger lovelace,
                               java.util.function.Function<Ctx, Object> redeemer, Object burn, JulcList<Payout> payouts, byte[] signer) {
        var live = new StateHarness.Live<>(StateHarness.LIVE_REF, before, lovelace);
        Ctx ctx = h.ctx(signer, BigInteger.ZERO, lovelace);
        TxModel tx = h.destroy(live, redeemer.apply(ctx), burn, payouts, signer, ctx);
        if (hasMaps(type)) {
            var ms = new MerkleSupport(new InMemoryNodeStore());
            tx = h.withClaims(tx, ms.prepare(h.policy(), type, before, null, StateHarness.LIVE_REF).claims());
        }
        return tx;
    }

    static boolean hasMaps(Class<?> type) {
        for (var c : type.getRecordComponents()) if (c.getType() == MerkleMap.class) return true;
        return false;
    }

    static BigInteger negative(StateHarness<?> h) {
        return BigInteger.valueOf(-5_000_000);
    }

    /**
     * The three checks of an instance's close that pays the whole balance to one key: accepted when it pays the balance;
     * refused with a negative balance (the pay pair) and when it pays one lovelace less (the allocation pair).
     */
    static <S> void closeVectors(StateHarness<S> h, Class<S> type, S state, java.util.function.Function<Ctx, Object> close, Object burn, byte[] to,
                                 String what) {
        BigInteger held = BigInteger.valueOf(h.minAda()).add(ADA.multiply(BigInteger.valueOf(5)));
        h.assertAccepted(destroy(h, type, state, held, close, burn, Payouts.of(to, held), to));
        h.assertRejected(destroy(h, type, state, negative(h), close, burn, JulcList.empty(), to), what + ": a negative balance (the pay pair)");
        h.assertRejected(destroy(h, type, state, held, close, burn, Payouts.of(to, held.subtract(BigInteger.ONE)), to),
                what + ": one lovelace of the balance unpaid (the allocation pair)");
    }

    @Test
    void points_close() {
        var h = harness(PointsClient.SPEC);
        closeVectors(h, Points.State.class, new Points.State(ADMIN, BigInteger.ZERO, MerkleMaps.empty()), PointsValidator.Close::new,
                new PointsValidator.BurnInstance(), ADMIN, "Points.close");
    }

    @Test
    void token_close() {
        var h = harness(TokenClient.SPEC);
        closeVectors(h, Token.State.class, new Token.State(ADMIN, BigInteger.ZERO, MerkleMaps.empty()), TokenValidator.Close::new,
                new TokenValidator.BurnInstance(), ADMIN, "Token.close");
    }

    @Test
    void shelf_close() {
        var h = harness(ShelfClient.SPEC);
        closeVectors(h, Shelf.State.class, new Shelf.State(ADMIN, JulcMap.empty(), MerkleMaps.empty(), Optional.empty()), ShelfValidator.Close::new,
                new ShelfValidator.BurnInstance(), ADMIN, "Shelf.close");
    }

    /** Ledger.settle outside Closed pays the admin the balance: the close vectors. */
    @Test
    void ledger_settle_open() {
        var h = harness(LedgerClient.SPEC);
        closeVectors(h, Ledger.State.class, new Ledger.State(ADMIN, new Ledger.Open(), JulcMap.empty(), MerkleMaps.empty(), BigInteger.ZERO),
                LedgerValidator.Settle::new, new LedgerValidator.BurnInstance(), ADMIN, "Ledger.settle (open)");
    }

    /**
     * Ledger.settle when Closed by BEN pays BEN half the balance and the admin the rest: with a negative balance both
     * payouts are negative (#pay:spend5.1 refuses first, #pay:spend5.2 next, payout.paid's check last: their group).
     */
    @Test
    void ledger_settle_closed() {
        var h = harness(LedgerClient.SPEC);
        var s = new Ledger.State(ADMIN, new Ledger.Closed(BigInteger.ONE, BEN), JulcMap.empty(), MerkleMaps.empty(), BigInteger.ZERO);
        BigInteger held = BigInteger.valueOf(h.minAda()).add(ADA.multiply(BigInteger.valueOf(5)));
        BigInteger half = held.divide(BigInteger.TWO);
        var pays = JulcList.<Payout>empty().prepend(new Payout(ADMIN, held.subtract(half))).prepend(new Payout(BEN, half));
        h.assertAccepted(destroy(h, Ledger.State.class, s, held, LedgerValidator.Settle::new, new LedgerValidator.BurnInstance(), pays, ADMIN));
        h.assertRejected(destroy(h, Ledger.State.class, s, negative(h), LedgerValidator.Settle::new, new LedgerValidator.BurnInstance(),
                JulcList.empty(), ADMIN), "Ledger.settle (closed): a negative balance");
        // #262 r13 (V717, C409): a balance of -1. The closer's half, quot(-1, 2), is 0 (quotient_integer rounds toward zero), so
        // #pay:spend5.1 passes and the admin's -1 - 0 = -1 meets #pay:spend5.2 alone; without it, payout.paid's positive-amount
        // check refuses it under its own trace (#pay:spend5.2's trace kill), and with both gone (and #pay:spend5.1) the group
        // pay-Ledger-settle-closed accepts it.
        h.assertRejected(destroy(h, Ledger.State.class, s, BigInteger.valueOf(-1), LedgerValidator.Settle::new, new LedgerValidator.BurnInstance(),
                JulcList.empty(), ADMIN), "Ledger.settle (closed): a balance of -1");
    }

    /** Shop.close with no lines pays the owner the balance: the close vectors; with one line, the line's cut and the rest. */
    @Test
    void shop_close() {
        var h = harness(ShopClient.SPEC);
        closeVectors(h, Shop.State.class, new Shop.State(ADMIN, ADA, JulcList.empty(), new Fees.Basic(), BigInteger.ZERO, new byte[0]),
                ShopValidator.Close::new, new ShopValidator.BurnInstance(), ADMIN, "Shop.close (no line)");
        // One line of 10%: with a negative balance its cut is negative (#pay:spend3.1 refuses first, then #pay:spend3.2,
        // payout.paid's check last: their group).
        var lines = JulcList.<Fees.Line>empty().prepend(new Fees.Line(ANN, BigInteger.valueOf(1000)));
        var s = new Shop.State(ADMIN, ADA, lines, new Fees.Basic(), BigInteger.ZERO, new byte[0]);
        BigInteger held = BigInteger.valueOf(h.minAda()).add(ADA.multiply(BigInteger.valueOf(5)));
        BigInteger cut = held.multiply(BigInteger.valueOf(1000)).divide(BigInteger.valueOf(10_000));
        var pays = JulcList.<Payout>empty().prepend(new Payout(ADMIN, held.subtract(cut))).prepend(new Payout(ANN, cut));
        h.assertAccepted(destroy(h, Shop.State.class, s, held, ShopValidator.Close::new, new ShopValidator.BurnInstance(), pays, ADMIN));
        h.assertRejected(destroy(h, Shop.State.class, s, negative(h), ShopValidator.Close::new, new ShopValidator.BurnInstance(),
                JulcList.empty(), ADMIN), "Shop.close (one line): a negative balance");
    }

    /** Armory's owned closeVault pays the vault's owner its balance: the close vectors on an owned object. */
    @Test
    void armory_closeVault() {
        var h = harness(ArmoryClient.SPEC);
        var vault = new Armory.Vault(ANN, BigInteger.ZERO, MerkleMaps.empty());
        var holding = new ArmoryValidator.Holding(h.instanceId(), vault);
        BigInteger held = BigInteger.valueOf(h.minAda()).add(ADA.multiply(BigInteger.valueOf(5)));
        java.util.function.BiFunction<BigInteger, JulcList<Payout>, TxModel> close = (lovelace, pays) -> {
            var obj = new StateHarness.LiveObject(StateHarness.OBJECT_REF, holding, lovelace);
            Ctx ctx = h.ctx(ANN, BigInteger.ZERO, lovelace);
            TxModel tx = h.destroyObject(obj, new ArmoryValidator.CloseVault(ctx), new ArmoryValidator.BurnInstance(), pays, ANN, ctx);
            var ms = new MerkleSupport(new InMemoryNodeStore());
            return h.withClaims(tx, ms.prepare(h.policy(), Armory.Vault.class, vault, null, StateHarness.OBJECT_REF).claims());
        };
        h.assertAccepted(close.apply(held, Payouts.of(ANN, held)));
        h.assertRejected(close.apply(negative(h), JulcList.empty()), "Armory.closeVault: a negative balance (the pay pair)");
        h.assertRejected(close.apply(held, Payouts.of(ANN, held.subtract(BigInteger.ONE))), "Armory.closeVault: one lovelace unpaid (the allocation pair)");
    }

    /**
     * Ledger.transfer of zero to oneself ("amount must be positive", its second instance): the body without the require
     * writes the caller's balance twice, unchanged, which the interpreter's proposal cannot express (its maps record
     * contents, not writes), so the transaction is built here, its claims as the runtime prepares them.
     */
    @Test
    void ledger_transferOfZero() {
        var h = harness(LedgerClient.SPEC);
        var store = new InMemoryNodeStore();
        var seeding = new MerkleSupport(store);
        var empty = new Ledger.State(ADMIN, new Ledger.Open(), JulcMap.empty(), MerkleMaps.empty(), BigInteger.valueOf(40));
        var filled = seeding.run(() -> new Ledger.State(ADMIN, new Ledger.Open(), JulcMap.empty(),
                MerkleMaps.setInt(MerkleMaps.empty(), ANN, BigInteger.valueOf(40)), BigInteger.valueOf(40)));
        var before = seeding.prepare(h.policy(), Ledger.State.class, empty, filled, StateHarness.LIVE_REF).stored();
        h.assertAccepted(transfer(h, store, before, BEN, BigInteger.ONE));
        h.assertRejected(transfer(h, store, before, ANN, BigInteger.ZERO), "Ledger.transfer of zero to oneself");
        h.assertRejected(transfer(h, store, before, BEN, BigInteger.ZERO), "Ledger.transfer of zero");
    }

    /** ANN's transfer of {@code amount} to {@code to}: Ledger.transfer's body after its requires, its maps claimed. */
    static TxModel transfer(StateHarness<Ledger.State> h, InMemoryNodeStore store, Ledger.State before, byte[] to, BigInteger amount) {
        var ms = new MerkleSupport(store);
        var after = ms.run(() -> {
            MerkleMap b = before.balances();
            BigInteger left = MerkleMaps.getInt(b, ANN, BigInteger.ZERO).subtract(amount);
            MerkleMap w = MerkleMaps.setInt(b, ANN, left);
            return new Ledger.State(before.admin(), before.phase(), before.limits(),
                    MerkleMaps.setInt(w, to, MerkleMaps.getInt(w, to, BigInteger.ZERO).add(amount)), before.supply());
        });
        var p = ms.prepare(h.policy(), Ledger.State.class, before, after, StateHarness.LIVE_REF);
        Ctx ctx = h.ctx(ANN, BigInteger.ZERO, BigInteger.ZERO);
        var live = h.live(before, BigInteger.ZERO);
        return h.withClaims(h.act(live, new LedgerValidator.Transfer(to, amount, ctx), p.stored(), JulcList.empty(), ANN, ctx), p.claims());
    }

    // ---------------------------------------------------------------- the support library's vectors (bigmap.ak)

    static byte[] intBytes(long v) {
        return org.julclang.stdlib.Builtins.integerToByteString(true, 0, BigInteger.valueOf(v));
    }

    /** Points' state with {@code ANN} holding 40, its map's nodes in {@code store}. */
    static Points.State pointsHeld(StateHarness<Points.State> h, InMemoryNodeStore store) {
        var seeding = new MerkleSupport(store);
        var empty = new Points.State(ADMIN, BigInteger.valueOf(40), MerkleMaps.empty());
        var filled = seeding.run(() -> new Points.State(ADMIN, BigInteger.valueOf(40), MerkleMaps.setInt(MerkleMaps.empty(), ANN, BigInteger.valueOf(40))));
        return seeding.prepare(h.policy(), Points.State.class, empty, filled, StateHarness.LIVE_REF).stored();
    }

    static TxModel award(StateHarness<Points.State> h, Points.State before, Points.State after, java.util.List<org.julclang.state.api.mpf.MapClaim> claims) {
        return h.withClaims(h.act(h.live(before, BigInteger.ZERO), new PointsValidator.Award(ANN, BigInteger.valueOf(5)), after,
                JulcList.empty(), ADMIN, null), claims);
    }

    /**
     * bigmap.lookup's miss outside the witnesses (its fail, and its guard of the empty root): Points.award to ANN, who holds
     * 40, with a claim that witnesses no read and writes ANN = 5 (as if ANN were absent), its new root honest for that. The
     * validator's lookup of ANN fails (the map is not empty); without the fail, or with the guard true, ANN reads as absent
     * and the claim is the transition's.
     */
    @Test
    void bigmap_lookupOutsideTheWitnesses() {
        var h = harness(PointsClient.SPEC);
        var store = new InMemoryNodeStore();
        var before = pointsHeld(h, store);
        var honest = new MerkleSupport(store);
        var next = honest.run(() -> new Points.State(ADMIN, BigInteger.valueOf(45),
                MerkleMaps.setInt(before.points(), ANN, MerkleMaps.getInt(before.points(), ANN, BigInteger.ZERO).add(BigInteger.valueOf(5)))));
        var p = honest.prepare(h.policy(), Points.State.class, before, next, StateHarness.LIVE_REF);
        h.assertAccepted(award(h, before, p.stored(), p.claims()));
        var blind = new MerkleSupport(store);   // no lookup through it: no read witnessed
        var asAbsent = new Points.State(ADMIN, BigInteger.valueOf(45), MerkleMaps.setInt(before.points(), ANN, BigInteger.valueOf(5)));
        var q = blind.prepare(h.policy(), Points.State.class, before, asAbsent, StateHarness.LIVE_REF);
        assertTrue(q.claims().get(0).reads().isEmpty(), "no read witnessed");
        h.assertRejected(award(h, before, q.stored(), q.claims()), "a read outside the witnesses");
    }

    /**
     * bigmap.open's read order: the honest award's claim (ANN 40 -> 45) with a second read proof of ANN appended, holding
     * 10. Both validators find a key's read as the entries list (the proofs reversed) has it first: the appended proof
     * (10 + 5, not the claim's 45: refused); with the reads not reversed, the honest proof (accepted).
     */
    @Test
    void bigmap_openKeepsTheProofsOrder() {
        var h = harness(PointsClient.SPEC);
        var store = new InMemoryNodeStore();
        var before = pointsHeld(h, store);
        var ms = new MerkleSupport(store);
        var next = ms.run(() -> new Points.State(ADMIN, BigInteger.valueOf(45),
                MerkleMaps.setInt(before.points(), ANN, MerkleMaps.getInt(before.points(), ANN, BigInteger.ZERO).add(BigInteger.valueOf(5)))));
        var p = ms.prepare(h.policy(), Points.State.class, before, next, StateHarness.LIVE_REF);
        var c = p.claims().get(0);
        assertEquals(1, c.reads().size());
        var r = c.reads().get(0);
        var other = new org.julclang.state.api.mpf.ReadProof(new org.julclang.state.api.MapEntry(ANN, true, intBytes(10)), r.proof());
        var doubled = new org.julclang.state.api.mpf.MapClaim(c.policy(), c.owner(), c.field(), c.oldRoot(),
                JulcList.<org.julclang.state.api.mpf.ReadProof>empty().prepend(other).prepend(r), c.writes(), c.newRoot());
        h.assertRejected(award(h, before, p.stored(), java.util.List.of(doubled)), "a second read of ANN after the honest one");
    }

    /** Shelf's note of {@code v} under the absent {@code k}, its claim writing {@code writes} (net, in order). */
    static TxModel note(StateHarness<Shelf.State> h, byte[] k, byte[] v, JulcList<org.julclang.state.api.MapEntry> writes) {
        var before = new Shelf.State(ADMIN, JulcMap.empty(), MerkleMaps.empty(), Optional.empty());
        var after = new Shelf.State(ADMIN, JulcMap.empty(), new MerkleMap(Mpf.emptyRoot(), JulcList.empty(), writes), Optional.empty());
        var p = new MerkleSupport(new InMemoryNodeStore()).prepare(h.policy(), Shelf.State.class, before, after, StateHarness.LIVE_REF);
        return h.withClaims(h.act(h.live(before, BigInteger.ZERO), new ShelfValidator.Note(k, v), p.stored(), JulcList.empty(), ANN, null), p.claims());
    }

    static final byte[] K = "k".getBytes(), V = "v".getBytes(), ZZ = {0x00}, ONE = {0x01};

    static JulcList<org.julclang.state.api.MapEntry> writes(org.julclang.state.api.MapEntry... es) {
        JulcList<org.julclang.state.api.MapEntry> out = JulcList.empty();
        for (int i = es.length - 1; i >= 0; i--) out = out.prepend(es[i]);
        return out;
    }

    /**
     * Rule 4's pairs on bigmap's get_option and put (group get-option-Shelf-note, put-order-Shelf-note): Shelf.note's code
     * masks each (a miss and a present empty note both give the prior ""; one put per call), so each pair's transition
     * mutant breaks the mask, and the claim is the one the group's build computes: k's note "00" ‖ v (the Some branch
     * rewritten to prefix 00, get_option answering Some("") on a miss), and the writes 00 then k (a put of 00 before k's,
     * put appending). Every unmutated validator refuses both; each claim is refused by the build without either member.
     */
    @Test
    void bigmap_getOptionAndPutPairs() {
        var h = harness(ShelfClient.SPEC);
        h.assertAccepted(note(h, K, V, writes(new org.julclang.state.api.MapEntry(K, true, V))));
        byte[] prefixed = {0x00, 'v'};
        h.assertRejected(note(h, K, V, writes(new org.julclang.state.api.MapEntry(K, true, prefixed))), "k's note 00 ‖ v (the get_option pair)");
        h.assertRejected(note(h, K, V, writes(new org.julclang.state.api.MapEntry(ZZ, true, ONE), new org.julclang.state.api.MapEntry(K, true, V))),
                "the writes 00 then k (the put pair)");
    }

    /**
     * check:underInstance (a creation's object pinned to a 32-byte instance): Armory.openVault naming an instance of 31
     * bytes, the reference input holding the policy's token of that name (no ledger holds one: the policy mints 32-byte
     * instance names only), so only the check refuses it.
     */
    @Test
    void armory_openVaultUnderA31ByteInstance() {
        var h = harness(ArmoryClient.SPEC);
        var vault = new Armory.Vault(ANN, BigInteger.ZERO, MerkleMaps.empty());
        Ctx ctx = h.ctx(ANN, BigInteger.ZERO, BigInteger.ZERO);
        var shared = new Armory.State(ADMIN, true);
        var claims = new MerkleSupport(new InMemoryNodeStore()).prepareCreation(h.policy(), Armory.Vault.class, vault, h.seed()).claims();
        java.util.function.Function<byte[], TxModel> open = id -> h.withClaims(h.createObject(new ArmoryValidator.OpenVault(h.seed(), id, ctx),
                new ArmoryValidator.Holding(id, vault), shared, ctx), claims);
        h.assertAccepted(open.apply(h.instanceId()));
        h.assertRejected(underShortInstance(h, open), "an object under a 31-byte instance");
    }

    /**
     * The same for Safes.openSafe (one gold token accepted, its notes map written at creation): the second instance of the
     * kind, in its own group.
     */
    @Test
    void safes_openSafeUnderA31ByteInstance() {
        var h = harness(SafesClient.SPEC);
        Ctx ctx = h.ctx(ANN, BigInteger.ZERO, BigInteger.ZERO);
        var shared = new Safes.State(ADMIN, true);
        var ms = new MerkleSupport(new InMemoryNodeStore());
        var made = ms.run(() -> new Safes.Safe(ANN, POLICY, GOLD, BigInteger.ONE, MerkleMaps.setInt(MerkleMaps.empty(), GOLD, BigInteger.ONE)));
        var p = ms.prepareCreation(h.policy(), Safes.Safe.class, made, h.seed());
        var gold = org.julclang.ledger.Value.singleton(new org.julclang.ledger.PolicyId(POLICY), new org.julclang.ledger.TokenName(GOLD), BigInteger.ONE);
        java.util.function.Function<byte[], TxModel> open = id -> {
            TxModel tx = h.withClaims(h.createObject(new SafesValidator.OpenSafe(h.seed(), id, POLICY, GOLD, BigInteger.ONE, ctx, gold.toPlutusData()),
                    new SafesValidator.Holding(id, p.stored()), shared, ctx), p.claims());
            var o = tx.outputs.get(0);
            tx.outputs.set(0, new org.julclang.ledger.TxOut(o.address(), o.value().merge(gold), o.datum(), o.referenceScript()));
            return tx;
        };
        h.assertAccepted(open.apply(h.instanceId()));
        h.assertRejected(underShortInstance(h, open), "a safe under a 31-byte instance");
    }

    /**
     * check:underInstance (a creation's object pinned to a 32-byte instance; group underInstance-*): the creation naming an
     * instance of 31 bytes, the reference input holding the policy's token of that name (no ledger holds one: the policy
     * mints 32-byte instance names only). The check refuses it, and objects.shared_state's is_instance_token after it; with
     * both gone the creation reads that reference input's state and is accepted.
     */
    static TxModel underShortInstance(StateHarness<?> h, java.util.function.Function<byte[], TxModel> open) {
        byte[] shortId = java.util.Arrays.copyOf(h.instanceId(), 31);
        TxModel tx = open.apply(shortId);
        var ref = tx.referenceInputs.get(0);
        var o = ref.resolved();
        var renamed = org.julclang.ledger.Value.lovelace(BigInteger.valueOf(h.minAda())).merge(org.julclang.ledger.Value.singleton(
                new org.julclang.ledger.PolicyId(h.policy()), new org.julclang.ledger.TokenName(shortId), BigInteger.ONE));
        tx.referenceInputs.set(0, new org.julclang.ledger.TxInInfo(ref.outRef(), new org.julclang.ledger.TxOut(o.address(), renamed, o.datum(), o.referenceScript())));
        return tx;
    }

    static TxOutRef ref(int b, int i) {
        return new TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, b)), BigInteger.valueOf(i));
    }
}
