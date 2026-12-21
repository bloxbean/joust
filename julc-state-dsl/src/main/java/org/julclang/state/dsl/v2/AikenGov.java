package org.julclang.state.dsl.v2;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M3 (ADR-0026, the M3 interface note): the purposes' ledger types ({@link Gov}, JuLC's {@code org.julclang.ledger}
 * records) as Aiken declares them. Same constructors in the same tag order and the same fields in the same order (I1:
 * the processor's wire check compares them). In the generated transitions every type and constructor is written
 * qualified by its module ({@code j__ledger.RegStaking}, {@code governance.Yes}), so no name of the contract's own can meet
 * one; the binding names the types unqualified, with their modules in {@code typeModules}.
 * <p>
 * A certificate ({@code TxCert}, {@code Delegatee}, {@code DRep}) is JOUST's own declaration, the processor's
 * {@code joust/ledger} (review F19 on #226): JuLC's names, and {@code RegStaking.deposit} and {@code UnRegStaking.refund}
 * as {@code Option<Int>}, as JuLC holds them. The stdlib's {@code Certificate} types those two fields {@code Never}, while
 * the ledger passes {@code Some(deposit)} and {@code Some(refund)} from protocol version 10 on: decoding with it would
 * refuse certificates JuLC accepts. A proposal ({@code ProposalProcedure}, {@code GovernanceAction}) is JOUST's as well
 * (review C3 on #243): the stdlib's shape, a {@code ParameterChange}'s parameters {@code Data} (JuLC's opaque PlutusData,
 * where the stdlib's {@code ProtocolParametersUpdate} would walk it). The other governance types are the stdlib's
 * ({@code cardano/governance});
 * {@code Rational} is opaque there, and its fields are read through {@code numerator}/{@code denominator}, which return
 * them as they are.
 */
final class AikenGov {
    private AikenGov() {}

    /** A constructor: its Aiken name, whether its one field is positional ({@code Registered(c)}), the Aiken field of each JuLC field. */
    record Ctor(String aiken, boolean positional, Map<String, String> fields) {}

    /** The Aiken type (unqualified) and its module, of each ledger type. */
    static final Map<String, String[]> TYPES = new LinkedHashMap<>();
    /** The constructors of each sealed ledger type, by JuLC name. */
    static final Map<String, Map<String, Ctor>> CTORS = new LinkedHashMap<>();
    /** The fields of each ledger record, JuLC name to Aiken name ({@code Rational}'s are read through its accessors). */
    static final Map<String, Map<String, String>> RECORD_FIELDS = new LinkedHashMap<>();

    private static void type(String gov, String aiken, String module) {
        TYPES.put(gov, new String[]{aiken, module});
    }

    private static void ctor(String type, String jsc, String aiken, String... fields) {
        var m = new LinkedHashMap<String, String>();
        for (int i = 0; i < fields.length; i += 2) m.put(fields[i], fields[i + 1]);
        CTORS.computeIfAbsent(type, k -> new LinkedHashMap<>()).put(jsc, new Ctor(aiken, false, m));
    }

    private static void positional(String type, String jsc, String aiken, String field) {
        CTORS.computeIfAbsent(type, k -> new LinkedHashMap<>()).put(jsc, new Ctor(aiken, true, Map.of(field, "")));
    }

    private static void record(String type, String... fields) {
        var m = new LinkedHashMap<String, String>();
        for (int i = 0; i < fields.length; i += 2) m.put(fields[i], fields[i + 1]);
        RECORD_FIELDS.put(type, m);
    }

    static {
        String cert = "joust/ledger", gov = "cardano/governance";
        type("TxCert", "TxCert", cert);
        type("Delegatee", "Delegatee", cert);
        type("DRep", "DRep", cert);
        type("Voter", "Voter", gov);
        type("Vote", "Vote", gov);
        type("GovernanceActionId", "GovernanceActionId", gov);
        // Review C3 on #243: a proposal and its action are JOUST's (joust/ledger), the stdlib's shape with a ParameterChange's
        // parameters as Data, as JuLC holds them (opaque PlutusData), so no decode walks them.
        type("ProposalProcedure", "ProposalProcedure", cert);
        type("GovernanceAction", "GovernanceAction", cert);
        type("ProtocolVersion", "ProtocolVersion", gov);
        type("Constitution", "Constitution", gov);
        type("Rational", "Rational", "aiken/math/rational");

        // joust/ledger: JuLC's constructors and fields, the fields snake-cased (ledger.ak).
        ctor("TxCert", "RegStaking", "RegStaking", "credential", "credential", "deposit", "deposit");
        ctor("TxCert", "UnRegStaking", "UnRegStaking", "credential", "credential", "refund", "refund");
        ctor("TxCert", "DelegStaking", "DelegStaking", "credential", "credential", "delegatee", "delegatee");
        ctor("TxCert", "RegDeleg", "RegDeleg", "credential", "credential", "delegatee", "delegatee", "deposit", "deposit");
        ctor("TxCert", "RegDRep", "RegDRep", "credential", "credential", "deposit", "deposit");
        ctor("TxCert", "UpdateDRep", "UpdateDRep", "credential", "credential");
        ctor("TxCert", "UnRegDRep", "UnRegDRep", "credential", "credential", "refund", "refund");
        ctor("TxCert", "PoolRegister", "PoolRegister", "poolId", "pool_id", "poolVfr", "pool_vfr");
        ctor("TxCert", "PoolRetire", "PoolRetire", "pubKeyHash", "pub_key_hash", "epoch", "epoch");
        ctor("TxCert", "AuthHotCommittee", "AuthHotCommittee", "cold", "cold", "hot", "hot");
        ctor("TxCert", "ResignColdCommittee", "ResignColdCommittee", "cold", "cold");
        ctor("Delegatee", "Stake", "Stake", "poolId", "pool_id");
        ctor("Delegatee", "Vote", "Vote", "dRep", "d_rep");
        ctor("Delegatee", "StakeVote", "StakeVote", "poolId", "pool_id", "dRep", "d_rep");
        ctor("DRep", "DRepCredential", "DRepCredential", "credential", "credential");
        ctor("DRep", "AlwaysAbstain", "AlwaysAbstain");
        ctor("DRep", "AlwaysNoConfidence", "AlwaysNoConfidence");
        positional("Voter", "CommitteeVoter", "ConstitutionalCommitteeMember", "credential");
        positional("Voter", "DRepVoter", "DelegateRepresentative", "credential");
        positional("Voter", "StakePoolVoter", "StakePool", "pubKeyHash");
        ctor("Vote", "VoteNo", "No");
        ctor("Vote", "VoteYes", "Yes");
        ctor("Vote", "Abstain", "Abstain");
        ctor("GovernanceAction", "ParameterChange", "ProtocolParameters", "id", "ancestor", "parameters", "new_parameters",
                "constitutionScript", "guardrails");
        ctor("GovernanceAction", "HardForkInitiation", "HardFork", "id", "ancestor", "protocolVersion", "new_version");
        ctor("GovernanceAction", "TreasuryWithdrawals", "TreasuryWithdrawal", "withdrawals", "beneficiaries", "constitutionScript", "guardrails");
        ctor("GovernanceAction", "NoConfidence", "NoConfidence", "id", "ancestor");
        ctor("GovernanceAction", "UpdateCommittee", "ConstitutionalCommittee", "id", "ancestor", "removedMembers", "evicted_members",
                "addedMembers", "added_members", "newQuorum", "quorum");
        ctor("GovernanceAction", "NewConstitution", "NewConstitution", "id", "ancestor", "constitution", "constitution");
        ctor("GovernanceAction", "InfoAction", "NicePoll");

        record("GovernanceActionId", "txId", "transaction", "govActionIx", "proposal_procedure");
        record("ProposalProcedure", "deposit", "deposit", "returnAddress", "return_address", "governanceAction", "governance_action");
        record("ProtocolVersion", "major", "major", "minor", "minor");
        record("Rational", "numerator", "numerator", "denominator", "denominator");
        record("Constitution", "script", "guardrails");

        // The table covers Gov's exactly: every type, constructor (in tag order) and field (in order).
        for (var e : Gov.SUMS.entrySet()) {
            var cs = CTORS.get(e.getKey());
            if (cs == null || !List.copyOf(cs.keySet()).equals(Gov.ctorNames(e.getKey()))) throw new IllegalStateException("AikenGov: " + e.getKey());
            for (Gov.Ctor c : e.getValue()) {
                if (!List.copyOf(cs.get(c.name()).fields().keySet()).equals(c.fields().stream().map(Gov.Field::name).toList())) {
                    throw new IllegalStateException("AikenGov: " + c.javaClass());
                }
            }
        }
        for (var e : Gov.RECORDS.entrySet()) {
            var fs = RECORD_FIELDS.get(e.getKey());
            if (fs == null || !List.copyOf(fs.keySet()).equals(e.getValue().fields().stream().map(Gov.Field::name).toList())) {
                throw new IllegalStateException("AikenGov: " + e.getKey());
            }
        }
    }

    /** Whether the emitter has a declaration for the ledger type {@code gov} (the gate's allow-list, review C7 on #243). */
    static boolean supported(String gov) {
        return TYPES.containsKey(gov);
    }

    /** The unqualified Aiken name of a ledger type ({@code TxCert}, {@code ProposalProcedure}); {@code Data} for a PlutusData field. */
    static String name(String gov) {
        if (gov.equals("Data")) return "Data";
        return TYPES.get(gov)[0];
    }

    /** The module of a ledger type. */
    static String module(String gov) {
        return TYPES.get(gov)[1];
    }

    /** The alias a ledger type's module is called by in the transitions ({@link AikenStd#MODULES}). */
    static String alias(String gov) {
        return switch (module(gov)) {
            case "joust/ledger" -> "j__ledger";
            case "cardano/governance" -> "governance";
            default -> "j__rat";
        };
    }

    /** The modules of the unqualified Aiken names (for the binding's {@code typeModules}). */
    static Map<String, String> typeModules() {
        var out = new LinkedHashMap<String, String>();
        TYPES.values().forEach(t -> out.put(t[0], t[1]));
        return out;
    }
}
