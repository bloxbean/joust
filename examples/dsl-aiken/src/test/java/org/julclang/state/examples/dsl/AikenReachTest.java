package org.julclang.state.examples.dsl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #244 r12 C173: the pin guard's reachability (AikenReach) follows calls across support modules and import aliases, and a
 * pinned survivor an M1 contract reaches only indirectly is not exempt. No Aiken needed: synthetic modules.
 */
class AikenReachTest {

    static final String PIN = "instance.is_state_address_of: if staked { ... }";

    static final String INSTANCE = """
            use aiken/collection/list
            use cardano/address.{Address}

            /// Whether the address is the state address; staked state addresses for stakeSelf contracts.
            pub fn is_state_address_of(address: Address, policy: ByteArray, staked: Bool) -> Bool {
              if staked { is_staked(address, policy) } else { is_plain(address, policy) }
            }

            fn is_staked(address, policy) { True }

            fn is_plain(address, policy) { True }

            pub fn ledger_quantity(v, p, t) -> Int { 1 }

            pub fn unrelated() { True }
            """;

    // objects.arrives_here -> holds_one -> instance.is_state_address_of (objects.ak:153-212), here through an alias, and
    // holds_one passed as a value (no call parentheses).
    static final String OBJECTS = """
            use aiken/collection/list
            use joust/instance as inst

            pub fn arrives_here(outputs, policy, token) -> Bool {
              list.any(outputs, holds_one)
            }

            fn holds_one(i, policy, token) -> Bool {
              inst.ledger_quantity(i.output.value, policy, token) == 1 && inst.is_state_address_of(
                i.output.address,
                policy,
                False,
              )
            }
            """;

    static final String INDIRECT_VALIDATOR = """
            use joust/objects.{arrives_here}

            validator indirect {
              spend(datum, redeemer, own, self) {
                arrives_here(self.outputs, own, #"00")
              }
            }
            """;

    static final String DIRECT_VALIDATOR = """
            use joust/instance

            validator direct {
              spend(datum, redeemer, own, self) {
                instance.unrelated()
              }
            }
            """;

    static AikenReach project() {
        return AikenReach.of(Map.of("joust/instance", INSTANCE, "joust/objects", OBJECTS));
    }

    @Test
    void anIndirectCaller_throughAnotherModuleAndAnAlias_reachesThePinnedFunction() {
        var reach = project();
        assertTrue(reach.reaches(List.of(INDIRECT_VALIDATOR), "joust/instance", "is_state_address_of"));
        // Within instance too: the dispatch reaches both branches.
        assertTrue(reach.reaches(List.of(INDIRECT_VALIDATOR), "joust/instance", "is_staked"));
        // A literal-name reader (the r11 guard) found no "instance.is_state_address_of(" in this validator.
        assertFalse(INDIRECT_VALIDATOR.contains("instance.is_state_address_of("));
    }

    @Test
    void aValidatorNamingOnlyAnotherFunction_doesNotReachIt() {
        var reach = project();
        assertFalse(reach.reaches(List.of(DIRECT_VALIDATOR), "joust/instance", "is_state_address_of"));
        assertTrue(reach.reaches(List.of(DIRECT_VALIDATOR), "joust/instance", "unrelated"));
    }

    @Test
    void aSurvivingPinnedMutant_reachedOnlyIndirectly_isNotExempt() {
        var reach = project();
        var reached = new java.util.TreeSet<String>();
        if (reach.reaches(List.of(INDIRECT_VALIDATOR), "joust/instance", "is_state_address_of")) reached.add(PIN);
        // The survivor is pinned and generated, but an M1 contract reaches its function: it is unexplained (fails).
        assertFalse(AikenMutationTest.pinnedM3Only(PIN, Set.of(PIN), Set.of(PIN), reached));
        // With only the direct validator (no M1 contract reaching it) the pin holds.
        var none = new java.util.TreeSet<String>();
        if (reach.reaches(List.of(DIRECT_VALIDATOR), "joust/instance", "is_state_address_of")) none.add(PIN);
        assertTrue(AikenMutationTest.pinnedM3Only(PIN, Set.of(PIN), Set.of(PIN), none));
    }

    // Codex r11 C179: the call after a list spread (value.ak, objects.ak use the form); accepted by the pinned formatter.
    static final String SPREAD = """
            use joust/instance

            pub fn wrapped(addr, policy) {
              [True, ..flags(addr, policy)]
            }

            fn flags(addr, policy) {
              [instance.is_state_address_of(addr, policy, False)]
            }

            pub fn record_update(base) {
              Thing { ..instance.unrelated(), a: 1 }
            }
            """;

    static final String SPREAD_VALIDATOR = """
            use joust/objects

            validator spread {
              spend(datum, redeemer, own, self) {
                objects.wrapped(own, #"00") == []
              }
            }
            """;

