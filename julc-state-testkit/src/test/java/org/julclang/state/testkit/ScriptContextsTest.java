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

    /**
     * #234 review C15, C16: what retargeting cannot do faithfully is refused, never produced. ADR-0026 M3c: a certifying
     * script info and the TxInfo's certificate naming the script are retargeted (they were refused before M3).
     */
    @Test
    void retarget_refusesACollision_andRetargetsCertificates() {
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
        PlutusData cert = PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.constr(1));   // RegStaking(Script A, None)
        PlutusData certifying = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                PlutusData.constr(3, PlutusData.integer(0), cert)));
        PlutusData certifyingB = ScriptContexts.retarget(certifying, A, B);
        assertEquals(0, count(certifyingB, A), "the script info's certificate names B");
        assertEquals(certifying, ScriptContexts.retarget(certifyingB, B, A));
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new java.util.ArrayList<>(info.fields());
        // A delegation (2) of the script's stake credential to a pool, and a registration with deposit (0) of it.
        PlutusData deleg = PlutusData.constr(2, PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.constr(0, PlutusData.bytes(OTHER)));
        f.set(5, new PlutusData.ListData(List.of(cert, deleg)));
        PlutusData withCert = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
        PlutusData withCertB = ScriptContexts.retarget(withCert, A, B);
        assertEquals(0, count(withCertB, A));
        assertEquals(1, count(withCertB, OTHER), "the pool's key hash stays");
        // A DRep registration (4) of the script, and a vote delegation (2: stake and vote) to the script as DRep.
        PlutusData drepReg = PlutusData.constr(4, PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.integer(500_000_000L));
        PlutusData voteDeleg = PlutusData.constr(2, PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(2, PlutusData.bytes(OTHER), PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(A)))));
        f.set(5, new PlutusData.ListData(List.of(drepReg, voteDeleg)));
        PlutusData dreps = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
        assertEquals(0, count(ScriptContexts.retarget(dreps, A, B), A));
        // #253 V601: a key credential (0) holding the script's bytes (a vector's "own hash under the wrong constructor") is
        // decided by position: it holds B under the same constructor.
        f.set(5, new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(A)), PlutusData.constr(1)))));
        PlutusData keyCred = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
        var keyCredInfo = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retarget(keyCred, A, B)).fields().get(0);
        assertEquals(new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(B)), PlutusData.constr(1)))),
                keyCredInfo.fields().get(5));
        // #253 V605: the script's bytes at a position not retargeted (a pool registration's key hash, 7; a certificate of an
        // unknown kind) refuse rather than pass through.
        for (PlutusData c : List.of(PlutusData.constr(7, PlutusData.bytes(A), PlutusData.bytes(OTHER)), PlutusData.constr(11, PlutusData.bytes(A)))) {
            f.set(5, new PlutusData.ListData(List.of(c)));
            PlutusData unrenamed = new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(unrenamed, A, B), c.toString());
        }
        // A certificate of another script is carried unchanged.
        f.set(5, new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(OTHER)), PlutusData.constr(1)))));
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

    /**
     * #234 review C19, ADR-0026 M3c: V3 TxInfo's voters (12) and proposal procedures (13) naming the script are retargeted
     * at their typed positions (the voter's credential; the return credential and a guardrail script hash); a new
     * constitution's script and datums (10) are user data.
     */
    @Test
    void retarget_votesAndProposals_atTypedPositions_butKeepsADatumWithTheSameBytes() {
        // votes: Map Voter (Map GovernanceActionId Vote); a DRep voter (1) with a script credential (1).
        PlutusData voter = PlutusData.constr(1, PlutusData.constr(1, PlutusData.bytes(A)));
        PlutusData actionId = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData votes = new PlutusData.MapData(List.of(new PlutusData.Pair(voter,
                new PlutusData.MapData(List.of(new PlutusData.Pair(actionId, PlutusData.constr(1)))))));
        PlutusData votesB = ScriptContexts.retarget(withInfoField(12, votes), A, B);
        assertEquals(0, count(votesB, A));
        assertEquals(withInfoField(12, votes), ScriptContexts.retarget(votesB, B, A));
        // Both voters at once: renamed, the map would hold B twice.
        PlutusData both = new PlutusData.MapData(List.of(new PlutusData.Pair(voter, new PlutusData.MapData(List.of())),
                new PlutusData.Pair(PlutusData.constr(1, PlutusData.constr(1, PlutusData.bytes(B))), new PlutusData.MapData(List.of()))));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(12, both), A, B));
        // proposal procedures: [ProposalProcedure deposit returnCredential action], the return credential a script; a
        // treasury withdrawal (2) whose guardrail is the script.
        PlutusData proposal = PlutusData.constr(0, PlutusData.integer(100_000_000_000L), PlutusData.constr(1, PlutusData.bytes(A)),
                PlutusData.constr(6));
        PlutusData treasury = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(2, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.integer(5)))),
                        PlutusData.constr(0, PlutusData.bytes(A))));
        PlutusData proposals = withInfoField(13, new PlutusData.ListData(List.of(proposal, treasury)));
        PlutusData proposalsB = ScriptContexts.retarget(proposals, A, B);
        assertEquals(0, count(proposalsB, A));
        assertEquals(count(proposals, A), count(proposalsB, B), "the return credential, the guardrail and the minting purposes");
        assertEquals(proposals, ScriptContexts.retarget(proposalsB, B, A));
        // A treasury withdrawal that already repeats a key is carried as it is (only a renamed key meeting an unrenamed one
        // is refused).
        PlutusData repeated = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(2, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.integer(5)),
                        new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.integer(6)))), PlutusData.constr(0, PlutusData.bytes(A))));
        assertEquals(0, count(ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(repeated))), A, B), A));
        PlutusData meets = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(2, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.integer(5)),
                        new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(B)), PlutusData.integer(6)))), PlutusData.constr(1)));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(meets))), A, B));
        // #253 V601: a new constitution (5) whose guardrail script is the script: the proposing script's own guardrail, B's
        // for B (Constitution's field 0, an optional script hash).
        PlutusData constitution = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(5, PlutusData.constr(1), PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(A)))));
        PlutusData constitutions = new PlutusData.ListData(List.of(constitution));
        var cInfo = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retarget(withInfoField(13, constitutions), A, B)).fields().get(0);
        assertEquals(new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(5, PlutusData.constr(1), PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(B))))))), cInfo.fields().get(13));
        // #253 V605: the script's bytes in a parameter change's parameters (a position not retargeted) refuse.
        PlutusData paramChange = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(0, PlutusData.constr(1), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.integer(0), PlutusData.bytes(A)))),
                        PlutusData.constr(1)));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(paramChange))), A, B));
        // A datum holding A's bytes (field 10, the datum map) is user data: carried unchanged.
        PlutusData datums = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[32]), PlutusData.bytes(A))));
        PlutusData moved = ScriptContexts.retarget(withInfoField(10, datums), A, B);
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(0);
        assertEquals(datums, info.fields().get(10));
    }

    /**
     * #253 C123: a committee update (governance action 4: prev action, removed members, added members with their terms,
     * quorum) naming the script as a removed or an added member's credential is retargeted (#253 V601: of either
     * constructor), the terms and the quorum kept; a renamed member meeting an unrenamed one is refused, in either list.
     */
    @Test
    void retarget_committeeUpdate_removedAndAddedMembers() {
        PlutusData quorum = PlutusData.constr(0, PlutusData.integer(2), PlutusData.integer(3));
        PlutusData update = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(4, PlutusData.constr(1),
                        new PlutusData.ListData(List.of(PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.constr(0, PlutusData.bytes(A)))),
                        new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.integer(90)),
                                new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(A)), PlutusData.integer(91)),
                                new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(OTHER)), PlutusData.integer(92)))),
                        quorum));
        PlutusData updates = new PlutusData.ListData(List.of(update));
        PlutusData moved = ScriptContexts.retarget(withInfoField(13, updates), A, B);
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(0);
        var action = (PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(13)).items().get(0)).fields().get(2);
        assertEquals(new PlutusData.ListData(List.of(PlutusData.constr(1, PlutusData.bytes(B)), PlutusData.constr(0, PlutusData.bytes(B)))),
                action.fields().get(1), "the removed members renamed, by position (#253 V601: the key credential too)");
        assertEquals(new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(B)), PlutusData.integer(90)),
                new PlutusData.Pair(PlutusData.constr(0, PlutusData.bytes(B)), PlutusData.integer(91)),
                new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(OTHER)), PlutusData.integer(92)))),
                action.fields().get(2), "the added script member renamed, its term kept, the others kept");
        assertEquals(quorum, action.fields().get(3));
        assertEquals(withInfoField(13, updates), ScriptContexts.retarget(moved, B, A), "a round trip");
        // Collisions: the removed list or the added map already holding the other script's credential.
        PlutusData removedBoth = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(4, PlutusData.constr(1),
                        new PlutusData.ListData(List.of(PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.constr(1, PlutusData.bytes(B)))),
                        new PlutusData.MapData(List.of()), quorum));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(removedBoth))), A, B));
        PlutusData addedBoth = PlutusData.constr(0, PlutusData.integer(1), PlutusData.constr(0, PlutusData.bytes(OTHER)),
                PlutusData.constr(4, PlutusData.constr(1), new PlutusData.ListData(List.of()),
                        new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(A)), PlutusData.integer(90)),
                                new PlutusData.Pair(PlutusData.constr(1, PlutusData.bytes(B)), PlutusData.integer(91)))), quorum));
        assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withInfoField(13, new PlutusData.ListData(List.of(addedBoth))), A, B));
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
     * #245 r4 C117 (Codex's case): an Approvals-shaped redeemer is retargeted only in its authorisation role, the redeemer of
     * a Rewarding purpose of a script this transaction withdraws from. A Minting look-alike, and a Rewarding redeemer of a
     * script not withdrawn from, keep the policy (so the leg refuses them as untranslated, never renames them).
     */
    @Test
    void retargetWithRuntime_approvals_onlyInTheirAuthorisationRole() {
        PlutusData approvals = PlutusData.constr(0, new PlutusData.ListData(List.of(
                PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(new byte[32]), PlutusData.integer(3)))));
        var gov = new org.julclang.ledger.Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(OTHER));
        PlutusData lookAlike = ScriptContextTestBuilder.minting(new PolicyId(A))
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Minting(new PolicyId(OTHER)), approvals).buildPlutusData();
        assertEquals(1, count(redeemers(ScriptContexts.retargetWithRuntime(lookAlike, A, B)), A), "a Minting look-alike is not renamed");
        PlutusData notWithdrawn = ScriptContextTestBuilder.minting(new PolicyId(A))
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(gov), approvals).buildPlutusData();
        assertEquals(1, count(redeemers(ScriptContexts.retargetWithRuntime(notWithdrawn, A, B)), A), "no withdrawal, no authorisation role");
        PlutusData approving = ScriptContextTestBuilder.minting(new PolicyId(A)).withdrawal(gov, BigInteger.ZERO)
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(gov), approvals).buildPlutusData();
        PlutusData moved = redeemers(ScriptContexts.retargetWithRuntime(approving, A, B));
        assertEquals(0, count(moved, A));
        assertEquals(1, count(moved, B));
        // The script's own redeemer, shaped as Approvals, evaluated as a Minting: kept.
        PlutusData own = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(approvals).buildPlutusData();
        assertEquals(approvals, ((PlutusData.ConstrData) ScriptContexts.retargetWithRuntime(own, A, B)).fields().get(1));
    }

    static PlutusData redeemers(PlutusData context) {
        return ((PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0)).fields().get(9);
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
     * #234 r13 C194 (on M2): a call redeemer of any constructor tag (2^31, 2^40: opaque data) is read by its full tag: its
     * wire value naming the script is renamed and the tag kept, never an ArithmeticException of the Approvals check.
     */
    @Test
    void retargetWithRuntime_aRedeemerOfAnyTag_isReadWhole() {
        PlutusData one = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1))));
        PlutusData namingA = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(A), one)));
        for (BigInteger tag : List.of(BigInteger.ONE.shiftLeft(31), BigInteger.ONE.shiftLeft(40))) {
            PlutusData redeemer = new PlutusData.ConstrData(tag, List.of(PlutusData.integer(3), namingA));
            PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(redeemer).buildPlutusData();
            var r = (PlutusData.ConstrData) ((PlutusData.ConstrData) ScriptContexts.retargetWithRuntime(ctx, A, B)).fields().get(1);
            assertEquals(tag, r.constructorTag(), "the tag kept whole");
            assertEquals(new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(B), one))), r.fields().get(1), "the wire value renamed");
            PlutusData empty = ScriptContextTestBuilder.minting(new PolicyId(A)).redeemer(new PlutusData.ConstrData(tag, List.of())).buildPlutusData();
            assertEquals(new PlutusData.ConstrData(tag, List.of()),
                    ((PlutusData.ConstrData) ScriptContexts.retargetWithRuntime(empty, A, B)).fields().get(1));
        }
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
     * #253 C132, as #234 r12 settles it: a credential is rewritten at its field 0 only, under its constructor; a credential,
     * staking part, withdrawal or rewarding purpose of another arity or constructor is malformed, refused (a trailing field
     * is no longer kept: V3 has none), and the script's hash at a position not renamed (a staking pointer) refuses; the
     * opaque datum and redeemer keep their bytes.
     */
    @Test
    void retarget_credentialsOfAnotherShape_areRefused_theOpaqueDataKept() {
        PlutusData opaque = PlutusData.constr(0, PlutusData.bytes(A), PlutusData.constr(2, PlutusData.bytes(A)));
        PlutusData none = PlutusData.constr(1);
        java.util.function.BiFunction<PlutusData, PlutusData, PlutusData> output = (cred, stake) -> PlutusData.constr(0,
                PlutusData.constr(0, cred, stake), new PlutusData.MapData(List.of()), PlutusData.constr(2, opaque), none);
        java.util.function.Function<PlutusData, PlutusData> withOutput = o -> withRedeemer(withInfoField(2, new PlutusData.ListData(List.of(o))), opaque);
        PlutusData scriptA = PlutusData.constr(1, PlutusData.bytes(A));
        PlutusData moved = ScriptContexts.retarget(withOutput.apply(output.apply(scriptA, none)), A, B);
        assertEquals(info(withOutput.apply(output.apply(PlutusData.constr(1, PlutusData.bytes(B)), none))), info(moved));
        assertEquals(2 * count(opaque, A), count(moved, A), "the output's datum and the redeemer keep the script's bytes");
        for (PlutusData cred : List.of(PlutusData.constr(2, PlutusData.bytes(A)), PlutusData.constr(1, PlutusData.integer(1), PlutusData.bytes(A)),
                PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(7)), PlutusData.constr(1, PlutusData.bytes(A), PlutusData.bytes(A)))) {
            var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(cred, none)), A, B), cred.toString());
            assertTrue(e.getMessage().startsWith("not retargeted: malformed"), e.getMessage());
        }
        PlutusData keyed = PlutusData.constr(0, PlutusData.bytes(OTHER));
        assertEquals(count(opaque, A), count(info(ScriptContexts.retarget(withOutput.apply(output.apply(keyed, PlutusData.constr(0, PlutusData.constr(0, scriptA)))), A, B)), A),
                "the staking hash renamed; A only in the output's datum");
        for (PlutusData stake : List.of(PlutusData.constr(0, scriptA, PlutusData.integer(9)), PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(0), PlutusData.integer(0)),
                PlutusData.constr(2, scriptA), PlutusData.constr(0, PlutusData.constr(2, PlutusData.bytes(A))))) {
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(withOutput.apply(output.apply(keyed, PlutusData.constr(0, stake))), A, B), stake.toString());
        }
        for (PlutusData k : List.of(PlutusData.constr(2, PlutusData.bytes(A)), PlutusData.constr(1, PlutusData.bytes(OTHER), PlutusData.bytes(A)),
                PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(3)))) {
            PlutusData w = withRedeemer(withInfoField(6, new PlutusData.MapData(List.of(new PlutusData.Pair(k, PlutusData.integer(0))))), opaque);
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(w, A, B), k.toString());
        }
        var sc = (PlutusData.ConstrData) withRedeemer(withInfoField(6, new PlutusData.MapData(List.of())), opaque);
        for (PlutusData purpose : List.of(PlutusData.constr(2, PlutusData.constr(2, PlutusData.bytes(A))),
                PlutusData.constr(2, PlutusData.constr(0, PlutusData.bytes(OTHER)), PlutusData.bytes(A)),
                PlutusData.constr(2, PlutusData.constr(1, PlutusData.bytes(A), PlutusData.integer(5)), PlutusData.integer(6)))) {
            PlutusData rewarding = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), purpose));
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(rewarding, A, B), "script info " + purpose);
            PlutusData keyedRedeemer = withInfoField(9, new PlutusData.MapData(List.of(new PlutusData.Pair(purpose, opaque))));
            assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(keyedRedeemer, A, B), "redeemer key " + purpose);
        }
        PlutusData rewardingA = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), PlutusData.constr(2, scriptA)));
        var r = (PlutusData.ConstrData) ScriptContexts.retarget(rewardingA, A, B);
        assertEquals(PlutusData.constr(2, PlutusData.constr(1, PlutusData.bytes(B))), r.fields().get(2));
        assertEquals(opaque, r.fields().get(1), "the redeemer keeps its bytes");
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

    // ------------------------------------------------------------------ #234 r12: the whole PlutusV3 structure

    static PlutusData c(int tag, PlutusData... fields) { return PlutusData.constr(tag, fields); }
    static PlutusData b(byte[] x) { return PlutusData.bytes(x); }
    static PlutusData i(long n) { return PlutusData.integer(n); }
    static PlutusData list(PlutusData... xs) { return new PlutusData.ListData(List.of(xs)); }
    static PlutusData map(PlutusData... kv) {
        var entries = new java.util.ArrayList<PlutusData.Pair>();
        for (int k = 0; k < kv.length; k += 2) entries.add(new PlutusData.Pair(kv[k], kv[k + 1]));
        return new PlutusData.MapData(entries);
    }

    /** An opaque payload (user data holding the script's bytes): never validated, never renamed, never residual-checked. */
    static final PlutusData OPQ = c(7, b(A), i(-1), list(b(A)));
    /** A ParameterChange's changed parameters (BuiltinData, of any shape; residual-checked as part of a proposal). */
    static final PlutusData ANY = map(i(0), i(1));
    static final byte[] K = StateHarness.fill(28, 0x11), P = StateHarness.fill(28, 0x22), H32 = StateHarness.fill(32, 0x33), ID = StateHarness.fill(32, 0x44);

    static PlutusData cred(byte[] x) { return c(0, b(x)); }
    static PlutusData script(byte[] x) { return c(1, b(x)); }
    static PlutusData some(PlutusData x) { return c(0, x); }
    static final PlutusData NONE = c(1);

    static PlutusData ref(int n) { return c(0, b(StateHarness.fill(32, n)), i(n)); }
    static PlutusData gaid() { return c(0, b(ID), i(1)); }

    /** Every certificate constructor (V3 TxCert 0-10), with every Delegatee and DRep constructor. */
    static List<PlutusData> certs() {
        return List.of(c(0, cred(K), NONE), c(1, script(OTHER), some(i(2_000_000))), c(2, cred(K), c(0, b(P))),
                c(2, cred(K), c(2, b(P), c(2))), c(3, cred(K), c(1, c(0, cred(K))), i(2_000_000)), c(3, cred(K), c(1, c(1)), i(1)),
                c(4, cred(K), i(500)), c(5, cred(K)), c(6, cred(K), i(500)), c(7, b(P), b(H32)), c(8, b(P), i(300)),
                c(9, cred(K), script(OTHER)), c(10, cred(K)));
    }

    /** Every governance action constructor (V3 GovernanceAction 0-6), each in a proposal procedure. */
    static List<PlutusData> proposals() {
        return java.util.stream.Stream.of(c(0, some(gaid()), ANY, some(b(OTHER))), c(1, NONE, c(0, i(10), i(0))),
                c(2, map(script(OTHER), i(5)), NONE), c(3, some(gaid())), c(4, NONE, list(cred(K)), map(script(OTHER), i(9)), c(0, i(2), i(3))),
                c(5, some(gaid()), c(0, some(b(OTHER)))), c(6)).map(a -> c(0, i(100_000), cred(K), a)).toList();
    }

    /**
     * A context with every PlutusV3 constructor outside the script info: the script's hash A at each position renamed (a
     * script credential and a staking hash, a key credential, value policies, the mint, a reference script, a withdrawal,
     * the minting and rewarding redeemer keys), and A only there and in the opaque positions.
     */
    static PlutusData kitchenSink(PlutusData scriptInfo) {
        PlutusData value = map(b(new byte[0]), map(b(new byte[0]), i(2_000_000)), b(OTHER), map(b(new byte[]{2}), i(3)), b(A), map(b(new byte[]{1}), i(1)));
        PlutusData out1 = c(0, c(0, script(A), some(c(0, script(A)))), value, c(0), some(b(A)));
        PlutusData out2 = c(0, c(0, cred(A), some(c(1, i(1), i(2), i(3)))), value, c(1, b(H32)), NONE);
        PlutusData out3 = c(0, c(0, script(OTHER), NONE), map(b(new byte[0]), map(b(new byte[0]), i(5))), c(2, OPQ), NONE);
        PlutusData range = c(0, c(0, c(1, i(1_000)), c(1)), c(0, c(2), c(0)));
        PlutusData votes = map(c(0, script(OTHER)), map(gaid(), c(0)), c(1, cred(K)), map(gaid(), c(1)), c(2, b(P)), map(gaid(), c(2)));
        PlutusData redeemers = map(c(0, b(A)), OPQ, c(1, ref(1)), OPQ, c(2, script(A)), OPQ, c(3, i(0), certs().get(7)), OPQ,
                c(4, c(0, script(OTHER))), OPQ, c(5, i(0), proposals().get(6)), OPQ);
        PlutusData info = c(0, list(c(0, ref(1), out1), c(0, ref(2), out3)), list(c(0, ref(3), out2)), list(out1, out2, out3), i(200_000),
                map(b(A), map(b(new byte[]{1}), i(1))), new PlutusData.ListData(certs()), map(script(A), i(0), cred(K), i(5)), range,
                list(b(K)), redeemers, map(b(H32), OPQ), b(ID), votes, new PlutusData.ListData(proposals()), some(i(100)), NONE);
        return c(0, info, OPQ, scriptInfo);
    }

    /** Every script info constructor (V3 ScriptInfo 0-5), the spending one with and without its datum. */
    static List<PlutusData> scriptInfos() {
        return List.of(c(0, b(A)), c(1, ref(1), some(OPQ)), c(1, ref(1), NONE), c(2, script(A)), c(3, i(0), certs().get(0)),
                c(4, c(1, cred(K))), c(5, i(0), proposals().get(0)));
    }

    /** A path step: a constructor's field, a list's item, or a map entry's key (true) or value (false). */
    record Step(char kind, int index, boolean key) {}

    static PlutusData get(PlutusData d, List<Step> path) {
        for (Step s : path) {
            d = switch (s.kind()) {
                case 'f' -> ((PlutusData.ConstrData) d).fields().get(s.index());
                case 'i' -> ((PlutusData.ListData) d).items().get(s.index());
                default -> s.key() ? ((PlutusData.MapData) d).entries().get(s.index()).key() : ((PlutusData.MapData) d).entries().get(s.index()).value();
            };
        }
        return d;
    }

    static PlutusData set(PlutusData d, List<Step> path, PlutusData x) {
        if (path.isEmpty()) return x;
        Step s = path.get(0);
        var rest = path.subList(1, path.size());
        return switch (s.kind()) {
            case 'f' -> {
                var c = (PlutusData.ConstrData) d;
                var fs = new java.util.ArrayList<>(c.fields());
                fs.set(s.index(), set(fs.get(s.index()), rest, x));
                yield new PlutusData.ConstrData(c.tag(), fs);
            }
            case 'i' -> {
                var items = new java.util.ArrayList<>(((PlutusData.ListData) d).items());
                items.set(s.index(), set(items.get(s.index()), rest, x));
                yield new PlutusData.ListData(items);
            }
            default -> {
                var entries = new java.util.ArrayList<>(((PlutusData.MapData) d).entries());
                var e = entries.get(s.index());
                entries.set(s.index(), s.key() ? new PlutusData.Pair(set(e.key(), rest, x), e.value()) : new PlutusData.Pair(e.key(), set(e.value(), rest, x)));
                yield new PlutusData.MapData(entries);
            }
        };
    }

    /** Every position of {@code d} outside the opaque payloads and the changed parameters, with its path. */
    static void positions(PlutusData d, List<Step> path, List<List<Step>> out) {
        if (d.equals(OPQ) || d.equals(ANY)) return;
        out.add(path);
        switch (d) {
            case PlutusData.ConstrData c -> { for (int k = 0; k < c.fields().size(); k++) positions(c.fields().get(k), append(path, new Step('f', k, false)), out); }
            case PlutusData.ListData l -> { for (int k = 0; k < l.items().size(); k++) positions(l.items().get(k), append(path, new Step('i', k, false)), out); }
            case PlutusData.MapData m -> {
                for (int k = 0; k < m.entries().size(); k++) {
                    positions(m.entries().get(k).key(), append(path, new Step('m', k, true)), out);
                    positions(m.entries().get(k).value(), append(path, new Step('m', k, false)), out);
                }
            }
            default -> { }
        }
    }

    static List<Step> append(List<Step> path, Step s) {
        var p = new java.util.ArrayList<>(path);
        p.add(s);
        return List.copyOf(p);
    }

    /** A datum of another kind than {@code d}. */
    static PlutusData otherKind(PlutusData d) {
        return d instanceof PlutusData.IntData ? b(new byte[]{1}) : i(1);
    }

    /** Tags no V3 constructor has: past every sum, negative, and outside an int on both sides. */
    static final List<BigInteger> OUT_OF_RANGE_TAGS = List.of(BigInteger.valueOf(99), BigInteger.valueOf(-1),
            BigInteger.valueOf(Integer.MIN_VALUE).subtract(BigInteger.ONE), BigInteger.ONE.shiftLeft(31), BigInteger.ONE.shiftLeft(40),
            BigInteger.ONE.shiftLeft(80).negate());

    static void refused(PlutusData ctx, String what) {
        var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(ctx, A, B), what);
        assertTrue(e.getMessage().startsWith("not retargeted: "), what + ": " + e.getMessage());
    }

    /** The kitchen sink with each script info is accepted, renamed everywhere A is typed, and keeps A in the opaque data. */
    @Test
    void validate_everyV3Constructor_isAccepted_andRenamedAtItsTypedPositions() {
        for (PlutusData si : scriptInfos()) {
            PlutusData ctx = kitchenSink(si);
            PlutusData moved = ScriptContexts.retarget(ctx, A, B);
            assertNull(ScriptContexts.where(ScriptContexts.opaqueOut(moved), A, ""), "renamed at every typed position: " + si);
            assertEquals(count(ScriptContexts.opaqueOut(ctx), A), count(ScriptContexts.opaqueOut(moved), B), si.toString());
            assertEquals(count(ctx, A) - count(ScriptContexts.opaqueOut(ctx), A), count(moved, A), "the opaque payloads keep A: " + si);
            assertEquals(ctx, ScriptContexts.retarget(moved, B, A), "and back: " + si);
        }
    }

    /**
     * #234 r12 (C182, C183, C188-C190), table-driven over every constructor, list and map of the kitchen sink (each script
     * info): a field appended (an integer, or the script's hash), a field dropped, a field of another kind, an unknown tag,
     * a list item or a map key (or a non-opaque map value) of another kind; each is refused.
     */
    @Test
    void validate_everyConstructor_refusesAWrongArityAWrongFieldTypeAndAStrayHash() {
        int cases = 0;
        var kinds = new java.util.TreeSet<String>();
        for (PlutusData si : scriptInfos()) {
            PlutusData ctx = kitchenSink(si);
            var all = new java.util.ArrayList<List<Step>>();
            positions(ctx, List.of(), all);
            for (List<Step> path : all) {
                PlutusData node = get(ctx, path);
                switch (node) {
                    case PlutusData.ConstrData con -> {
                        kinds.add(path.size() + ":" + con.tag() + "/" + con.fields().size());
                        var fs = con.fields();
                        for (PlutusData extra : List.of(i(0), b(A))) {
                            var more = new java.util.ArrayList<>(fs);
                            more.add(extra);
                            refused(set(ctx, path, new PlutusData.ConstrData(con.tag(), more)), "a field appended at " + path);
                            cases++;
                        }
                        if (!fs.isEmpty()) {
                            refused(set(ctx, path, new PlutusData.ConstrData(con.tag(), fs.subList(0, fs.size() - 1))), "a field dropped at " + path);
                            cases++;
                        }
                        for (int k = 0; k < fs.size(); k++) {
                            if (fs.get(k).equals(OPQ) || fs.get(k).equals(ANY)) continue;
                            var other = new java.util.ArrayList<>(fs);
                            other.set(k, otherKind(fs.get(k)));
                            refused(set(ctx, path, new PlutusData.ConstrData(con.tag(), other)), "field " + k + " of another kind at " + path);
                            cases++;
                        }
                        // An unknown tag, past the sum or outside an int on either side (#234 r13 C193: a negative tag too).
                        for (BigInteger tag : OUT_OF_RANGE_TAGS) {
                            refused(set(ctx, path, new PlutusData.ConstrData(tag, fs)), "the tag " + tag + " at " + path);
                            cases++;
                        }
                    }
                    case PlutusData.ListData l when !l.items().isEmpty() -> {
                        var items = new java.util.ArrayList<>(l.items());
                        items.add(otherKind(items.get(0)));
                        refused(set(ctx, path, new PlutusData.ListData(items)), "a list item of another kind at " + path);
                        cases++;
                    }
                    case PlutusData.MapData m when !m.entries().isEmpty() -> {
                        var first = m.entries().get(0);
                        var keyed = new java.util.ArrayList<>(m.entries());
                        keyed.add(new PlutusData.Pair(otherKind(first.key()), first.value()));
                        refused(set(ctx, path, new PlutusData.MapData(keyed)), "a map key of another kind at " + path);
                        cases++;
                        if (!first.value().equals(OPQ)) {
                            var valued = new java.util.ArrayList<>(m.entries());
                            valued.set(0, new PlutusData.Pair(first.key(), otherKind(first.value())));
                            refused(set(ctx, path, new PlutusData.MapData(valued)), "a map value of another kind at " + path);
                            cases++;
                        }
                    }
                    default -> { }
                }
            }
        }
        System.out.println("[ScriptContexts] " + cases + " malformed contexts refused, over " + kinds.size() + " constructor positions");
        assertTrue(cases > 2_000, "the table covers every constructor: " + cases);
    }

    /**
     * #234 r12: the script's hash at any byte string outside the opaque payloads either is renamed (a typed position) or
     * refuses the context; no retargeted context names it outside the opaque payloads. The positions not renamed refuse.
     */
    @Test
    void retarget_theScriptsHashAtAnyPosition_isRenamedOrRefused_neverLeftOver() {
        int renamed = 0, refusedN = 0;
        for (PlutusData si : scriptInfos()) {
            PlutusData ctx = kitchenSink(si);
            var all = new java.util.ArrayList<List<Step>>();
            positions(ctx, List.of(), all);
            for (List<Step> path : all) {
                if (!(get(ctx, path) instanceof PlutusData.BytesData leaf) || Arrays.equals(leaf.value(), A)) continue;
                PlutusData withA = set(ctx, path, b(A));
                PlutusData moved;
                try {
                    moved = ScriptContexts.retarget(withA, A, B);
                } catch (IllegalArgumentException e) {
                    assertTrue(e.getMessage().startsWith("not retargeted: "), e.getMessage());
                    refusedN++;
                    continue;
                }
                assertNull(ScriptContexts.where(ScriptContexts.opaqueOut(moved), A, ""), "A left over at " + path);
                renamed++;
            }
        }
        System.out.println("[ScriptContexts] the script's hash put at each byte string: " + renamed + " renamed, " + refusedN + " refused");
        assertTrue(renamed > 0 && refusedN > 0);
        // A signatory, a datum hash and the transaction id are not renamed: each refuses. #253 (ADR-0026 M3c): certificates,
        // votes and proposals (5, 12, 13) are renamed at their typed positions only: each has byte strings renamed (a
        // credential, a voter, a guardrail) and byte strings refused (a pool's key hash, an action id, a previous action).
        PlutusData base = kitchenSink(scriptInfos().get(0));
        for (int field : new int[]{5, 8, 10, 11, 12, 13}) {
            List<Step> at = List.of(new Step('f', 0, false), new Step('f', field, false));
            var paths = new java.util.ArrayList<List<Step>>();
            positions(get(base, at), List.of(), paths);
            int fieldRenamed = 0, fieldRefused = 0;
            for (List<Step> leaf : paths) {
                if (!(get(get(base, at), leaf) instanceof PlutusData.BytesData)) continue;
                var full = new java.util.ArrayList<>(at);
                full.addAll(leaf);
                try {
                    ScriptContexts.retarget(set(base, full, b(A)), A, B);
                    fieldRenamed++;
                } catch (IllegalArgumentException e) {
                    fieldRefused++;
                }
            }
            boolean m3 = field == 5 || field == 12 || field == 13;
            assertTrue(fieldRefused > 0, "TxInfo field " + field + " has positions not renamed");
            assertEquals(m3, fieldRenamed > 0, "TxInfo field " + field + " renamed " + fieldRenamed + ", refused " + fieldRefused);
        }
        refused(withTokenName(base, A), "a token name");
        // The changed parameters (BuiltinData) of a proposal are residual-checked too.
        PlutusData changed = c(0, i(100_000), cred(K), c(0, NONE, map(i(0), b(A)), NONE));
        refused(set(base, List.of(new Step('f', 0, false), new Step('f', 13, false), new Step('i', 0, false)), changed), "a proposal's changed parameters");
    }

    static PlutusData withTokenName(PlutusData ctx, byte[] name) {
        PlutusData mint = map(b(A), map(b(name), i(1)));
        return set(ctx, List.of(new Step('f', 0, false), new Step('f', 4, false)), mint);
    }

    /** Codex's r11 cases, each by name (C188-C190): refused, and Some(A) as a spending datum kept. */
    @Test
    void retarget_codexR11Cases() {
        PlutusData base = kitchenSink(c(0, b(A)));
        var sc = (PlutusData.ConstrData) base;
        java.util.function.Function<PlutusData, PlutusData> withInfo = si -> new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), si));
        // C188: the spending datum's wrapper is checked; only its payload is opaque.
        for (PlutusData datum : List.of(c(1, b(A)), c(0, i(9), b(A)), c(0))) refused(withInfo.apply(c(1, ref(1), datum)), "Spending datum " + datum);
        PlutusData kept = withInfo.apply(c(1, ref(1), some(b(A))));
        assertEquals(c(1, ref(1), some(b(A))), ((PlutusData.ConstrData) ScriptContexts.retarget(kept, A, B)).fields().get(2));
        // C189: a certifying, voting or proposing purpose without its payload, as a redeemer key and as the script info.
        for (PlutusData p : List.of(c(3, i(0)), c(4, i(0)), c(5, i(0)))) {
            refused(withInfo.apply(p), "script info " + p);
            refused(set(base, List.of(new Step('f', 0, false), new Step('f', 9, false)), map(p, OPQ)), "redeemer key " + p);
        }
        // C190: a TxInfo of ten fields, or seventeen with A in the last; an input reference with a trailing A (an input and a
        // reference input); a withdrawal whose amount is A's bytes.
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        refused(new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, info.fields().subList(0, 10)), sc.fields().get(1), sc.fields().get(2))), "ten fields");
        var seventeen = new java.util.ArrayList<>(info.fields());
        seventeen.add(b(A));
        refused(new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, seventeen), sc.fields().get(1), sc.fields().get(2))), "seventeen fields");
        for (int field : new int[]{0, 1}) {
            refused(set(base, List.of(new Step('f', 0, false), new Step('f', field, false), new Step('i', 0, false), new Step('f', 0, false)),
                    c(0, b(StateHarness.fill(32, 1)), i(1), b(A))), "an input reference with a trailing A (TxInfo field " + field + ")");
        }
        refused(set(base, List.of(new Step('f', 0, false), new Step('f', 6, false)), map(script(OTHER), b(A))), "a withdrawal amount of A's bytes");
        // A tag past an int is refused as malformed, not an ArithmeticException.
        refused(withInfo.apply(new PlutusData.ConstrData(java.math.BigInteger.ONE.shiftLeft(80), List.of(b(A)))), "a tag past an int");
    }

    /** {@code d} (a constructor) with the tag {@code tag}, its fields kept. */
    static PlutusData retag(PlutusData d, int tag) {
        return new PlutusData.ConstrData(tag, ((PlutusData.ConstrData) d).fields());
    }

    /** {@code n} constructors nested in one another around {@code leaf}, built without recursion. */
    static PlutusData nested(int n, PlutusData leaf) {
        PlutusData d = leaf;
        for (int i = 0; i < n; i++) d = new PlutusData.ConstrData(0, List.of(d));
        return d;
    }

    /**
     * #234 r14: a deep but valid opaque payload (100,000 levels: as the redeemer, a redeemer map value, a datum map value, an
     * inline datum and the spending datum) stays opaque: never walked, the context retargeted with the very payloads kept;
     * deep data at a checked position (a certificate's credential, a signatory, a value's tokens) is refused as too deep
     * (r15 C201: depth before the structural diagnostic, which shallow malformed data keeps), and so is deep data where V3
     * leaves it arbitrary outside the opaque positions (a parameter change's parameters); the residual search is iterative
     * (C200); nothing ever overflows the stack.
     */
    @Test
    void retarget_deepData_opaqueIsKept_checkedIsRefused_neverAStackOverflow() {
        PlutusData deep = nested(100_000, b(A));
        PlutusData base = kitchenSink(c(1, ref(1), some(deep)));
        List<List<Step>> opaque = List.of(
                List.of(new Step('f', 1, false)),                                                            // the redeemer
                List.of(new Step('f', 0, false), new Step('f', 9, false), new Step('m', 0, false)),          // a redeemer map value
                List.of(new Step('f', 0, false), new Step('f', 10, false), new Step('m', 0, false)),         // a datum map value
                List.of(new Step('f', 0, false), new Step('f', 2, false), new Step('i', 2, false), new Step('f', 2, false), new Step('f', 0, false)));  // an inline datum
        PlutusData ctx = base;
        for (List<Step> path : opaque) ctx = set(ctx, path, deep);
        PlutusData moved = ScriptContexts.retarget(ctx, A, B);
        for (List<Step> path : opaque) assertSame(deep, get(moved, path), "kept, never walked: " + path);
        var si = (PlutusData.ConstrData) ((PlutusData.ConstrData) moved).fields().get(2);
        assertSame(deep, ((PlutusData.ConstrData) si.fields().get(1)).fields().get(0), "the spending datum kept");
        assertSame(ctx, ScriptContexts.retarget(ctx, A, A), "the identity");
        PlutusData deepCtx = ctx;
        assertDoesNotThrow(() -> ScriptContexts.valuesInLedgerOrder(deepCtx), "the values' order read without walking the payloads");

        // #234 r15 C201: at a checked position, excessive depth takes precedence over the structural diagnostic, and shallow
        // malformed data keeps it.
        PlutusData deepList = new PlutusData.ListData(List.of(nested(100_000, i(0))));
        List<Step> credential = List.of(new Step('f', 0, false), new Step('f', 5, false), new Step('i', 0, false), new Step('f', 0, false));
        List<Step> signatory = List.of(new Step('f', 0, false), new Step('f', 8, false), new Step('i', 0, false));
        List<Step> tokens = List.of(new Step('f', 0, false), new Step('f', 4, false), new Step('v', 0, false));
        for (var c : List.of(java.util.Map.entry(credential, deep), java.util.Map.entry(signatory, deepList), java.util.Map.entry(tokens, deep))) {
            var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(set(base, c.getKey(), c.getValue()), A, B));
            assertTrue(e.getMessage().startsWith("not retargeted: too deep"), c.getKey() + ": " + e.getMessage());
            var shallow = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(set(base, c.getKey(), nested(3, i(0))), A, B));
            assertTrue(shallow.getMessage().startsWith("not retargeted: malformed"), c.getKey() + ": " + shallow.getMessage());
        }
        // The cut is positional, never by identity: the very object of an opaque payload, deep, at a checked position too.
        var shared = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(set(deepCtx, credential, deep), A, B));
        assertTrue(shared.getMessage().startsWith("not retargeted: too deep"), shared.getMessage());
        // A deep opaque payload around which the shape is not V3's is measured whole: refused as too deep, never walked.
        PlutusData badOutput = c(0, c(0, script(OTHER), NONE), map(b(new byte[0]), map(b(new byte[0]), i(5))), c(2, deep));   // 3 fields
        var bad = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(set(base, List.of(new Step('f', 0, false),
                new Step('f', 2, false), new Step('i', 2, false)), badOutput), A, B));
        assertTrue(bad.getMessage().startsWith("not retargeted: too deep"), bad.getMessage());
        // #234 r16 C205: so is one whose enclosing constructor has the right arity but another tag (each wrapper of an opaque
        // position: an output, an input, the TxInfo, the ScriptContext, the spending info and its Some).
        PlutusData wrongTagOutput = c(99, c(0, script(OTHER), NONE), map(b(new byte[0]), map(b(new byte[0]), i(5))), c(2, deep), NONE);
        List<Step> output2 = List.of(new Step('f', 0, false), new Step('f', 2, false), new Step('i', 2, false));
        List<Step> input0 = List.of(new Step('f', 0, false), new Step('f', 0, false), new Step('i', 0, false));
        var wrongTags = new java.util.LinkedHashMap<String, PlutusData>();
        wrongTags.put("an output of tag 99", set(deepCtx, output2, wrongTagOutput));
        PlutusData deepOut = c(0, c(0, script(OTHER), NONE), map(b(new byte[0]), map(b(new byte[0]), i(5))), c(2, deep), NONE);
        assertDoesNotThrow(() -> ScriptContexts.retarget(set(deepCtx, input0, c(0, ref(1), deepOut)), A, B), "an input of tag 0: cut");
        wrongTags.put("an input of tag 7", set(deepCtx, input0, c(7, ref(1), deepOut)));
        wrongTags.put("a TxInfo of tag 3", set(deepCtx, List.of(new Step('f', 0, false)), retag(get(deepCtx, List.of(new Step('f', 0, false))), 3)));
        wrongTags.put("a ScriptContext of tag 5", retag(deepCtx, 5));
        PlutusData spendingDeep = kitchenSink(c(1, ref(1), some(deep)));
        wrongTags.put("a spending info of tag 4", set(spendingDeep, List.of(new Step('f', 2, false)), c(4, ref(1), some(deep))));
        wrongTags.put("a Some of tag 1", set(spendingDeep, List.of(new Step('f', 2, false)), c(1, ref(1), c(1, deep))));
        wrongTags.forEach((what, ctx2) -> {
            var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(ctx2, A, B), what);
            assertTrue(e.getMessage().startsWith("not retargeted: too deep"), what + ": " + e.getMessage());
        });
        // #234 r15 C200: the residual search is iterative.
        assertEquals("" + ".0".repeat(100_000), ScriptContexts.where(deep, A, ""));
        assertTrue(ScriptContexts.mentions(deep, A));
        assertFalse(ScriptContexts.mentions(deep, B));
        // A parameter change's parameters (field 1 of GovernanceAction 0): arbitrary data, residual-checked, so bounded.
        List<Step> params = List.of(new Step('f', 0, false), new Step('f', 13, false), new Step('i', 0, false), new Step('f', 2, false), new Step('f', 1, false));
        assertDoesNotThrow(() -> ScriptContexts.retarget(set(base, params, nested(ScriptContexts.MAX_DEPTH - 20, i(0))), A, B), "within the bound");
        for (PlutusData p : List.of(nested(ScriptContexts.MAX_DEPTH, i(0)), deep)) {
            var e = assertThrows(IllegalArgumentException.class, () -> ScriptContexts.retarget(set(base, params, p), A, B));
            assertTrue(e.getMessage().startsWith("not retargeted: too deep"), e.getMessage());
        }
    }

    /**
     * Codex's r12 cases (#234 r13 C193): a script info of tag -1 (it indexed below the arity table) and of tag -2^31-1 (it
     * overflowed the narrowing), each refused as malformed, never another exception; so too a negative tag at a purpose
     * (a redeemer key), a credential, a certificate and an output datum.
     */
    @Test
    void retarget_negativeTags_areRefusedAsMalformed() {
        PlutusData base = kitchenSink(c(0, b(A)));
        var sc = (PlutusData.ConstrData) base;
        for (BigInteger tag : List.of(BigInteger.valueOf(-1), BigInteger.valueOf(Integer.MIN_VALUE).subtract(BigInteger.ONE))) {
            refused(new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), new PlutusData.ConstrData(tag, List.of(b(A))))),
                    "a script info of tag " + tag);
            refused(set(base, List.of(new Step('f', 0, false), new Step('f', 9, false)), map(new PlutusData.ConstrData(tag, List.of(b(A))), OPQ)),
                    "a redeemer key of tag " + tag);
            refused(set(base, List.of(new Step('f', 0, false), new Step('f', 6, false)), map(new PlutusData.ConstrData(tag, List.of(b(A))), i(0))),
                    "a withdrawal credential of tag " + tag);
            refused(set(base, List.of(new Step('f', 0, false), new Step('f', 5, false)), list(new PlutusData.ConstrData(tag, List.of(script(A), c(1))))),
                    "a certificate of tag " + tag);
        }
    }
}
