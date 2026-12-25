package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import org.julclang.core.PlutusData;
import org.julclang.core.cbor.PlutusDataCborEncoder;
import org.julclang.ledger.PolicyId;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 C120, C124: {@link AikenLeg#forOther}'s runtime substitutions, scoped by the redeemer's runtime role: the
 * OutputVerifier's claims' {@code by} and a governor's approvals (policy and own-purpose target, independently), and
 * nothing else that merely looks like them.
 */
class AikenLegForOtherTest {

    static final byte[] A = StateHarness.fill(28, 0xA0), B = StateHarness.fill(28, 0xB0);
    static final byte[] GOV = StateHarness.fill(28, 0x60), NOT_GOV = StateHarness.fill(28, 0x61), WRONG = StateHarness.fill(28, 0x0B);
    static final PlutusData PARAMS = PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(GOV)), PlutusData.integer(7));
    /** The test contexts' own call: a withdrawal (rewarding, the purpose's only call). */
    static final AikenLeg.Selector REWARDING = new AikenLeg.Selector(2, 0, true);
    /** #253 C133: the contract reads its governor at the params' field 0 ({@code authorized params.gov}). */
    static final AikenLeg.Authorizations AUTH = new AikenLeg.Authorizations(List.of(new AikenLeg.ParamsField(REWARDING, 0)), List.of());
    /** A state's {@code authorized guard}: field 1 of a state {@code Constr 0 [instance, guard]} at the own address. */
    static final AikenLeg.Authorizations GUARD = new AikenLeg.Authorizations(List.of(),
            List.of(new AikenLeg.DatumField(REWARDING, 0, 2, -1, 0, 2, 1)));
    /**
     * #253 C139: Keys' {@code Seat.write} ({@code authorized guard}, spend constructor 1): the guard at field 3 of the Seat
     * (constructor 0, four fields) at field 3 of the Keyed_Seat datum (constructor 2, four fields).
     */
    static final AikenLeg.Authorizations KEYS = new AikenLeg.Authorizations(List.of(),
            List.of(new AikenLeg.DatumField(new AikenLeg.Selector(1, 1, false), 2, 4, 3, 0, 4, 3)));

    static PlutusData scriptCred(byte[] h) {
        return PlutusData.constr(1, PlutusData.bytes(h));
    }

    /** {@code Rewarding(Script(h))}: the purpose, and the script info, of a withdrawal by {@code h} (both constructor 2). */
    static PlutusData rewarding(byte[] h) {
        return PlutusData.constr(2, scriptCred(h));
    }

    static byte[] target(byte[] h) {
        return Blake2bUtil.blake2bHash224(PlutusDataCborEncoder.encode(rewarding(h)));
    }

    static PlutusData approval(int tag, byte[] policy, byte[] target, long action, PlutusData... extra) {
        var f = new ArrayList<PlutusData>(List.of(PlutusData.bytes(policy), PlutusData.bytes(target), PlutusData.integer(action)));
        f.addAll(List.of(extra));
        return new PlutusData.ConstrData(tag, f);
    }

    static PlutusData approvals(PlutusData... as) {
        return PlutusData.constr(0, new PlutusData.ListData(List.of(as)));
    }

    /** A withdrawal context of the script {@code own} with {@code redeemers} (purpose to redeemer) and its own redeemer. */
    static PlutusData context(byte[] own, PlutusData ownRedeemer, List<PlutusData.Pair> redeemers) {
        var sc = (PlutusData.ConstrData) ScriptContextTestBuilder.minting(new PolicyId(StateHarness.fill(28, 0x33)))
                .redeemer(PlutusData.integer(0)).buildPlutusData();
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new ArrayList<>(info.fields());
        var all = new ArrayList<PlutusData.Pair>(List.of(new PlutusData.Pair(rewarding(own), ownRedeemer)));
        all.addAll(redeemers);
        f.set(9, new PlutusData.MapData(all));
        return PlutusData.constr(0, new PlutusData.ConstrData(0, f), ownRedeemer, rewarding(own));
    }

    static PlutusData redeemerOf(PlutusData context, byte[] script) {
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
        for (var p : ((PlutusData.MapData) info.fields().get(9)).entries()) if (p.key().equals(rewarding(script))) return p.value();
        throw new AssertionError("no redeemer of " + java.util.HexFormat.of().formatHex(script));
    }

    /** How many of an approval's policy and target differ from {@code policy} and {@code target}. */
    static int wrong(PlutusData approval, byte[] policy, byte[] target) {
        var f = ((PlutusData.ConstrData) approval).fields();
        return (f.get(0).equals(PlutusData.bytes(policy)) ? 0 : 1) + (f.get(1).equals(PlutusData.bytes(target)) ? 0 : 1);
    }

    static PlutusData firstApproval(PlutusData approvals) {
        return ((PlutusData.ListData) ((PlutusData.ConstrData) approvals).fields().get(0)).items().get(0);
    }

    /**
     * C120: JscV2M3cFourWayTest's approval mutant with another policy and the honest target (K46) keeps exactly one wrong
     * component on both scripts' contexts: the target follows the own purpose whatever the policy.
     */
    @Test
    void aWrongPolicyApproval_keepsExactlyOneWrongComponent_onBothBackends() {
        PlutusData julc = context(A, PlutusData.integer(0), List.of(new PlutusData.Pair(rewarding(GOV),
                approvals(approval(0, WRONG, target(A), 1002)))));
        PlutusData aiken = AikenLeg.forOther(julc, A, B, PARAMS, AUTH);
        PlutusData j = firstApproval(redeemerOf(julc, GOV)), a = firstApproval(redeemerOf(aiken, GOV));
        assertEquals(1, wrong(j, A, target(A)), "JuLC's context: only the policy is wrong");
        assertEquals(1, wrong(a, B, target(B)), "Aiken's context: only the policy is wrong");
        assertEquals(approval(0, WRONG, target(B), 1002), a);
        // The honest approval: both renamed; another purpose's target (not the script's) and another policy stay.
        PlutusData honest = context(A, PlutusData.integer(0), List.of(new PlutusData.Pair(rewarding(GOV),
                approvals(approval(0, A, target(A), 1002), approval(0, A, target(NOT_GOV), 1002)))));
        var items = ((PlutusData.ListData) ((PlutusData.ConstrData) redeemerOf(AikenLeg.forOther(honest, A, B, PARAMS, AUTH), GOV)).fields().get(0)).items();
        assertEquals(approval(0, B, target(B), 1002), items.get(0));
        assertEquals(approval(0, B, target(NOT_GOV), 1002), items.get(1));
    }

    /** C124: a governor's approval read lazily (another constructor, an extra field) is renamed at its read positions only. */
    @Test
    void aGovernorsApproval_withAnotherConstructorAndAnExtraField_isRenamedAtItsReadPositions() {
        PlutusData julc = context(A, PlutusData.integer(0), List.of(new PlutusData.Pair(rewarding(GOV),
                new PlutusData.ConstrData(3, List.of(new PlutusData.ListData(List.of(approval(5, A, target(A), 1002, PlutusData.integer(9)))),
                        PlutusData.bytes(A))))));
        PlutusData moved = redeemerOf(AikenLeg.forOther(julc, A, B, PARAMS, AUTH), GOV);
        assertEquals(new PlutusData.ConstrData(3, List.of(new PlutusData.ListData(List.of(approval(5, B, target(B), 1002, PlutusData.integer(9)))),
                PlutusData.bytes(A))), moved, "policy and target renamed; the constructor, the action, the extra fields kept");
    }

    /** C124: look-alikes stay: an Approvals-shaped redeemer of a script the contract does not read, and the own redeemer. */
    @Test
    void approvalsShapedRedeemers_ofNoGovernor_stay() {
        PlutusData lookalike = approvals(approval(0, A, target(A), 1002));
        PlutusData julc = context(A, lookalike, List.of(new PlutusData.Pair(rewarding(NOT_GOV), lookalike)));
        PlutusData aiken = AikenLeg.forOther(julc, A, B, PARAMS, AUTH);
        assertEquals(lookalike, redeemerOf(aiken, NOT_GOV), "a script not in the params or a datum is no governor");
        assertEquals(lookalike, ((PlutusData.ConstrData) aiken).fields().get(1), "the own redeemer is no governor's");
        assertEquals(lookalike, redeemerOf(aiken, B), "the own redeemer in the map, under the renamed purpose");
        // #253 C133: a script credential of NOT_GOV in an unrelated datum (a reference input's, an input's at another
        // address, an input's at the own address of another shape) is no governor; only a declared position is.
        PlutusData opaque = PlutusData.constr(0, PlutusData.bytes(new byte[29]), scriptCred(NOT_GOV));
        PlutusData opaqueOtherShape = PlutusData.constr(0, scriptCred(NOT_GOV), PlutusData.integer(1), PlutusData.integer(2));
        PlutusData unrelated = withInputs(julc, List.of(stateInput(A, opaqueOtherShape), stateInput(WRONG, opaque)), List.of(stateInput(A, opaque)));
        for (var auth : List.of(AUTH, GUARD)) {
            assertEquals(lookalike, redeemerOf(AikenLeg.forOther(unrelated, A, B, PARAMS, auth), NOT_GOV),
                    "an unrelated datum's script credential is no governor (" + auth + ")");
        }
        assertEquals(approvals(approval(0, B, target(B), 1002)), redeemerOf(AikenLeg.forOther(
                withInputs(julc, List.of(stateInput(A, opaque)), List.of()), A, B, PARAMS, GUARD), NOT_GOV),
                "the same datum spent at the own address, as the declared owned object's guard, is the governor");
    }

    /**
     * #253 C133: the declarations resolve to positions: {@code params.gov} to the params' field, an owned type's bare field
     * to that field in every validator datum carrying the type (here Keys' keyed Seat, at field 3 of Keyed_Seat).
     */
    @Test
    void authorizations_resolveFromTheDescriptionsDeclarations() throws Exception {
        String pkg = "org.julclang.state.examples.dsl.";
        String json = """
            {"x-joust": {"params": {"$ref": "#/definitions/P.Config"}, "state": {"$ref": "#/definitions/P.State"},
              "purposes": [{"redeemer": {"purpose": "withdraw", "index": 0}, "policies": {"authorizedBy": ["params.gov"]}}],
              "actions": [{"redeemer": {"purpose": "spend", "index": 1}, "owned": "P.Seat", "policies": {"authorizedBy": ["guard"]}},
                {"redeemer": {"purpose": "spend", "index": 4}, "owned": "P.Seat", "policies": {"authorizedBy": []}}]},
             "definitions": {
              "P.Config": {"anyOf": [{"index": 0, "fields": [{"title": "pool"}, {"title": "gov"}]}]},
              "P.State": {"anyOf": [{"index": 0, "fields": [{"title": "n"}]}]},
              "P.Seat": {"anyOf": [{"index": 0, "fields": [{"title": "holder"}, {"title": "code"}, {"title": "note"}, {"title": "guard"}]}]},
              "P.Keyed_Seat": {"anyOf": [{"index": 2, "fields": [{"title": "instance"}, {"title": "next"}, {"title": "linkedAt"},
                {"title": "value", "$ref": "#/definitions/P.Seat"}]}]}}}
            """;
        var auth = AikenLeg.authorizations(new com.fasterxml.jackson.databind.ObjectMapper().readTree(json), pkg + "P");
        assertEquals(List.of(new AikenLeg.ParamsField(new AikenLeg.Selector(2, 0, true), 1)), auth.params());
        // #253 C139: the guard belongs to the spend constructor 1 (Write) only, of a Seat (constructor 0, four fields).
        assertEquals(List.of(new AikenLeg.DatumField(new AikenLeg.Selector(1, 1, false), 2, 4, 3, 0, 4, 3)), auth.datumFields());
    }

    @Test
    void aLoneSpendOrMint_isNeverItsPurposesOnlyCall() throws Exception {
        // #253 V613: one described spend (or mint) is not the handler's only arm (moves, intents, keyed arms, burns run there
        // too), so its selector keeps its constructor; a lone rewarding, certifying, voting or proposing call is `only`.
        String pkg = "org.julclang.state.examples.dsl.";
        String json = """
            {"x-joust": {"params": {"$ref": "#/definitions/P.Config"}, "state": {"$ref": "#/definitions/P.State"},
              "purposes": [{"redeemer": {"purpose": "publish", "index": 0}, "policies": {"authorizedBy": ["params.gov"]}}],
              "actions": [{"redeemer": {"purpose": "spend", "index": 1}, "policies": {"authorizedBy": ["params.gov"]}}],
              "creations": [{"redeemer": {"purpose": "mint", "index": 0}, "policies": {"authorizedBy": ["params.gov"]}}]},
             "definitions": {
              "P.Config": {"anyOf": [{"index": 0, "fields": [{"title": "pool"}, {"title": "gov"}]}]},
              "P.State": {"anyOf": [{"index": 0, "fields": [{"title": "n"}]}]}}}
            """;
        var auth = AikenLeg.authorizations(new com.fasterxml.jackson.databind.ObjectMapper().readTree(json), pkg + "P");
        assertEquals(List.of(new AikenLeg.ParamsField(new AikenLeg.Selector(1, 1, false), 1),
                new AikenLeg.ParamsField(new AikenLeg.Selector(3, 0, true), 1),
                new AikenLeg.ParamsField(new AikenLeg.Selector(0, 0, false), 1)), auth.params());
        assertFalse(new AikenLeg.Selector(1, 1, false).selects(1, PlutusData.constr(7)), "another spend arm's redeemer");
    }

    /**
     * #253 C139 (Codex's case): Keys' Seat authorizes {@code write} by its guard, {@code free} by the holder's signature. A
     * withdrawal under the guard is a governor's approval only when the spent Seat's redeemer is Write; with Free, or with
     * the Seat's record of another constructor (99) or arity, the same withdrawal is no governor's and stays.
     */
    @Test
    void anOwnedGuard_governsOnlyTheCallItAuthorizes_onAWellFormedRecord() {
        PlutusData seat = PlutusData.constr(0, PlutusData.bytes(new byte[]{1}), PlutusData.bytes(new byte[]{2}), PlutusData.bytes(new byte[0]),
                scriptCred(NOT_GOV));
        PlutusData write = PlutusData.constr(1, PlutusData.bytes(new byte[]{7}), new PlutusData.ListData(List.of()));
        PlutusData free = PlutusData.constr(4, PlutusData.integer(0));
        PlutusData approved = approvals(approval(0, A, StateHarness.fill(28, 0x77), 1));
        java.util.function.BiFunction<PlutusData, PlutusData, PlutusData> spending = (redeemer, record) -> {
            PlutusData keyed = PlutusData.constr(2, PlutusData.bytes(new byte[32]), PlutusData.bytes(new byte[0]), PlutusData.integer(0), record);
            PlutusData in = stateInput(A, keyed);
            PlutusData ref = ((PlutusData.ConstrData) in).fields().get(0);
            var sc = (PlutusData.ConstrData) context(A, PlutusData.integer(0), List.of());
            var f = new ArrayList<>(((PlutusData.ConstrData) sc.fields().get(0)).fields());
            f.set(0, new PlutusData.ListData(List.of(in)));
            f.set(9, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.constr(1, ref), redeemer),
                    new PlutusData.Pair(rewarding(NOT_GOV), approved))));
            return PlutusData.constr(0, new PlutusData.ConstrData(0, f), redeemer, PlutusData.constr(1, ref, PlutusData.constr(1)));
        };
        PlutusData renamed = approvals(approval(0, B, StateHarness.fill(28, 0x77), 1));
        assertEquals(renamed, redeemerOf(AikenLeg.forOther(spending.apply(write, seat), A, B, null, KEYS), NOT_GOV), "Write: the guard's approval");
        assertEquals(approved, redeemerOf(AikenLeg.forOther(spending.apply(free, seat), A, B, null, KEYS), NOT_GOV), "Free: no governor");
        var fs = ((PlutusData.ConstrData) seat).fields();
        for (PlutusData malformed : List.of(new PlutusData.ConstrData(99, fs), new PlutusData.ConstrData(0, fs.subList(0, 3)),
                PlutusData.constr(0, fs.get(0), fs.get(1), fs.get(2), fs.get(3), PlutusData.integer(5)))) {
            assertEquals(approved, redeemerOf(AikenLeg.forOther(spending.apply(write, malformed), A, B, null, KEYS), NOT_GOV),
                    "Write on a malformed Seat " + malformed + ": no governor");
        }
    }

    /** {@code context} with {@code inputs} and {@code refs} as its inputs and reference inputs. */
    static PlutusData withInputs(PlutusData context, List<PlutusData> inputs, List<PlutusData> refs) {
        var sc = (PlutusData.ConstrData) context;
        var f = new ArrayList<>(((PlutusData.ConstrData) sc.fields().get(0)).fields());
        f.set(0, new PlutusData.ListData(inputs));
        f.set(1, new PlutusData.ListData(refs));
        return PlutusData.constr(0, new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2));
    }

    /** C124: only the OutputVerifier's claims' {@code by} is renamed: a memo, another field or another script's data stays. */
    @Test
    void rewardRefs_areRenamedOnlyAsTheOutputVerifiersClaimsBy() {
        PlutusData ref = AikenLeg.rewardRef(A), other = PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0));
        PlutusData value = new PlutusData.MapData(List.of());
        PlutusData claims = PlutusData.constr(0,
                new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.integer(1), ref))),
                new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.integer(2), other, value, ref),
                        PlutusData.constr(0, PlutusData.integer(3), ref, value, PlutusData.bytes(new byte[0])))));
        PlutusData memo = PlutusData.constr(0, ref);
        PlutusData julc = context(A, memo, List.of(new PlutusData.Pair(rewarding(AikenLeg.OUTPUT_VERIFIER), claims),
                new PlutusData.Pair(rewarding(NOT_GOV), memo)));
        PlutusData aiken = AikenLeg.forOther(julc, A, B, PARAMS, AUTH);
        PlutusData to = AikenLeg.rewardRef(B);
        assertEquals(PlutusData.constr(0,
                new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.integer(1), to))),
                new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.integer(2), other, value, ref),
                        PlutusData.constr(0, PlutusData.integer(3), to, value, PlutusData.bytes(new byte[0]))))),
                redeemerOf(aiken, AikenLeg.OUTPUT_VERIFIER), "each claim's by renamed; a deposit's memo that looks like a reward ref kept");
        assertEquals(memo, redeemerOf(aiken, NOT_GOV), "another script's redeemer holding a reward ref");
        assertEquals(memo, ((PlutusData.ConstrData) aiken).fields().get(1), "the own redeemer holding a reward ref");
    }

    /** A governor read from a spent datum (an owned object's {@code authorized guard}), not the params. */
    @Test
    void aGovernorInASpentDatum_isAGovernor() {
        PlutusData julc = context(A, PlutusData.integer(0), List.of(new PlutusData.Pair(rewarding(NOT_GOV),
                approvals(approval(0, A, target(A), 1)))));
        var sc = (PlutusData.ConstrData) julc;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new ArrayList<>(info.fields());
        PlutusData address = PlutusData.constr(0, scriptCred(A), PlutusData.constr(1));
        PlutusData txOut = PlutusData.constr(0, address, new PlutusData.MapData(List.of()),
                PlutusData.constr(2, PlutusData.constr(0, PlutusData.bytes(new byte[29]), scriptCred(NOT_GOV))), PlutusData.constr(1));
        f.set(0, new PlutusData.ListData(List.of(PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0)), txOut))));
        PlutusData withDatum = PlutusData.constr(0, new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2));
        assertEquals(approvals(approval(0, B, target(B), 1)), redeemerOf(AikenLeg.forOther(withDatum, A, B, null, GUARD), NOT_GOV));
        assertEquals(approvals(approval(0, A, target(A), 1)), redeemerOf(AikenLeg.forOther(julc, A, B, null, GUARD), NOT_GOV),
                "without the datum (and no params) it is no governor");
        assertEquals(approvals(approval(0, A, target(A), 1)), redeemerOf(AikenLeg.forOther(withDatum, A, B, null, AikenLeg.Authorizations.NONE), NOT_GOV),
                "#253 C133: a contract that declares no datum authorization reads no governor from the datum");
    }

    static PlutusData stateInput(byte[] script, PlutusData state) {
        PlutusData address = PlutusData.constr(0, scriptCred(script), PlutusData.constr(1));
        PlutusData out = PlutusData.constr(0, address, new PlutusData.MapData(List.of()), PlutusData.constr(2, state), PlutusData.constr(1));
        return PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(new byte[32]), PlutusData.integer(0)), out);
    }

    /**
     * #253 r1: a migrating contract's successor pin (its state's {@code migrates to} field) naming the script is renamed in
     * the states at that contract's address only; another field, another value or another address with the same shape stays.
     */
    @Test
    void successorPins_areRenamedOnlyInTheMigratingContractsStates() {
        byte[] v1 = StateHarness.fill(28, 0x71), elsewhere = StateHarness.fill(28, 0x72);
        PlutusData pinned = PlutusData.constr(0, PlutusData.bytes(GOV), PlutusData.bytes(A), PlutusData.integer(41));
        PlutusData other = PlutusData.constr(0, PlutusData.bytes(A), PlutusData.bytes(NOT_GOV), PlutusData.integer(41));
        var inputs = new PlutusData.ListData(List.of(stateInput(v1, pinned), stateInput(v1, other), stateInput(elsewhere, pinned)));
        List<PlutusData> julc = new ArrayList<>(List.of(inputs, new PlutusData.ListData(List.of()), new PlutusData.ListData(List.of())));
        List<PlutusData> moved = new ArrayList<>(julc);
        AikenLeg.successorPins(julc, moved, A, B, java.util.Map.of(java.util.HexFormat.of().formatHex(v1), 1));
        var items = ((PlutusData.ListData) moved.get(0)).items();
        assertEquals(stateInput(v1, PlutusData.constr(0, PlutusData.bytes(GOV), PlutusData.bytes(B), PlutusData.integer(41))), items.get(0));
        assertEquals(stateInput(v1, other), items.get(1), "the pin names another script; the admin field holding A is no pin");
        assertEquals(stateInput(elsewhere, pinned), items.get(2), "not the migrating contract's address");
    }

    @Test
    void eachBudgetFigure_isItsOwnMaximum() {
        assertArrayEquals(new long[]{5, 9, 7, 8}, AikenLeg.eachMax(new long[]{5, 1, 7, 2}, new long[]{4, 9, 3, 8}));
    }

    /**
     * #253 V602: the native pass's value malformations are order-relative, so each is the same malformation for any hash.
     * With the policy below 0xAB (Fable's StakedVault, JuLC 0x8f…) and above it (its Aiken build, 0xc3…; Desk the other way
     * round), a fixed 28-byte key of 0xAB would be in ledger order for one script and out of it for the other; each edit
     * here is out of order (or in order) for both.
     */
    @Test
    void theValueMalformations_areTheSameForAnyHash() {
        for (int lead : new int[]{0x8F, 0xC3, 0x01, 0xFE}) {
            byte[] policy = StateHarness.fill(28, lead);
            var edits = AikenLeg.valueEdits(spending(policy), policy);
            assertEquals(List.of("value: the lovelace key raised above every policy", "value: the lovelace key lowered below every policy",
                    "value: the own policy's entry duplicated"), new ArrayList<>(edits.keySet()), "policy 0x" + Integer.toHexString(lead));
            var orders = new ArrayList<Boolean>();
            for (var e : edits.values()) orders.add(org.julclang.state.testkit.ScriptContexts.inLedgerOrder(ownValue(e)));
            assertEquals(List.of(false, true, false), orders, "out of order, in order, out of order (policy 0x" + Integer.toHexString(lead) + ")");
        }
    }

    /** A spend of {@code (0x7a…, 1)} at {@code policy}'s script address, holding 2 ADA and one token of {@code policy}. */
    private static PlutusData spending(byte[] policy) {
        PlutusData ref = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x7A)), PlutusData.integer(1));
        PlutusData value = new PlutusData.MapData(List.of(
                new PlutusData.Pair(PlutusData.bytes(new byte[0]), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2_000_000))))),
                new PlutusData.Pair(PlutusData.bytes(policy), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1)))))));
        PlutusData out = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(policy)), PlutusData.constr(1)), value,
                PlutusData.constr(0), PlutusData.constr(1));
        List<PlutusData> info = new ArrayList<>();
        info.add(new PlutusData.ListData(List.of(PlutusData.constr(0, ref, out))));
        for (int i = 1; i < 16; i++) info.add(new PlutusData.ListData(List.of()));
        return PlutusData.constr(0, new PlutusData.ConstrData(0, info), PlutusData.integer(0), PlutusData.constr(1, ref, PlutusData.constr(1)));
    }

    private static PlutusData.MapData ownValue(PlutusData context) {
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
        var in = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(0)).items().get(0);
        return (PlutusData.MapData) ((PlutusData.ConstrData) in.fields().get(1)).fields().get(1);
    }
}