    @Test
    void aSurvivingPinnedMutant_reachedThroughASpread_isNotExempt() {
        var reach = AikenReach.of(Map.of("joust/instance", INSTANCE, "joust/objects", SPREAD));
        assertTrue(reach.reaches(List.of(SPREAD_VALIDATOR), "joust/objects", "flags"));
        assertTrue(reach.reaches(List.of(SPREAD_VALIDATOR), "joust/instance", "is_state_address_of"));
        assertTrue(reach.reaches(List.of(SPREAD_VALIDATOR), "joust/instance", "is_staked"));
        var reached = new java.util.TreeSet<String>();
        if (reach.reaches(List.of(SPREAD_VALIDATOR), "joust/instance", "is_state_address_of")) reached.add(PIN);
        assertFalse(AikenMutationTest.pinnedM3Only(PIN, Set.of(PIN), Set.of(PIN), reached));
        // A record update's spread base, qualified: followed too.
        String update = "use joust/objects\n\nvalidator u {\n  spend(d, r, o, s) {\n    objects.record_update(s)\n  }\n}\n";
        assertTrue(reach.reaches(List.of(update), "joust/instance", "unrelated"));
        assertEquals("[True,   flags(a)]", AikenReach.spreadApart("[True, ..flags(a)]"));
    }

    @Test
    void whatCannotBeResolved_isRefused() {
        // An import of a project path with no module: reachability not established.
        var e = assertThrows(IllegalStateException.class, () -> AikenReach.of(Map.of("joust/objects", OBJECTS)));
        assertTrue(e.getMessage().contains("imports joust/instance"), e.getMessage());
        // A qualified lower-case name the module does not define.
        String odd = "use joust/instance\n\nvalidator v {\n  spend(d, r, o, s) {\n    instance.no_such(s)\n  }\n}\n";
        e = assertThrows(IllegalStateException.class, () -> project().from(List.of(odd)));
        assertTrue(e.getMessage().contains("instance.no_such"), e.getMessage());
        // A function the project does not have.
        assertThrows(IllegalStateException.class, () -> project().reaches(List.of(DIRECT_VALIDATOR), "joust/instance", "gone"));
    }

    @Test
    void aLocalNamedAsAModule_isItsFieldAccess_onlyWhereTheBodyBindsIt() {
        // #253 r5 C194: Inbox and Pot (funds.deposits: `let funds = effects.funds_of(...)`, then its field) resolve; without
        // the binding, the name is still refused (fail closed), and the module's own functions stay reached.
        var reach = AikenReach.of(Map.of("joust/funds", "pub fn deposited_total(ds) -> Int { 0 }\n\npub fn unrelated() { True }\n"));
        String shadowed = """
                use joust/funds.{DepositClaim}

                validator v {
                  spend(d, r, o, self) {
                    let funds = make(self)
                    let total = funds.deposited_total(funds.deposits)
                    funds.deposits == []
                  }
                }
                """;
        assertEquals(Set.of("joust/funds.deposited_total"), reach.from(List.of(shadowed)));
        String unbound = shadowed.replace("let funds = make(self)\n", "");
        assertThrows(IllegalStateException.class, () -> reach.from(List.of(unbound)));
        String typed = shadowed.replace("let funds = ", "expect funds: Funds = ");
        assertEquals(Set.of("joust/funds.deposited_total"), reach.from(List.of(typed)));
        // A function's parameter of that name (the M2 transitions: `pub fn collect(state: State, _ctx: Ctx, funds: Funds)`).
        String parameter = "use joust/funds.{Funds}\n\npub fn collect(state: State, _ctx: Ctx, funds: Funds) -> Int {\n"
                + "  list.foldl(funds.deposits, 0, fn(d, acc) { acc })\n}\n";
        assertEquals(Set.of(), reach.from(List.of(parameter)));
        assertEquals(Set.of(), reach.from(List.of(parameter.replace("funds: Funds)", "given funds: Funds)"))));
        // The same in a module the roots reach (a definition's text starts at its parameter list).
        var module = AikenReach.of(Map.of("joust/funds", "pub fn unrelated() { True }\n",
                "m/transitions", "use joust/funds.{Funds}\n\npub fn collect(state: State, funds: Funds) -> Int {\n  funds.deposits\n}\n"));
        String root = "use m/transitions\n\nvalidator v {\n  spend(d, r, o, s) {\n    transitions.collect(d, r)\n  }\n}\n";
        assertEquals(Set.of("m/transitions.collect"), module.from(List.of(root)));
        var unboundModule = AikenReach.of(Map.of("joust/funds", "pub fn unrelated() { True }\n",
                "m/transitions", "use joust/funds.{Funds}\n\npub fn collect(state: State, fs: Funds) -> Int {\n  funds.deposits\n}\n"));
        assertThrows(IllegalStateException.class, () -> unboundModule.from(List.of(root)));
        // Another parameter's name, or the name only inside a type, binds nothing: refused.
        assertThrows(IllegalStateException.class, () -> reach.from(List.of(parameter.replace("funds: Funds)", "fs: Funds)"))));
        assertThrows(IllegalStateException.class, () -> reach.from(List.of(parameter.replace("funds: Funds)", "fs: funds)"))));
    }
}
