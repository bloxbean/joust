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
                    List.of("context.verify: signed_by(self, ctx.caller)", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Vectors mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed_by(self, ctx.caller)", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Guards mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed_by(self, ctx.caller)", "Probe mint:CreateInstance datumFits")),
            new D10.Equivalent("Branches mint:CreateInstance datumFits", "M1",
                    "the init takes no argument: its state is fixed but for the caller, a required signer (28 bytes on a ledger), so the initial datum is under 50 bytes, far under the limit; datumFits is killed where the size depends on the call (Pledges, Vault, Escrow, Oracle and Probe inits)",
                    List.of("context.verify: signed_by(self, ctx.caller)", "Probe mint:CreateInstance datumFits")),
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
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Counter2")),
            new D10.Equivalent("Pledges require \"#pay:spend3.3\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Pledges")),
            new D10.Equivalent("Vectors require \"#pay:spend5.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Vectors")),
            new D10.Equivalent("Vault require \"#pay:spend1.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Vault")),
            new D10.Equivalent("Vault require \"#pay:spend2.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Vault")),
            new D10.Equivalent("Escrow require \"#pay:spend0.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Escrow")),
            new D10.Equivalent("Escrow require \"#pay:spend1.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Escrow")),
            new D10.Equivalent("Oracle require \"#pay:spend1.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Oracle")),
            new D10.Equivalent("Branches require \"#pay:spend0.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Branches")),
            new D10.Equivalent("Branches require \"#pay:spend0.2\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Branches")),
            new D10.Equivalent("Branches require \"#pay:spend0.3\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Branches")),
            new D10.Equivalent("Branches require \"#pay:spend0.5\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Branches")),
            new D10.Equivalent("Probe require \"#pay:spend4.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Probe")),
            new D10.Equivalent("Probe require \"#pay:spend9.1\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Probe")),
            new D10.Equivalent("Probe require \"#pay:spend9.2\"", "M1",
                    "a generated #pay check refuses a negative amount (0 is skipped); the settle's or arm's payout.paid refuses every payout that is not positive (as the JuLC validator's payoutsTagged does), so whatever #pay refuses, paid refuses too; paid's check is killed by its unit test and, with every #pay, by a verdict (group pay-M1)",
                    List.of("payout.paid: p.lovelace > 0", "group:pay-Probe")));

    static final List<D10.Exemption> EXEMPT = List.of(
            new D10.Exemption("bytes.byte_at: guard i < 0", "M1", BUILTIN,
                    "without the guard a negative index reaches builtin.index_bytearray, which fails on every index outside [0, length): exactly the inputs the guard refuses (i < 0), so only the trace differs",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/bytes.ak#byte_at_a_negative_index_fails"),
            new D10.Exemption("bytes.byte_at: guard i >= builtin.length_of_bytearray(b)", "M1", BUILTIN,
                    "without the guard an index at or past the end reaches builtin.index_bytearray, which fails on exactly those indices, so only the trace differs",
                    "ak:julc-state-aiken/src/main/aiken/lib/joust/bytes.ak#byte_at_past_the_end_fails"));

    static final List<D10.Group> GROUPS = List.of(
            new D10.Group("pay-Branches", "M1", "Branches", List.of(
                    "Branches require \"#pay:spend0.1\"",
                    "Branches require \"#pay:spend0.2\"",
                    "Branches require \"#pay:spend0.3\"",
                    "Branches require \"#pay:spend0.4\"",
                    "Branches require \"#pay:spend0.5\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Branches's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Counter2", "M1", "Counter2", List.of(
                    "Counter2 require \"#pay:spend2.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Counter2's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Escrow", "M1", "Escrow", List.of(
                    "Escrow require \"#pay:spend0.1\"",
                    "Escrow require \"#pay:spend1.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Escrow's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Oracle", "M1", "Oracle", List.of(
                    "Oracle require \"#pay:spend1.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Oracle's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Pledges", "M1", "Pledges", List.of(
                    "Pledges require \"#pay:spend3.1\"",
                    "Pledges require \"#pay:spend3.2\"",
                    "Pledges require \"#pay:spend3.3\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Pledges's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Probe", "M1", "Probe", List.of(
                    "Probe require \"#pay:spend4.1\"",
                    "Probe require \"#pay:spend9.1\"",
                    "Probe require \"#pay:spend9.2\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Probe's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Vault", "M1", "Vault", List.of(
                    "Vault require \"#pay:spend1.1\"",
                    "Vault require \"#pay:spend2.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Vault's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"),
            new D10.Group("pay-Vectors", "M1", "Vectors", List.of(
                    "Vectors require \"#pay:spend4.1\"",
                    "Vectors require \"#pay:spend5.1\"",
                    "payout.paid: p.lovelace > 0"),
                    "r6: one contract per group: Vectors's #pay checks with payout.paid's positive-amount check (a negative payout is accepted with all of them gone)"));
}
