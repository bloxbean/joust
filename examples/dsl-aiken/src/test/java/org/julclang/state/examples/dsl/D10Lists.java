package org.julclang.state.examples.dsl;

import java.util.List;

import static org.julclang.state.examples.dsl.D10.Exempt.*;

/**
 * D10's lists (see {@link D10}): the equivalents (exact mutant ids), the exempt kinds and the group mutants. Each entry was
 * found by the traced M1+M2 mutation run and checked by hand against both validators. Generated from that run's outcomes
 * and edited; keep the ids exact (a stale entry fails the run).
 */
final class D10Lists {
    private D10Lists() {}

    static final List<D10.Equivalent> EQUIVALENT = List.of(
            new D10.Equivalent("Counter2 mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Vectors mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Guards mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Branches mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Counter2 spend:Close allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Pledges spend:Distribute allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Vectors spend:Close allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Vault spend:Close allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Escrow spend:Release allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Escrow spend:Refund allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Oracle spend:Close allocated:in+received", "M1",
                    "implied on this arm by its own context.verify (ctx.balance == the input's lovelace, and ctx.received == 0: a destroy is not payable), since the destroy pays exactly balance in total (one pay(_, balance); Pledges.distribute: the shares' parts and the remainder); the emitted check is killed on Probe spend:Split (1 lovelace unallocated), and each verify conjunct alone on Probe",
                    List.of("context.verify: ctx.balance == balance", "context.verify: ctx.received == 0", "Probe spend:Split allocated:in+received")),
            new D10.Equivalent("Vault require \"#pay:spend1.1\"", "M1",
                    "an instance of #pay, masked by payout.paid's positive-amount check, which refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), and here also by the contract's own code (a literal amount or a require); confirmed with both in group pay-Vault-withdraw (ADR-0026 r14: every instance of the kind is a confirmed member of a group killed by a verdict, so rule 3 kills the kind)",
                    List.of("group:pay-Vault-withdraw")),
            new D10.Equivalent("Branches require \"#pay:spend0.1\"", "M1",
                    "an instance of #pay, masked by payout.paid's positive-amount check, which refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), and here also by the contract's own code (a literal amount or a require); confirmed with both in group pay-Branches-1 (ADR-0026 r14: every instance of the kind is a confirmed member of a group killed by a verdict, so rule 3 kills the kind)",
                    List.of("group:pay-Branches-1")),
            new D10.Equivalent("Branches require \"#pay:spend0.2\"", "M1",
                    "an instance of #pay, masked by payout.paid's positive-amount check, which refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), and here also by the contract's own code (a literal amount or a require); confirmed with both in group pay-Branches-2 (ADR-0026 r14: every instance of the kind is a confirmed member of a group killed by a verdict, so rule 3 kills the kind)",
                    List.of("group:pay-Branches-2")),
            new D10.Equivalent("Branches require \"#pay:spend0.3\"", "M1",
                    "an instance of #pay, masked by payout.paid's positive-amount check, which refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), and here also by the contract's own code (a literal amount or a require); confirmed with both in group pay-Branches-3 (ADR-0026 r14: every instance of the kind is a confirmed member of a group killed by a verdict, so rule 3 kills the kind)",
                    List.of("group:pay-Branches-3")),
            new D10.Equivalent("Branches require \"#pay:spend0.5\"", "M1",
                    "an instance of #pay, masked by payout.paid's positive-amount check, which refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), and here also by the contract's own code (a literal amount or a require); confirmed with both in group pay-Branches-5 (ADR-0026 r14: every instance of the kind is a confirmed member of a group killed by a verdict, so rule 3 kills the kind)",
                    List.of("group:pay-Branches-5")),
            new D10.Equivalent("context.forced: builtin.choose_data(x, True, True, True, True, True)", "M1",
                    "the force changes no verdict on any context: it makes the two bound reads run where they are written, before the conjunction; without it a read that fails (only on a bound type no ledger writes, a Finite without its time) is skipped when an earlier conjunct (the signature) is already False, which answers False: a refusal either way, as rule 8's bound edits with no signatory show (both validators refuse); on a ledger the reads cannot fail",
                    List.of("ledger:a ledger validity bound is NegativeInfinity, Finite with its time, or PositiveInfinity", "bound:ak:julc-state-aiken/src/main/aiken/lib/joust/context.ak#verify_refuses_each_broken_part")),
            new D10.Equivalent("instance.is_script_credential: credential_tag(credential) == 1", "M1",
                    "no validator calls the function (instance.is_script_credential): it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    List.of("bound:AikenMutationTest.deadUncalledHelpers_areCalledByNothing")),
            new D10.Equivalent("instance.is_script_address: is_script_credential(address.payment_credential)", "M1",
                    "no validator calls the function (instance.is_script_address): it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    List.of("bound:AikenMutationTest.deadUncalledHelpers_areCalledByNothing")));

    static final List<D10.Exemption> EXEMPT = List.of(
            new D10.Exemption("bytes.byte_at: guard i < 0", "M1", BUILTIN,
                    "without the guard a negative index reaches builtin.index_bytearray, which fails on every index outside [0, length): exactly the inputs the guard refuses (i < 0), so only the trace differs",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/bytes.ak#byte_at_a_negative_index_fails"),
            new D10.Exemption("bytes.byte_at: guard i >= builtin.length_of_bytearray(b)", "M1", BUILTIN,
                    "without the guard an index at or past the end reaches builtin.index_bytearray, which fails on exactly those indices, so only the trace differs",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/bytes.ak#byte_at_past_the_end_fails"),
            new D10.Exemption("context.forced: builtin.choose_data(x, True, True, True, True, True)", "M1", LEDGER,
                    "D10 rule 4 checked: the mutant never accepts what the original refuses. The force matters only when a bound read fails, on a bound type no ledger writes (a Finite without its time, a constructor other than 0, 1 or 2); verify's result is read only positively (the arm's forced conjunct), so without the force the read either fails where the conjunction reaches it or is skipped after an earlier False (no signer): a refusal either way. evaluated on rule 8's raw contexts (the mutation run evaluates every edit for an undecided mutant): the bound edits (Constr 0, 2 and 9 with the time, Constr 9 [], Constr 1 [] with no signatory, Constr 1 [time, extra]) leave the mutant's verdict and traces those of the original on every contract (tr21, m1tr7), so D12 does not need it",
                    "java:org.julclang.state.processor.AikenBuildModesParityTest#aBoundTypeTheLedgerNeverWrites_failsAsJulcsSwitchFails"),
            new D10.Exemption("context.is_finite: guard tag == 0 || tag == 2", "M1", LEDGER,
                    "D10 rule 4 checked: the mutant never accepts what the original refuses. It answers False, where the guard fails, for a bound type of a constructor other than 0, 1 or 2 (no ledger writes one); the Finite tag (1) and its time are read as before. is_finite is read only positively (is_finite(c) && ..., in the four bound predicates), and each predicate only positively (verify's from_ok and to_ok, the after and before conjuncts, all forced and conjoined), so False refuses as the failure does. evaluated on rule 8's raw contexts (the mutation run evaluates every edit for an undecided mutant): Constr 9 [its time] and Constr 9 [] are refused by the mutant too, with a trace where JuLC fails untraced (Vectors SPEND #5: Aiken [Close: ctxOk], JuLC []): only the failure point and trace differ",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/context.ak#is_finite_fails_on_another_tag"),
            new D10.Exemption("bytes.byte_at: guard i >= two_31", "M1", BUILTIN,
                    "without the guard an index at or past 2^31 reaches the next guard and builtin.index_bytearray, which fail on every index at or past the length, and no byte string reaches 2^31 bytes: every index the guard refuses is refused there, so only the trace differs",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/bytes.ak#byte_at_past_the_end_fails"),
            new D10.Exemption("instance.is_key_credential: credential_tag(credential) == 0", "M1", DEAD,
                    "no validator calls the function: it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/instance.ak#credentials_dispatch_on_the_tag"),
            new D10.Exemption("instance.is_script_credential: credential_tag(credential) == 1", "M1", DEAD,
                    "no validator calls the function: it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/instance.ak#credentials_dispatch_on_the_tag"),
            new D10.Exemption("instance.is_script_address: is_script_credential(address.payment_credential)", "M1", DEAD,
                    "no validator calls the function: it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/instance.ak#credentials_dispatch_on_the_tag"),
            new D10.Exemption("instance.has_no_stake_credential: is_none_data(address.stake_credential)", "M1", DEAD,
                    "no validator calls the function: it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/instance.ak#has_no_stake_credential_on_typed_addresses"),
            new D10.Exemption("instance.credential_tag: guard tag == 0 || tag == 1", "M1", DEAD,
                    "no validator calls the function (on M1, credential_tag is called only by the uncalled credential helpers): it is shared with M3, and no M1 or M2 validator, transitions module or called library function names it (AikenMutationTest.deadUncalledHelpers_areCalledByNothing fails once one does), so no group can exist; its dispatch is checked by the library's unit test",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/instance.ak#credential_tag_fails_on_another_constructor"));

    static final List<D10.Group> GROUPS = List.of(
            new D10.Group("pay-Counter2-close", "M1", "Counter2", List.of(
                    "Counter2 require \"#pay:spend2.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): close pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.counter2_payPair_close_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Escrow-release", "M1", "Escrow", List.of(
                    "Escrow require \"#pay:spend0.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): release pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.escrow_payPair_release_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Escrow-refund", "M1", "Escrow", List.of(
                    "Escrow require \"#pay:spend1.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): refund pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.escrow_payPair_refund_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Oracle-close", "M1", "Oracle", List.of(
                    "Oracle require \"#pay:spend1.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): close pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.oracle_payPair_close_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Pledges-3", "M1", "Pledges", List.of(
                    "Pledges require \"#pay:spend3.3\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): distribute under the goal pays the owner the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.pledges_payPair_distributeUnderTheGoal_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Vault-close", "M1", "Vault", List.of(
                    "Vault require \"#pay:spend2.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): close pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.vault_payPair_close_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Vectors-close", "M1", "Vectors", List.of(
                    "Vectors require \"#pay:spend5.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): close pays the balance: a negative balance (the state input holds -5 ADA, a context the ledger refuses and the harness allows): #pay and payout.paid's positive-amount check each refuse it alone, and with both gone the outputs cover the -5 ADA payout (M1RefusalsAikenTest.vectors_payPair_close_aNegativeBalance_isRefused)"),
            new D10.Group("pay-Vault-withdraw", "M1", "Vault", List.of(
                    "Vault require \"#pay:spend1.1\"",
                    "payout.paid: p.lovelace > 0",
                    "Vault require \"amount must be positive\""),
                    "ADR-0026 r14 (#234 V208): withdraw(amount) pays the redeemer's amount, which the require amount > 0 guards: withdraw(-5), its continuing output keeping 5 more, is refused by each of the three alone and accepted with all three gone (M1RefusalsAikenTest.vault_payPair_withdraw_aNegativeAmount_isRefused)"),
            new D10.Group("pay-Branches-1", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.1\"",
                    "payout.paid: p.lovelace > 0",
                    "rewrite:lib/org/julclang/state/examples/dsl/branches/transitions.ak|let j__amount1 = 1000000|let j__amount1 = -1000000"),
                    "ADR-0026 r14 (#234 V208): settle(to, 0) pays a literal 1 ADA: with the transition rewritten to pay -1 ADA (rule 4's transition mutant), settle(ANN, 0) unpaid with 1 ADA kept is refused by #pay alone, by paid's check alone and by the original transition alone, and accepted with all three (M1RefusalsAikenTest.branches_payPair_settle0_aPayoutTheTransitionMakesNegative_isRefused)"),
            new D10.Group("pay-Branches-2", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.2\"",
                    "payout.paid: p.lovelace > 0",
                    "rewrite:lib/org/julclang/state/examples/dsl/branches/transitions.ak|let j__amount3 = 2000000|let j__amount3 = -2000000"),
                    "ADR-0026 r14 (#234 V208): settle(to, 1) pays a literal 2 ADA to `to`: rewritten to -2 ADA, settle(ANN, 1) with only the owner's 1 ADA paid and 1 ADA kept is refused by each member alone and accepted with all three (M1RefusalsAikenTest.branches_payPair_settle1_aPayoutTheTransitionMakesNegative_isRefused)"),
            new D10.Group("pay-Branches-3", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.3\"",
                    "payout.paid: p.lovelace > 0",
                    "rewrite:lib/org/julclang/state/examples/dsl/branches/transitions.ak|let j__amount5 = 1000000|let j__amount5 = -1000000"),
                    "ADR-0026 r14 (#234 V208): settle(to, 1) pays the owner a literal 1 ADA: rewritten to -1 ADA, settle(ANN, 1) with only ANN's 2 ADA paid is refused by each member alone and accepted with all three (M1RefusalsAikenTest.branches_payPair_settle1_theOwnersPayoutMadeNegative_isRefused)"),
            new D10.Group("pay-Branches-5", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.5\"",
                    "payout.paid: p.lovelace > 0",
                    "rewrite:lib/org/julclang/state/examples/dsl/branches/transitions.ak|let j__amount9 = 3000000|let j__amount9 = -3000000"),
                    "ADR-0026 r14 (#234 V208): settle(to, x >= 10) pays the owner a literal 3 ADA: rewritten to -3 ADA, settle(ANN, 10) unpaid with 3 ADA kept is refused by each member alone and accepted with all three (M1RefusalsAikenTest.branches_payPair_settleElse_aPayoutTheTransitionMakesNegative_isRefused)"),
            new D10.Group("pay-Probe-split-1", "M1", "Probe", List.of(
                    "Probe require \"#pay:spend10.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): split's part comes from the redeemer, unguarded: split(-1, 0) is refused by #pay:spend10.1 alone and by paid's check alone, and accepted with both gone (ProbeAikenTest.split_aNegativePart_isRefusedByThePayPair)"),
            new D10.Group("pay-Probe-split-2", "M1", "Probe", List.of(
                    "Probe require \"#pay:spend10.2\"",
                    "payout.paid: p.lovelace > 0"),
                    "ADR-0026 r14 (#234 V208): split's second payout is balance - part - gap: split(balance + 1, 0) pays it -1, refused by #pay:spend10.2 alone and by paid's check alone, and accepted with both gone (ProbeAikenTest.split_aPartOverTheBalance_isRefusedByThePayPair)"),
            new D10.Group("pay-Probe", "M1", "Probe", List.of(
                    "Probe require \"#pay:spend4.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6 rule 3: the pay pair on a path with no Ctx coupling (Probe.take, the amount from the redeemer): take(-1) is accepted with both gone, refused with either one (ProbeAikenTest.aNegativePayout_isRefusedByThePayPair)"),
            new D10.Group("pay-Pledges-1", "M1", "Pledges", List.of(
                    "Pledges require \"#pay:spend3.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6 rule 3 (#234 final pass D42): Pledges.distribute: a share paid a negative part is refused by #pay:spend3.1 alone and by payout.paid's positive-amount check alone (the Aiken mutant's trace, Distribute: paid), and accepted with both gone"),
            new D10.Group("pay-Pledges-2", "M1", "Pledges", List.of(
                    "Pledges require \"#pay:spend3.2\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6 rule 3 (#234 final pass D42): Pledges.distribute: a negative remainder is refused by #pay:spend3.2 alone and by payout.paid's positive-amount check alone (Distribute: paid), and accepted with both gone"),
            new D10.Group("pay-Vectors", "M1", "Vectors", List.of(
                    "Vectors require \"#pay:spend4.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6 rule 3 (#234 final pass D42): Vectors.give(-1), its continuing output keeping the lovelace owed (M1RefusalsAikenTest.vectors_aNegativePayout_isRefused): refused by #pay:spend4.1 alone and by payout.paid's positive-amount check alone, and accepted with both gone"),
            new D10.Group("pay-Branches", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.4\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6 rule 3 (#234 final pass D42): Branches.settle(to, -1), its continuing output keeping the 1 ADA owed (M1RefusalsAikenTest.branches_aNegativePayout_isRefused): refused by #pay:spend0.4 alone and by payout.paid's positive-amount check alone, and accepted with both gone"),
            new D10.Group("bound-after-Vault", "M1", "Vault", List.of(
                    "context.starts_at: is_finite(c)",
                    "context.starts_at_or_after: is_finite(c)"),
                    "after's starts_at_or_after and verify's starts_at read the same lower bound: with both is_finite gone, Constr 0 [t] at the bound is accepted; with either, refused (rule 8, #230 review round 5 D15)"),
            new D10.Group("bound-before-Probe", "M1", "Probe", List.of(
                    "context.ends_at: is_finite(c)",
                    "context.ends_at_or_before: is_finite(c)"),
                    "before's ends_at_or_before and verify's ends_at read the same upper bound: with both is_finite gone, Constr 2 [t] at the bound is accepted; with either, refused (rule 8, #230 review round 5 D15)"));
}
