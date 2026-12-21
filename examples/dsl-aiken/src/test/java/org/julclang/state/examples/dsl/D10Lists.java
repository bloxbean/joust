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
            // m2b (5d81ce05, #238 review r8): create's datum and datumFits are JuLC's one local datumOk, so the Aiken build has
            // one site for both (AikenMutationTest's datum&&datumFits), killed by the datum scenarios; the M1 equivalents for
            // datumFits alone (Counter2, Vectors, Guards, Branches: a fixed-size initial datum) have no mutant here and are
            // not listed (as on m2c, 2296c019).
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
            new D10.Equivalent("Counter2 require \"#pay:spend2.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Pledges require \"#pay:spend3.3\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Vectors require \"#pay:spend5.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Vault require \"#pay:spend1.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Vault require \"#pay:spend2.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Escrow require \"#pay:spend0.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Escrow require \"#pay:spend1.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Oracle require \"#pay:spend1.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Branches require \"#pay:spend0.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Branches require \"#pay:spend0.2\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Branches require \"#pay:spend0.3\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Branches require \"#pay:spend0.5\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Probe require \"#pay:spend10.1\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
            new D10.Equivalent("Probe require \"#pay:spend10.2\"", "M1",
                    "an instance of #pay, a DEAD kind (masked on every contract by the support library's payout.paid, which refuses every payout that is not positive, as the JuLC validator's payoutsTagged does; its groups confirmed member by member, pay-Probe on the test-only probe without a contract-code mask): here the contract's arithmetic and the Ctx balance check also mask a negative payout",
                    List.of("group:pay-Probe")),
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
            new D10.Exemption("#pay", "M1", DEAD,
                    "masked on every contract by construction of the generator and the support library (#234 final pass D53): every amount a #pay check guards becomes a payout the validator checks with payout.paid, which refuses a payout of zero or less (as the JuLC validator's payoutsTagged does), or, on an arm whose effects the settle checks (Wards.tip, M2), with the settle; no verdict can tell the check from its mask, and each group pairing an instance with its mask (pay-Probe on the test-only probe, where no contract code masks it, pay-Pledges-1/2, pay-Vectors, pay-Branches, pay-Wards-tip) is killed by a verdict with every member confirmed",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/payout.ak#paid_refuses_each_broken_part"),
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
