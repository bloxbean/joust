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
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** ADR-0026 D10 (#234 review C4, C5): only typed script-hash positions are retargeted; values come out in ledger order. */
class ScriptContextsTest {
    static final byte[] A = StateHarness.fill(28, 0xD0), B = StateHarness.fill(28, 0x99), OTHER = StateHarness.fill(28, 0x55);

    static TxOut out(byte[] script, Value v, PlutusData datum) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)), Optional.empty()), v,
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static Value value(byte[]... policies) {
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000));
        for (byte[] p : policies) v = v.merge(Value.singleton(new PolicyId(p), new TokenName(new byte[]{1}), BigInteger.ONE));
        return v;
    }

    /** Every byte string in {@code d}, in order. */
    static void bytes(PlutusData d, List<byte[]> out) {
        switch (d) {
            case PlutusData.BytesData b -> out.add(b.value());
            case PlutusData.IntData i -> { }
            case PlutusData.ListData l -> l.items().forEach(x -> bytes(x, out));
            case PlutusData.ConstrData c -> c.fields().forEach(x -> bytes(x, out));
            case PlutusData.MapData m -> m.entries().forEach(p -> { bytes(p.key(), out); bytes(p.value(), out); });
        }
    }

    static long count(PlutusData d, byte[] x) {
        var all = new java.util.ArrayList<byte[]>();
        bytes(d, all);
        return all.stream().filter(b -> Arrays.equals(b, x)).count();
    }

    @Test
    void retarget_rewritesPoliciesCredentialsAndPurposes_butNeverRedeemersOrDatums() {
        // The redeemer and the datum hold A's bytes as user data (the collision of review C5).
        PlutusData userData = PlutusData.constr(0, PlutusData.bytes(A), PlutusData.integer(0));
        var in = new TxInInfo(new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO), out(A, value(A), userData));
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(userData).input(in)
                .output(out(A, value(A), userData)).mint(Value.singleton(new PolicyId(A), new TokenName(new byte[]{1}), BigInteger.ONE))
                .withdrawal(new Credential.ScriptCredential(new ScriptHash(A)), BigInteger.ZERO)
                .buildPlutusData();
        PlutusData moved = ScriptContexts.retarget(ctx, A, B);
        // A remains exactly in the user data: the redeemer, the input's datum and the output's datum (3 places).
        assertEquals(3, count(moved, A), "user data is never rewritten");
        // B is everywhere the ledger puts the script hash: two addresses, two values, the mint, the withdrawal, the
        // redeemer map's purpose and the script info.
        assertEquals(count(ctx, A) - 3, count(moved, B));
        assertEquals(ctx, ScriptContexts.retarget(moved, B, A), "retargeting back gives the context");
    }

    /** #234 review C15, C16: what retargeting cannot do faithfully is refused, never produced. */
    @Test
    void retarget_refusesACollision_andThePurposesItDoesNotRetarget() {
        PlutusData userData = PlutusData.constr(0, PlutusData.integer(0));
        // A mint (and an output) holding both policies: renamed, the ledger would hold one entry.
        PlutusData both = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(userData).output(out(A, value(A, B), userData))
                .mint(Value.singleton(new PolicyId(A), new TokenName(new byte[]{1}), BigInteger.ONE).merge(Value.singleton(new PolicyId(B), new TokenName(new byte[]{2}), BigInteger.ONE))).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(both, A, B));
        // Withdrawals from both credentials.
        PlutusData withdrawals = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(userData)
                .withdrawal(new Credential.ScriptCredential(new ScriptHash(A)), BigInteger.ZERO)
                .withdrawal(new Credential.ScriptCredential(new ScriptHash(B)), BigInteger.ZERO).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withdrawals, A, B));
        // A certifying script info, and a certificate in the TxInfo, naming the script.
        PlutusData base = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(userData).buildPlutusData();
        var sc = (PlutusData.ConstrData) base;
        PlutusData cert = PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(A)));
        PlutusData certifying = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                PlutusData.constr(3, PlutusData.integer(0), cert)));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(certifying, A, B));
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new java.util.ArrayList<>(info.fields());
        f.set(5, new PlutusData.ListData(List.of(cert)));
        PlutusData withCert = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withCert, A, B));
        // A certificate of another script is carried unchanged.
        f.set(5, new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(OTHER))))));
        PlutusData otherCert = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
        assertEquals(1, count(ScriptContexts.retarget(otherCert, A, B), OTHER));
    }

    /** A minting context for A whose TxInfo field {@code i} is {@code value}. */
    static PlutusData withInfoField(int i, PlutusData value) {
        var sc = (PlutusData.ConstrData) ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.integer(0)).buildPlutusData();
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        assertEquals(16, info.fields().size(), "a V3 TxInfo");
        var f = new java.util.ArrayList<>(info.fields());
        f.set(i, value);
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
    }

    /** #234 review C19: V3 TxInfo's votes (12) and proposals (13) naming the script are refused; datums (10) are user data. */
    @Test
    void retarget_refusesVotesAndProposalsNamingTheScript_butKeepsADatumWithTheSameBytes() {
        // votes: Map Voter (Map GovernanceActionId Vote); a DRep voter (1) with a script credential (1).
        PlutusData voter = PlutusData.constr(1, PlutusData.constr(1, PlutusData.bytes(A)));
        PlutusData actionId = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData votes = new PlutusData.MapData(List.of(new PlutusData.Pair(voter,
                new PlutusData.MapData(List.of(new PlutusData.Pair(actionId, PlutusData.constr(1)))))));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(12, votes), A, B));
        // proposal procedures: [ProposalProcedure deposit returnCredential action], the return credential a script.
        PlutusData proposal = PlutusData.constr(0, PlutusData.integer(100_000_000_000L), PlutusData.constr(1, PlutusData.bytes(A)),
                PlutusData.constr(6));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(proposal))), A, B));
        // A datum holding A's bytes (field 10, the datum map) is user data: carried unchanged.
        PlutusData datums = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[32]), PlutusData.bytes(A))));
        PlutusData moved = ScriptContexts.retarget(withInfoField(10, datums), A, B);
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(0);
        assertEquals(datums, info.fields().get(10));
    }

    /**
     * ADR-0026 M2: the runtime fills the own policy into a call redeemer's wire values (assetsIn) and into a withdrawal
     * redeemer's Approvals; those are renamed (and the value put in ledger order), a bytes argument is not.
     */
    @Test
    void retargetWithRuntime_renamesWireValuesAndApprovals_notBytesArguments() {
        PlutusData wire = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(3)))))));
        PlutusData call = PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(3), wire);
        PlutusData approvals = PlutusData.constr(0, new PlutusData.ListData(List.of(
                PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(new byte[32]), PlutusData.integer(3)))));
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(call).buildPlutusData();
        var sc = (PlutusData.ConstrData) ScriptContexts.retargetWithRuntime(ctx, A, B);
        var r = (PlutusData.ConstrData) sc.fields().get(1);
        assertEquals(PlutusData.bytes(A), r.fields().get(0), "a bytes argument holding the same bytes is user data");
        assertEquals(0, count(r.fields().get(2), A));
        assertEquals(1, count(r.fields().get(2), B));
        var renamed = (PlutusData.ConstrData) ScriptContexts.runtimeRedeemer(approvals, A, B);
        assertEquals(0, count(renamed, A));
        assertEquals(1, count(renamed, B));
        // A redeemer that is neither is carried unchanged; to itself is the identity.
        assertSame(call, ScriptContexts.runtimeRedeemer(call, OTHER, B));
        assertEquals(ctx, ScriptContexts.retargetWithRuntime(ctx, A, A.clone()), "to itself is the identity (#253 C132)");
    }

    /**
     * #245 r1 (#253's retarget rules carried to the runtime's positions): a call redeemer's wire value out of ledger order is
     * not re-sorted: naming the script as a policy it is refused, else it is carried as it is (a token name is not renamed).
     */
    @Test
    void retargetWithRuntime_wireValuesNeverResorted() {
        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        byte[] high = StateHarness.fill(28, 0xFF);
        PlutusData unsortedNamingA = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), one), new PlutusData.Pair(PlutusData.bytes(A), one)));
        PlutusData ctxA = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), unsortedNamingA)).buildPlutusData();
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retargetWithRuntime(ctxA, A, B));
        PlutusData nameA = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), PlutusData.integer(1))));
        PlutusData unsortedNameOnly = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), nameA), new PlutusData.Pair(PlutusData.bytes(OTHER), one)));
        PlutusData ctxName = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.constr(1, PlutusData.integer(3), unsortedNameOnly)).buildPlutusData();
        var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retargetWithRuntime(ctxName, A, B)).fields().get(1);
        assertEquals(unsortedNameOnly, r.fields().get(1), "not re-sorted, and a token name is not renamed");
    }

    /**
     * #253 V602: a value out of ledger order is never re-sorted. Naming the script as a policy, it is refused: whether it is
     * in order depends on the hash's bytes, so no context of the other script has the same malformation. Not naming it, it
     * is carried as it is.
     */
    @Test
    void retarget_aValueOutOfLedgerOrder_isNotRepaired() {
        PlutusData lovelace = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2_000_000))));
        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        byte[] high = StateHarness.fill(28, 0xFF);
        // The lovelace entry's key raised above every policy (0xFF..., before A's 0xD0...): out of order, naming A.
        PlutusData outOfOrder = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), lovelace), new PlutusData.Pair(PlutusData.bytes(A), one)));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutputValue(outOfOrder), A, B));
        // Not naming A: carried exactly, not sorted.
        PlutusData other = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(high), one), new PlutusData.Pair(PlutusData.bytes(OTHER), one)));
        var moved = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retarget(withOutputValue(other), A, B)).fields().get(0);
        var out = (PlutusData.ConstrData) ((PlutusData.ListData) moved.fields().get(2)).items().get(0);
        assertEquals(other, out.fields().get(1));
        // In ledger order, naming A: renamed and re-sorted (B's place may differ from A's).
        PlutusData ordered = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), one), new PlutusData.Pair(PlutusData.bytes(high), one)));
        assertEquals(0, count(ScriptContexts.retarget(withOutputValue(ordered), A, B), A));
    }

    /** A minting context for A with one output whose value is {@code value}. */
    static PlutusData withOutputValue(PlutusData value) {
        PlutusData output = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.constr(1)),
                value, PlutusData.constr(0), PlutusData.constr(1));
        return withInfoField(2, new PlutusData.ListData(List.of(output)));
    }

    /**
     * #253 C132: a credential is rewritten at its field 0 only, every other field kept (never rebuilt from field 0), and the
     * script's hash left at a position not retargeted (a credential of another constructor, a trailing field, a staking
     * pointer, a withdrawal or rewarding credential of an unknown kind) refuses; the opaque datum and redeemer keep their bytes.
     */
    @Test
    void retarget_malformedCredentials_keepTheirFields_orRefuse() {
        PlutusData opaque = PlutusData.constr(0, PlutusData.bytes(A), PlutusData.constr(2, PlutusData.bytes(A)));
        PlutusData none = PlutusData.constr(1);
        java.util.function.BiFunction<PlutusData, PlutusData, PlutusData> output = (cred, stake) -> PlutusData.constr(0,
                PlutusData.constr(0, cred, stake), new PlutusData.MapData(List.of()), PlutusData.constr(2, opaque), none);
        java.util.function.Function<PlutusData, PlutusData> withOutput = o -> withRedeemer(withInfoField(2, new PlutusData.ListData(List.of(o))), opaque);
        PlutusData scriptA = PlutusData.constr(1, PlutusData.bytes(A));
        // Payment credentials: another constructor naming the script refuses; a trailing field is kept, not dropped.
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(PlutusData.constr(2, PlutusData.bytes(A)), none)), A, B));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(
                PlutusData.constr(1, PlutusData.integer(1), PlutusData.bytes(A)), none)), A, B), "the hash past field 0 refuses");
        PlutusData trailing = PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(7));
        PlutusData kept = ScriptContexts.retarget(withOutput.apply(output.apply(trailing, none)), A, B);
        assertEquals(info(withOutput.apply(output.apply(PlutusData.constr(1, PlutusData.bytes(B), PlutusData.integer(7)), none))),
                info(kept), "the trailing field is kept");
        assertEquals(2 * count(opaque, A), count(kept, A), "the output's datum and the redeemer keep the script's bytes");
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(
                PlutusData.constr(1, PlutusData.bytes(A), PlutusData.bytes(A)), none)), A, B), "the hash in a trailing field refuses");
        // Staking credentials: a StakingHash keeps its trailing field; a pointer, or another constructor, naming the script refuses.
        PlutusData keyed = PlutusData.constr(0, PlutusData.bytes(OTHER));
        PlutusData stakedKept = ScriptContexts.retarget(withOutput.apply(output.apply(keyed,
                PlutusData.constr(0, PlutusData.constr(0, scriptA, PlutusData.integer(9))))), A, B);
        assertEquals(info(withOutput.apply(output.apply(keyed, PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(B)),
                PlutusData.integer(9)))))), info(stakedKept));
        for (PlutusData stake : List.of(PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(0), PlutusData.integer(0)),
                PlutusData.constr(2, scriptA), PlutusData.constr(0, PlutusData.constr(2, PlutusData.bytes(A))))) {
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(keyed,
                    PlutusData.constr(0, stake))), A, B), stake.toString());
        }
        // Withdrawals: a credential of another constructor, or with the hash in a trailing field, refuses; a trailing field is kept.
        for (PlutusData k : List.of(PlutusData.constr(2, PlutusData.bytes(A)), PlutusData.constr(1, PlutusData.bytes(OTHER), PlutusData.bytes(A)))) {
            PlutusData w = withRedeemer(withInfoField(6, new PlutusData.MapData(List.of(new PlutusData.Pair(k, PlutusData.integer(0))))), opaque);
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(w, A, B), k.toString());
        }
        PlutusData wKept = ScriptContexts.retarget(withInfoField(6, new PlutusData.MapData(List.of(new PlutusData.Pair(
                PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(3)), PlutusData.integer(0))))), A, B);
        assertEquals(new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(B), PlutusData.integer(3)),
                PlutusData.integer(0)))), ((PlutusData.ConstrData) ((PlutusData.ConstrData) wKept).fields().get(0)).fields().get(6));
        // Rewarding: as the script info and as a redeemer key, a credential of another kind refuses; a trailing field is kept.
        PlutusData base = withRedeemer(withInfoField(6, new PlutusData.MapData(List.of())), opaque);
        var sc = (PlutusData.ConstrData) base;
        for (PlutusData purpose : List.of(PlutusData.constr(2, PlutusData.constr(2, PlutusData.bytes(A))),
                PlutusData.constr(2, PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.bytes(A)))) {
            PlutusData rewarding = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), purpose));
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(rewarding, A, B), "script info " + purpose);
            PlutusData keyedRedeemer = withInfoField(9, new PlutusData.MapData(List.of(new PlutusData.Pair(purpose, opaque))));
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(keyedRedeemer, A, B), "redeemer key " + purpose);
        }
        PlutusData rewardingKept = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                PlutusData.constr(2, PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(5)), PlutusData.integer(6))));
        PlutusData moved = ScriptContexts.retarget(rewardingKept, A, B);
        assertEquals(PlutusData.constr(2, PlutusData.constr(1, PlutusData.bytes(B), PlutusData.integer(5)), PlutusData.integer(6)),
                ((PlutusData.ConstrData) moved).fields().get(2), "a purpose's and its credential's trailing fields are kept");
        assertEquals(opaque, ((PlutusData.ConstrData) moved).fields().get(1), "the redeemer keeps its bytes");
    }

    /** {@code context}'s TxInfo. */
    static PlutusData info(PlutusData context) {
        return ((PlutusData.ConstrData) context).fields().get(0);
    }

    /** {@code context} with redeemer {@code redeemer}. */
    static PlutusData withRedeemer(PlutusData context, PlutusData redeemer) {
        var sc = (PlutusData.ConstrData) context;
        return new PlutusData.ConstrData(0, List.of(sc.fields().get(0), redeemer, sc.fields().get(2)));
    }

    /**
     * #234 r10 (#253's retarget rules, V601): a key credential holding the script's bytes is renamed by position, under the
     * same constructor (an output's payment credential, a withdrawal's credential).
     */
    @Test
    void retarget_keyCredentialsByPosition() {
        PlutusData keyOut = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(A)), PlutusData.constr(1)),
                new PlutusData.MapData(List.of()), PlutusData.constr(0), PlutusData.constr(1));
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retarget(
                withInfoField(2, new PlutusData.ListData(List.of(keyOut))), A, B)).fields().get(0);
        var out = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(2)).items().get(0);
        assertEquals(PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(B)), PlutusData.constr(1)), out.fields().get(0),
                "the key credential holds B under the same constructor");
        PlutusData keyWithdrawal = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(A)), PlutusData.integer(0))));
        var w = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retarget(withInfoField(6, keyWithdrawal), A, B)).fields().get(0);
        assertEquals(0, count(w.fields().get(6), A));
        assertEquals(1, count(w.fields().get(6), B));
    }

    /**
     * #234 r11 (Codex C181-C183): an optional is checked whole after its rewrite (a reference script's or a staking part's
     * trailing field, a None), a spending script info is checked outside its opaque datum, and a position of another shape
     * (an integer credential, an empty script credential, an integer purpose, a value whose policy is no byte string) is
     * refused as malformed, apart from a well-formed value merely out of order.
     */
    @Test
    void retarget_optionalsSpendingInfoAndShapes_refuseLeftoversAndMalformations() {
        PlutusData none = PlutusData.constr(1);
        PlutusData keyed = PlutusData.constr(0, PlutusData.bytes(OTHER));
        PlutusData scriptA = PlutusData.constr(1, PlutusData.bytes(A));
        java.util.function.BiFunction<PlutusData, PlutusData, PlutusData> out = (address, refScript) -> withInfoField(2, new PlutusData.ListData(List.of(
                PlutusData.constr(0, address, new PlutusData.MapData(List.of()), PlutusData.constr(0), refScript))));
        PlutusData plain = PlutusData.constr(0, keyed, none);
        // C181: a reference script Some(A) is renamed; Some(A, A) and a None carrying A refuse.
        PlutusData some = ScriptContexts.retarget(out.apply(plain, PlutusData.constr(0, PlutusData.bytes(A))), A, B);
        assertEquals(0, count(info(some), A));
        for (PlutusData ref : List.of(PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(A)), PlutusData.constr(1, PlutusData.bytes(A)))) {
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(out.apply(plain, ref), A, B), ref.toString());
        }
        // C181: a staking part Some(StakingHash(Script A), A) refuses; without the trailing A it is renamed.
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(out.apply(PlutusData.constr(0, keyed,
                PlutusData.constr(0, PlutusData.constr(0, scriptA), PlutusData.bytes(A))), none), A, B));
        assertEquals(0, count(info(ScriptContexts.retarget(out.apply(PlutusData.constr(0, keyed,
                PlutusData.constr(0, PlutusData.constr(0, scriptA))), none), A, B)), A));
        // C182: Spending(outRef, None, A) refuses; the datum stays opaque (it may hold A).
        var sc = (PlutusData.ConstrData) withInfoField(2, new PlutusData.ListData(List.of()));
        PlutusData ref = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData trailing = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), PlutusData.constr(1, ref, none, PlutusData.bytes(A))));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(trailing, A, B));
        PlutusData datumA = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(A)));
        PlutusData opaque = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), PlutusData.constr(1, ref, datumA)));
        assertEquals(PlutusData.constr(1, ref, datumA), ((PlutusData.ConstrData) ScriptContexts.retarget(opaque, A, B)).fields().get(2));
        // C183: an integer payment credential, an empty script credential, an integer purpose refuse as malformed.
        for (PlutusData cred : List.of(PlutusData.integer(1), PlutusData.constr(1))) {
            var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(out.apply(PlutusData.constr(0, cred, none), none), A, B));
            assertTrue(e.getMessage().startsWith("not retargeted: malformed"), e.getMessage());
        }
        PlutusData intPurpose = withInfoField(9, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.integer(0), PlutusData.integer(0)))));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(intPurpose, A, B));
        // C183: a value whose policy is Constr(1, A) is malformed (refused by retarget and by ledgerOrdered alike, never
        // repaired); a well-formed value out of order that does not name A is kept (an ordering matter, not a malformation).
        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        PlutusData bad = new PlutusData.MapData(List.of(new PlutusData.Pair(scriptA, one)));
        var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutputValue(bad), A, B));
        assertTrue(e.getMessage().startsWith("not retargeted: malformed"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.ledgerOrdered(withOutputValue(bad)));
        PlutusData nonMapTokens = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), PlutusData.integer(1))));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.ledgerOrdered(withOutputValue(nonMapTokens)), "not a ClassCastException");
    }

    /** #234 review C24: retargeting to the same hash is the identity (no collision with itself). */
    @Test
    void retarget_toItself_isTheIdentity() {
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.integer(0))
                .output(out(A, value(A), PlutusData.integer(0))).mint(Value.singleton(new PolicyId(A), new TokenName(new byte[]{1}), BigInteger.ONE))
                .withdrawal(new Credential.ScriptCredential(new ScriptHash(A)), BigInteger.ZERO).buildPlutusData();
        assertEquals(ScriptContexts.ledgerOrdered(ctx), ScriptContexts.ledgerOrdered(ScriptContexts.retarget(ctx, A, A.clone())));
    }

    @Test
    void ledgerOrdered_sortsPoliciesAndTokenNames() {
        // An output whose value lists its policies out of order (the token-dust attack's shape, review C4).
        var v = new PlutusData.MapData(List.of(
                new PlutusData.Pair(PlutusData.bytes(new byte[0]), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2)))) ),
                new PlutusData.Pair(PlutusData.bytes(A), new PlutusData.MapData(List.of(
                        new PlutusData.Pair(PlutusData.bytes(new byte[]{2}), PlutusData.integer(1)),
                        new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))))),
                new PlutusData.Pair(PlutusData.bytes(B), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1)))))));
        var sorted = (PlutusData.MapData) ScriptContexts.orderedValue(v);
        assertArrayEquals(new byte[0], ((PlutusData.BytesData) sorted.entries().get(0).key()).value());
        assertArrayEquals(B, ((PlutusData.BytesData) sorted.entries().get(1).key()).value());
        assertArrayEquals(A, ((PlutusData.BytesData) sorted.entries().get(2).key()).value());
        var tokens = ((PlutusData.MapData) sorted.entries().get(2).value()).entries();
        assertArrayEquals(new byte[]{1}, ((PlutusData.BytesData) tokens.get(0).key()).value());
        // Through a whole context, every output's value and the mint come out ordered.
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(PlutusData.integer(0))
                .output(out(OTHER, value(A, B), PlutusData.integer(0))).buildPlutusData();
        PlutusData ordered = ScriptContexts.ledgerOrdered(ctx);
        assertEquals(ordered, ScriptContexts.ledgerOrdered(ordered), "idempotent");
        assertEquals(count(ctx, A), count(ordered, A));
    }
}
