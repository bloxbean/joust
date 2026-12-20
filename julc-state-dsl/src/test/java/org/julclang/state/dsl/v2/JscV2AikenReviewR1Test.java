package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review r1 on #236 (Codex C1-C5), with the pinned compiler (skipped without it; a failure under
 * {@code joust.aiken.required}): each finding's probe, generated from {@code .jsc} and run as Aiken tests.
 * <ul>
 *   <li>C1: an empty map is map data wherever it ends: a send's datum (on its own, and inside a record in a list), a
 *       deposit's memo, which the receiving contract's decoder accepts; a walk over an empty record-valued map compiles.</li>
 *   <li>C2 (issue #237): a Value memo with a token name other than "" under the empty policy keeps it through
 *       {@code withoutLovelace}, as on-chain JuLC does (the Aiken validator's verdict must equal the JuLC validator's; the
 *       JVM adapter and the interpreter differ there, which #237 tracks, so the differential never generates the shape).</li>
 *   <li>C3: a shift or rotation by a constant beyond 64 bits, on a branch not taken, builds; taken, it refuses with the
 *       adapter's message.</li>
 *   <li>C4: a memo address wrong in both parts refuses with the memo's key (the payment part is checked first).</li>
 *   <li>C5: equality on a one-variant enum holding a Value builds under {@code -D}.</li>
 *   <li>Fable M2: the first {@code accept} inside an arm decodes the value (names out of order refuse).</li>
 *   <li>C7 (review r2): so does the first {@code accept} in a one-arm {@code match} (a quantity out of range refuses).</li>
 * </ul>
 */
class JscV2AikenReviewR1Test {

    static final Map<String, String> SOURCES = new LinkedHashMap<>();

    static {
        SOURCES.put("t/r1/E.jsc", """
            jsc 1
            package t.r1

            import { shift, rotate } from "std/bits"

            type Entry = { n: Int }
            type Holder = { m: Map<Bytes, Int> }
            enum Ticket { Pack { v: Value } }
            enum One { Only }

            contract E {
              state { owner: Key, n: Int, b: Bytes, t: Ticket }

              init() { return { owner: caller, n: 0, b: #01, t: Pack { v: Value.lovelace(1) } } }

              action s() open {
                const empty: Map<Bytes, Int> = Map.empty()
                send(wallet(owner), Value.lovelace(2000000), empty)
                return state
              }

              action s2() open {
                send(wallet(owner), Value.lovelace(2000000), [Holder { m: Map.empty() }])
                return state
              }

              action w() open {
                const e: Map<Bytes, Entry> = Map.empty()
                require(e.all((k, v) => v.n > 0), "all")
                return state
              }

              action sh(ok: Bool) open {
                return { ...state, b: ok ? #01 : shift(#01, 184467440737095516160) }
              }

              action ro(ok: Bool) open {
                return { ...state, b: ok ? #01 : rotate(#01, 184467440737095516160) }
              }

              action eq() open {
                require(t == t, "unequal")
                return state
              }

              action arm(k: Int) payable open {
                if k > 0 {
                  accept(funds.received)
                }
                return { ...state, n: n + 1 }
              }

              action single(o: One) payable open {
                match o {
                  Only => { accept(funds.received) }
                }
                return state
              }
            }
            """);
        SOURCES.put("t/r1/R.jsc", """
            jsc 1
            package t.r1

            contract R {
              state { owner: Key, n: Int }
              init() { return { owner: caller, n: 0 } }

              action takeMap() receives Map<Bytes, Int> {
                return { ...state, n: n + funds.deposits.length }
              }

            }
            """);
        SOURCES.put("t/r1/D.jsc", """
            jsc 1
            package t.r1

            import contract { R } from "./R.jsc"

            contract D {
              params { target: Instance<R> }
              state { owner: Key }
              init() { return { owner: caller } }

              action give() open {
                const m: Map<Bytes, Int> = Map.empty()
                deposit(params.target, Value.lovelace(2000000), m)
                return state
              }
            }
            """);
        SOURCES.put("t/r1/V.jsc", """
            jsc 1
            package t.r1

            import { isEmpty, withoutLovelace } from "std/value"

            contract V {
              state { owner: Key, n: Int }
              init() { return { owner: caller, n: 0 } }

              action takeValue() receives Value {
                require(funds.deposits.all(d => isEmpty(withoutLovelace(d.memo))), "extra")
                return { ...state, n: n + 1 }
              }
            }
            """);
        SOURCES.put("t/r1/A.jsc", """
            jsc 1
            package t.r1

            contract A {
              state { owner: Key, n: Int }
              init() { return { owner: caller, n: 0 } }

              action takeAddress() receives Address {
                return { ...state, n: n + funds.deposits.length }
              }
            }
            """);
    }

    static final String TESTS = """
            use aiken/builtin
            use cardano/transaction.{InlineDatum, OutputReference}
            use joust/context.{Ctx}
            use joust/funds.{DepositClaim, ForeignInstance, Funds}
            use t/r1/a/transitions as a
            use t/r1/a/types as at
            use t/r1/d/transitions as d
            use t/r1/d/types as dt
            use t/r1/e/transitions as e
            use t/r1/e/types as et
            use t/r1/r/transitions as r
            use t/r1/r/types as rt
            use t/r1/v/transitions as v
            use t/r1/v/types as vt

            fn o(x: a) -> a {
              if x == x {
                x
              } else {
                o(x)
              }
            }

            const own = #"00000000000000000000000000000000000000000000000000000001"

            const pol = #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

            const inst = #"0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"

            fn est() -> et.State {
              et.State { owner: own, n: 0, b: #"01", t: et.Pack { v: [Pair(#"", [Pair(#"", 1)])] } }
            }

            fn ctx() -> Ctx {
              Ctx { caller: own, received: 0, balance: 0, valid_from: 0, valid_to: 10 }
            }

            fn funds(deposits: List<DepositClaim>) -> Funds {
              Funds { policy: pol, self: inst, received: [], held: [], deposits }
            }

            fn claim(memo: Data) -> DepositClaim {
              DepositClaim {
                output: 0,
                by: OutputReference { transaction_id: inst, output_index: 0 },
                value: [Pair(#"", [Pair(#"", 2000000)])],
                memo,
              }
            }

            // C1: the send's datum, an empty Map<Bytes, Int>, is map data.
            test c1_an_empty_map_datum_is_map_data() {
              expect [s] = e.s(o(est()), o(funds([]))).sends
              s.datum == InlineDatum(builtin.map_data([]))
            }

            // C1: nested, as a record's field in a list.
            test c1_a_nested_empty_map_is_map_data() {
              expect [s] = e.s2(o(est()), o(funds([]))).sends
              s.datum == InlineDatum(
                builtin.list_data([builtin.constr_data(0, [builtin.map_data([])])]),
              )
            }

            // C1: a walk over an empty map of records compiles and holds.
            test c1_a_walk_over_an_empty_record_valued_map() {
              e.w(o(est())) == est()
            }

            // C1: the deposit's memo is map data, and the receiving contract's decoder takes it.
            test c1_an_empty_map_memo_round_trips() {
              let cfg = dt.Config { target: ForeignInstance { policy: pol, instance: inst } }
              expect [dep] = d.give(o(dt.State { owner: own }), o(cfg)).deposits
              let next = r.take_map(o(rt.State { owner: own, n: 0 }), o(ctx()), o(funds([claim(dep.memo)])))
              dep.memo == builtin.map_data([]) && next.n == 1
            }

            // C2 (issue #237): on-chain JuLC keeps the name 01 under the empty policy through withoutLovelace, so the
            // memo is not empty and the require refuses.
            test c2_another_name_under_the_empty_policy_is_kept() fail {
              let memo = builtin.map_data([Pair(builtin.b_data(#""), builtin.map_data([Pair(builtin.b_data(#"01"), builtin.i_data(1))]))])
              v.take_value(o(vt.State { owner: own, n: 0 }), o(ctx()), o(funds([claim(memo)]))).n == 1 || True
            }

            // C3: a shift and a rotation by 10 * 2^64, on the branch not taken, then taken.
            test c3_a_large_shift_not_taken() {
              e.sh(o(est()), o(True)).b == #"01" && e.ro(o(est()), o(True)).b == #"01"
            }

            test c3_a_large_shift_taken() fail {
              e.sh(o(est()), o(False)).b == #"01" || True
            }

            test c3_a_large_rotation_taken() fail {
              e.ro(o(est()), o(False)).b == #"01" || True
            }

            // C4: a one-byte payment hash and a staking part that is an integer: the memo's key.
            test c4_the_payment_part_is_checked_first() fail {
              let memo = builtin.constr_data(0, [builtin.constr_data(0, [builtin.b_data(#"01")]), builtin.i_data(1)])
              a.take_address(o(at.State { owner: own, n: 0 }), o(ctx()), o(funds([claim(memo)]))).n == 1 || True
            }

            // Fable M2: the first accept inside an arm still decodes the value, as Java's helper adds it to its parameter:
            // names out of order refuse; in order, accepted.
            test m2_an_arms_first_accept_decodes() fail {
              let bad = [Pair(pol, [Pair(#"02", 1), Pair(#"01", 1)])]
              let f = Funds { policy: own, self: inst, received: bad, held: [], deposits: [] }
              e.arm(o(est()), o(1), o(ctx()), o(f)).state == est() || True
            }

            test m2_an_arms_first_accept_keeps_a_canonical_value() {
              let good = [Pair(pol, [Pair(#"01", 1), Pair(#"02", 1)])]
              let f = Funds { policy: own, self: inst, received: good, held: [], deposits: [] }
              e.arm(o(est()), o(1), o(ctx()), o(f)).accepted == good
            }

            // C7 (review r2): the first accept in a one-arm match adds, range-checked, as Java's match helper: a quantity
            // of 2^127 refuses; 1 is accepted.
            test c7_a_one_arm_matchs_first_accept_is_range_checked() fail {
              let big = [Pair(pol, [Pair(#"01", 170141183460469231731687303715884105728)])]
              let f = Funds { policy: own, self: inst, received: big, held: [], deposits: [] }
              e.single(o(est()), o(et.Only), o(ctx()), o(f)).state == est() || True
            }

            test c7_a_one_arm_matchs_first_accept_keeps_a_value_in_range() {
              let good = [Pair(pol, [Pair(#"01", 1)])]
              let f = Funds { policy: own, self: inst, received: good, held: [], deposits: [] }
              e.single(o(est()), o(et.Only), o(ctx()), o(f)).accepted == good
            }

            // C5: equality on a one-variant enum holding a Value.
            test c5_one_variant_equality() {
              e.eq(o(est())) == est()
            }
            """;

    /** Each test's expected trace (compact), for the refusals. */
    static final Map<String, String> TRACES = Map.of(
            "c2_another_name_under_the_empty_policy_is_kept", "extra",
            "c3_a_large_shift_taken", "shift: n must be in (-2^31, 2^31)",
            "c3_a_large_rotation_taken", "rotate: n must be in (-2^31, 2^31)",
            "c4_the_payment_part_is_checked_first", "#memo:spend0.1");

    @BeforeAll
    static void compiler() {
        JscV2AikenCompileTest.compiler();
    }

    static List<JscV2.AikenLowered> lowered() {
        var modules = JscModules.of(SOURCES);
        var out = new ArrayList<JscV2.AikenLowered>();
        SOURCES.forEach((id, text) -> out.add(JscV2.lowerAiken(text, id.substring(id.lastIndexOf('/') + 1), id, modules, JavaLibraries.NONE)));
        return out;
    }

    @Test
    void theProbesBuildWithoutWarnings(@TempDir Path dir) {
        // C5 (and C1's record-valued walk): -D, so a warning fails the build.
        JscV2AikenCompileTest.project(dir, lowered(), Map.of("lib/r1test.ak", TESTS));
        assertEquals(Map.of(), JscV2AikenCompileTest.check(dir, false, "-D", "--skip-tests"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theProbesPassWithTheirTraces(@TempDir Path dir) {
        JscV2AikenCompileTest.project(dir, lowered(), Map.of("lib/r1test.ak", TESTS));
        var report = JscV2AikenCompileTest.check(dir, true, "-t", "compact");
        var seen = new ArrayList<String>();
        var problems = new ArrayList<String>();
        for (var m : (List<Map<String, Object>>) report.get("modules")) {
            if (!"r1test".equals(m.get("name"))) continue;
            for (var t : (List<Map<String, Object>>) m.get("tests")) {
                String title = (String) t.get("title");
                seen.add(title);
                if (!"pass".equals(t.get("status"))) problems.add(title + ": " + t);
                String want = TRACES.get(title);
                if (want != null && !List.of(want).equals(t.get("traces"))) problems.add(title + ": traced " + t.get("traces") + ", not " + want);
            }
        }
        assertEquals(List.of(), problems);
        assertEquals(14, seen.size(), seen.toString());
    }
}
