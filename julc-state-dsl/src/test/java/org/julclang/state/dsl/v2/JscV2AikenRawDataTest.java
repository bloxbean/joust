package org.julclang.state.dsl.v2;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.aiken.Json;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review r1 on #236 (Fable M4, with M1): the generated glue on raw data, which typed Aiken literals cannot express. A
 * params value (the validator's parameter, which Aiken does not validate), a read state (handed to the transition as
 * its datum holds it) and a deposit's memo (data) reach a generated transition as they come; each is applied here as
 * raw data to the generated function ({@code aiken export}, which checks no argument) and run on JuLC's VM.
 * <p>
 * The oracle is the JuLC side's verdict on the same data: for memos and read states, the vectors and verdicts of
 * julc-state-toolchain's {@code JscV2M2cHostileInputTest} (each malformed memo refused by the JuLC transition program
 * and validator, each read state holding a malformed Value or a short key refused by the JuLC validator; the honest
 * controls accepted); for params, {@code AddressAdapter}'s data walk (the JuLC twin's body, the same on-chain and on the
 * JVM) and a 28-byte key. The read states' own shape (a wrong tag, a field more or less) is the validator's check
 * (ADR-0011 D2: its datum decoding), not the transition's, and is not repeated here.
 */
class JscV2AikenRawDataTest {

    static final String P = """
            jsc 1
            package t.raw

            contract P {
              params { treasury: Address, admin: Key }
              state { owner: Key }
              init() { return { owner: caller } }
            }
            """;

    /**
     * Review r2 on #236 (Fable M5): Int and Bytes params read into the state, at the top and in a nested record (directly
     * and through a const), by an init and by an action.
     */
    static final String Q = """
            jsc 1
            package t.raw

            type Pq = { a: Int, b: Bytes }

            contract Q {
              params { fee: Int, tag: Bytes, pr: Pq }
              state { owner: Key, fee: Int, tag: Bytes, a: Int, b: Bytes }
              init() { return { owner: caller, fee: params.fee, tag: params.tag, a: params.pr.a, b: params.pr.b } }

              action bump() open {
                const pr = params.pr
                return { ...state, fee: params.fee, tag: params.tag, a: pr.a, b: pr.b }
              }
            }
            """;

    /** Review r2 on #236 (Fable M5): a read state's Int and Bytes fields read into the state. */
    static final String S = """
            jsc 1
            package t.raw

            contract S {
              state { owner: Key, tag: Bytes, n: Int, o: Option<Int> }
              init() { return { owner: caller, tag: #00, n: 0, o: None } }
            }
            """;

    /** Review r4 on #236: a read state holding a record with a Value, which a reader cannot forward whole (refused). */
    static final String SB = """
            jsc 1
            package t.raw

            type Box = { v: Value }

            contract SB {
              state { owner: Key, box: Box }
              init() { return { owner: caller, box: Box { v: Value.lovelace(1) } } }
            }
            """;

    static final String RB = """
            jsc 1
            package t.raw

            import contract { SB } from "./SB.jsc"

            contract RB {
              params { src: Instance<SB> }
              state { owner: Key }
              init() { return { owner: caller } }

              action fwd(t: reads params.src) open {
                send(wallet(owner), Value.lovelace(2000000), t.box)
                return state
              }
            }
            """;

    /** Review r4 on #236 (Fable): a read state's Value copied into the state keeps the wire order JuLC's copy writes. */
    static final String SV = """
            jsc 1
            package t.raw

            contract SV {
              state { owner: Key, v: Value }
              init() { return { owner: caller, v: Value.none() } }
            }
            """;

    static final String RV = """
            jsc 1
            package t.raw

            import contract { SV } from "./SV.jsc"

            contract RV {
              params { src: Instance<SV> }
              state { owner: Key, v: Value }
              init() { return { owner: caller, v: Value.none() } }

              action copyValue(t: reads params.src) open {
                return { ...state, v: t.v }
              }
            }
            """;

    /**
     * #236 (the author's address helpers): params addresses and a credential read in actions (each decoded where the
     * action reads it, before the helpers see it).
     */
    static final String PA = """
            jsc 1
            package t.raw

            import { paymentKey } from "std/address"

            contract PA {
              params { treasury: Address, other: Address, guard: Credential }
              state { owner: Key, k: Option<Key>, n: Int }
              init() { return { owner: caller, k: None, n: 0 } }

              action keyOf() open { return { ...state, k: paymentKey(params.treasury) } }
              action same() open {
                require(params.treasury == params.other, "the same address")
                return state
              }
              action kind() open {
                return match params.guard {
                  KeyCred => ({ ...state, n: 0 })
                  ScriptCred => ({ ...state, n: 1 })
                }
              }
            }
            """;

    /** #236: a read state's address, read after the read state's check (#read:). */
    static final String SA = """
            jsc 1
            package t.raw

            contract SA {
              state { owner: Key, place: Address }
              init(place: Address) { return { owner: caller, place } }
            }
            """;

    static final String RA = """
            jsc 1
            package t.raw

            import { paymentKey } from "std/address"
            import contract { SA } from "./SA.jsc"

            contract RA {
              params { src: Instance<SA> }
              state { owner: Key, k: Option<Key> }
              init() { return { owner: caller, k: None } }

              action look(t: reads params.src) open { return { ...state, k: paymentKey(t.place) } }
            }
            """;

    static final String RR = """
            jsc 1
            package t.raw

            import contract { S } from "./S.jsc"

            contract RR {
              params { src: Instance<S> }
              state { owner: Key, tag: Bytes, n: Int }
              init() { return { owner: caller, tag: #00, n: 0 } }

              action copy(t: reads params.src) open {
                return { ...state, tag: t.tag, n: t.n }
              }

              // Review r3 on #236 (C8): a read state's leaf bound by a match pattern.
              action pick(t: reads params.src) open {
                return match t.o {
                  Some(v) => ({ ...state, n: v })
                  None => state
                }
              }
            }
            """;

    /**
     * Review r3 on #236 (Codex C8-C10): the routes past per-read leaf checks, each a deployment (init) whose params carry a
     * leaf of another kind into the state: a match pattern (C8), a record selected by ?? or if, returned by a helper or
     * read in a lambda (C9), a const read in a branch not taken (C10). Codex's four mint probes, as transitions on raw data.
     */
    static final Map<String, String> R3 = new LinkedHashMap<>();

    /** Review r3 on #236 (Fable): Fable's probe contract, whose params leak through seven shapes past per-read checks. */
    static final String Q3 = """
            jsc 1
            package t.q3

            type Pq = { a: Int, b: Bytes }
            enum Kind { Plain, Bonus { factor: Int, tag: Bytes } }

            fn first(p: Pq): Int = p.a
            fn ident(x: Int): Int = x

            contract Q3 {
              params { fee: Int, pr: Pq, kind: Kind, opt: Option<Int>, xs: List<Int>, m: Map<Bytes, Int>, ob: Option<Pq> }
              state { owner: Key, fee: Int, tag: Bytes, pr: Pq, xs: List<Int> }
              init() { return { owner: caller, fee: 0, tag: caller, pr: Pq { a: 0, b: caller }, xs: [] } }

              action nested() only owner { return { ...state, fee: params.pr.a, tag: params.pr.b } }
              action viaConst() only owner {
                const pp = params.pr
                return { ...state, fee: pp.a, tag: pp.b }
              }
              action viaConst2() only owner {
                const p = params.pr
                const q = p
                const a = q.a
                return { ...state, fee: a }
              }
              action matchEnum() only owner {
                return match params.kind {
                  Bonus { factor, tag: tg } => ({ ...state, fee: factor, tag: tg })
                  Plain => state
                }
              }
              action matchOpt() only owner {
                return match params.opt {
                  Some(x) => ({ ...state, fee: x })
                  None => state
                }
              }
              action matchOptRec() only owner {
                return match params.ob {
                  Some(p) => ({ ...state, fee: p.a, tag: p.b })
                  None => state
                }
              }
              action viaFn() only owner { return { ...state, fee: first(params.pr) } }
              action viaIdent() only owner { return { ...state, fee: ident(params.fee) } }
              action spread() only owner {
                const sp = params.pr
                return { ...state, pr: { ...sp, a: 1 } }
              }
              action listMap() only owner { return { ...state, xs: params.xs.map(x => x) } }
              action listFold() only owner { return params.xs.fold(state, (st, x) => ({ ...st, fee: x })) }
              action mapFold() only owner {
                const last = params.m.fold(Pq { a: 0, b: caller }, (acc, k, v) => Pq { a: v, b: k })
                return { ...state, pr: last }
              }
              action viaIf(c: Bool) only owner {
                const pp = if c { params.pr } else { state.pr }
                return { ...state, fee: pp.a }
              }
            }
            """;

    static {
        R3.put("C8p", """
                jsc 1
                package t.raw
                enum Kind8 { Pack { n: Int, tag: Bytes } }
                contract C8p {
                  params { mode: Kind8 }
                  state { owner: Key, seen: Int, got: Bytes }
                  init() { return match params.mode { Pack { n, tag } => ({ owner: caller, seen: n, got: tag }) } }
                }
                """);
        R3.put("C9d", """
                jsc 1
                package t.raw
                type Row9 = { a: Int, b: Bytes }
                enum Kind9 { Pack { n: Int, tag: Bytes } }
                contract C9d {
                  params { mode: Kind9, choice: Option<Row9>, first: Option<Row9>, other: Row9, fee: Int }
                  state { owner: Key, n1: Int, b1: Bytes, n2: Int, b2: Bytes, n3: Int, b3: Bytes, fee: Int }
                  init() {
                    const r = params.first ?? params.other
                    return match params.mode {
                      Pack { n, tag } => match params.choice {
                        Some(v) => ({ owner: caller, n1: n, b1: tag, n2: v.a, b2: v.b, n3: r.a, b3: r.b, fee: params.fee })
                        None => ({ owner: caller, n1: n, b1: tag, n2: 0, b2: #00, n3: r.a, b3: r.b, fee: params.fee })
                      }
                    }
                  }
                }
                """);
        R3.put("C9f", """
                jsc 1
                package t.raw
                type RowF = { a: Int, b: Bytes }
                contract C9f {
                  params { row: RowF, rows: List<RowF>, second: RowF, third: RowF }
                  state { owner: Key, nums: List<Int>, tags: List<Bytes>, wrapped: List<Int>, seen: Int, got: Bytes, last: Int, label: Bytes }
                  fn wrap(r: RowF): List<Int> = [r.a]
                  fn carry(r: RowF): RowF = r
                  init() {
                    const v = carry(params.second)
                    const w = if params.rows.isEmpty { params.row } else { params.third }
                    return { owner: caller, nums: params.rows.map(r => r.a), tags: params.rows.map(r => r.b), wrapped: wrap(params.row),
                             seen: v.a, got: v.b, last: w.a, label: w.b }
                  }
                }
                """);
        // Review r4 on #236 (Codex C11): an invariant reads params (Int and Bytes fields; never is never read).
        R3.put("C11i", """
                jsc 1
                package t.raw
                contract C11i {
                  params { fee: Int, tag: Bytes, never: Int }
                  state { owner: Key, seen: Int }
                  init() { return { owner: caller, seen: 0 } }
                  invariant safe = [params.fee] == [params.fee] && [params.tag] == [params.tag]
                }
                """);
        R3.put("C11g", """
                jsc 1
                package t.raw
                contract C11g {
                  params { fee: Int, tag: Bytes, never: Int }
                  state { owner: Key, seen: Int }
                  init() { return { owner: caller, seen: 0 } }
                  invariant safe = [params.fee] != [0] && [params.tag] != [#00]
                }
                """);
        // Review r4 on #236 (Codex C12): a params record holding a Value, copied whole into the state: copied as it is.
        R3.put("C12w", """
                jsc 1
                package t.raw
                type Box = { v: Value }
                contract C12w {
                  params { box: Box }
                  state { owner: Key, saved: Box }
                  init() { return { owner: caller, saved: params.box } }
                }
                """);
        R3.put("C10s", """
                jsc 1
                package t.raw
                contract C10s {
                  params { fee: Int, tag: Bytes }
                  state { owner: Key, seen: Int, got: Bytes }
                  init(flag: Bool) {
                    const n = params.fee
                    const x = params.tag
                    return { owner: caller, seen: if flag { n } else { 0 }, got: if flag { x } else { #00 } }
                  }
                }
                """);
        // Review r10 on #238 (Codex C30): a match binding a stored Value, as structural contains's argument.
        R3.put("Mb", JscV2AikenRawDataTest.MATCHBOX);
    }

    static final String MATCHBOX = """
            jsc 1
            package t.raw

            enum Ticket { Pack { v: Value }, Blank }

            contract MatchBox {
              state { t: Ticket, xs: List<Ticket> }

              init() { return { t: Blank, xs: [] } }

              action pick() open {
                require(!xs.contains(match t {
                  Pack { v } => Pack { v },
                  Blank => Blank
                }), "found")
                return state
              }
            }
            """;

    /** Review r1 on #236 (I7): every Int and Bytes leaf in a position the action never reads. */
    static final Map<String, String> LEAVES = new LinkedHashMap<>();

    static {
        LEAVES.put("int", "Int");
        LEAVES.put("bytes", "Bytes");
        LEAVES.put("opt_int", "Option<Int>");
        LEAVES.put("opt_bytes", "Option<Bytes>");
        LEAVES.put("rec", "Pairing");
        LEAVES.put("list_int", "List<Int>");
        LEAVES.put("list_bytes", "List<Bytes>");
        LEAVES.put("map_int", "Map<Bytes, Int>");
        LEAVES.put("map_bytes", "Map<Bytes, Bytes>");
        LEAVES.put("enum", "Shape");
    }

    static String camel(String snake) {
        var sb = new StringBuilder();
        boolean up = false;
        for (char ch : snake.toCharArray()) {
            if (ch == '_') up = true;
            else {
                sb.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
        }
        return sb.toString();
    }

    static String leaves() {
        var sb = new StringBuilder("""
                jsc 1
                package t.raw

                type Pairing = { a: Int, b: Bytes }
                enum Shape { Dot, Box { w: Int, tag: Bytes } }

                contract L {
                  state { owner: Key, n: Int }
                  init() { return { owner: caller, n: 0 } }
                """);
        LEAVES.forEach((n, t) -> sb.append("\n  action ").append(camel("take_" + n)).append("() receives ").append(t)
                .append(" {\n    return { ...state, n: n + funds.deposits.length }\n  }\n"));
        LEAVES.forEach((n, t) -> sb.append("\n  action ").append(camel("lov_" + n)).append("() receives ").append(t)
                .append(" {\n    return { ...state, n: n + funds.deposits.fold(0, (acc, d) => acc + d.value.lovelace) }\n  }\n"));
        LEAVES.forEach((n, t) -> sb.append("\n  action ").append(camel("none_" + n)).append("() receives ").append(t)
                .append(" {\n    return state\n  }\n"));
        return sb.append("}\n").toString();
    }

    /**
     * Review r2 on #236 (Fable): each leaf position again, its decoded memo kept in the state, where a bare unpack flows
     * back into data and Aiken's optimiser cancels it: without the kind check every bad case here is accepted.
     */
    static String kept() {
        var sb = new StringBuilder("""
                jsc 1
                package t.raw

                type Pairing = { a: Int, b: Bytes }
                enum Shape { Dot, Box { w: Int, tag: Bytes } }

                contract K {
                  state { owner: Key""");
        LEAVES.forEach((n, t) -> sb.append(", k").append(n.replace("_", "")).append(": List<").append(t).append(">"));
        sb.append(" }\n  init() { return { owner: caller");
        LEAVES.keySet().forEach(n -> sb.append(", k").append(n.replace("_", "")).append(": []"));
        sb.append(" } }\n");
        LEAVES.forEach((n, t) -> sb.append("\n  action ").append(camel("keep_" + n)).append("() receives ").append(t)
                .append(" {\n    return { ...state, k").append(n.replace("_", "")).append(": funds.deposits.map(d => d.memo) }\n  }\n"));
        return sb.append("}\n").toString();
    }

    @TempDir
    static Path tmp;
    static Path dir;
    static final JulcVm VM = JulcVm.create();
    static final Map<String, Program> PROGRAMS = new HashMap<>();
    static int cases, refused;

    static String module(JscV2.AikenLowered a) {
        return a.modulePath();
    }

    @BeforeAll
    static void project() throws Exception {
        JscV2AikenCompileTest.compiler();
        var tips = JscV2AikenEmitterTest.aiken("Tips");
        var inbox = JscV2AikenEmitterTest.aiken("Inbox");
        var kiosk = JscV2AikenEmitterTest.aiken("Kiosk");
        var tipper = JscV2AikenEmitterTest.aiken("Tipper");
        var p = JscV2.lowerAiken(P, "P.jsc");
        var pa = JscV2.lowerAiken(PA, "PA.jsc");
        var m9 = JscModules.of(Map.of("t/raw/SA.jsc", SA, "t/raw/RA.jsc", RA));
        var sa = JscV2.lowerAiken(SA, "SA.jsc", "t/raw/SA.jsc", m9, JavaLibraries.NONE);
        var ra = JscV2.lowerAiken(RA, "RA.jsc", "t/raw/RA.jsc", m9, JavaLibraries.NONE);
        var l = JscV2.lowerAiken(leaves(), "L.jsc");
        var q = JscV2.lowerAiken(Q, "Q.jsc");
        var kk = JscV2.lowerAiken(kept(), "K.jsc");
        var r3 = new LinkedHashMap<String, JscV2.AikenLowered>();
        R3.forEach((n, text) -> r3.put(n, JscV2.lowerAiken(text, n + ".jsc")));
        r3.put("Q3", JscV2.lowerAiken(Q3, "Q3.jsc"));
        var m5 = JscModules.of(Map.of("t/raw/S.jsc", S, "t/raw/RR.jsc", RR));
        var src = JscV2.lowerAiken(S, "S.jsc", "t/raw/S.jsc", m5, JavaLibraries.NONE);
        var rr = JscV2.lowerAiken(RR, "RR.jsc", "t/raw/RR.jsc", m5, JavaLibraries.NONE);
        var m7 = JscModules.of(Map.of("t/raw/SV.jsc", SV, "t/raw/RV.jsc", RV));
        var sv = JscV2.lowerAiken(SV, "SV.jsc", "t/raw/SV.jsc", m7, JavaLibraries.NONE);
        var rv = JscV2.lowerAiken(RV, "RV.jsc", "t/raw/RV.jsc", m7, JavaLibraries.NONE);

        String probes = """
                use cardano/transaction.{OutputReference}
                use joust/context.{Ctx}
                use joust/funds.{DepositClaim, ForeignInstance, Funds}
                use %TIPS%/transitions as tips
                use %TIPS%/types as tips_t
                use %INBOX%/transitions as inbox
                use %INBOX%/types as inbox_t
                use %KIOSK%/transitions as kiosk
                use %KIOSK%/types as kiosk_t
                use %TIPPER%/transitions as tipper
                use %TIPPER%/types as tipper_t
                use %P%/transitions as p
                use %P%/types as p_t
                use %PA%/transitions as pa
                use %PA%/types as pa_t
                use %RA%/transitions as ra
                use %RA%/types as ra_t
                use %L%/transitions as l
                use %L%/types as l_t
                use %Q%/transitions as q
                use %RV%/transitions as rv
                use %RV%/types as rv_t
                use %K%/transitions as kk
                %R3USE%
                use %K%/types as kk_t
                use %Q%/types as q_t
                use %RR%/transitions as rr
                use %RR%/types as rr_t

                const own = #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

                const pol = #"0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"

                const jar_pol = #"0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d0d"

                const inst = #"0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"

                fn ctx(received: Int) -> Ctx {
                  Ctx { caller: own, received, balance: 0, valid_from: 0, valid_to: 10 }
                }

                fn ada(q: Int) -> Pairs<ByteArray, Pairs<ByteArray, Int>> {
                  [Pair(#"", [Pair(#"", q)])]
                }

                fn deposit(memo: Data) -> Funds {
                  let c =
                    DepositClaim {
                      output: 0,
                      by: OutputReference { transaction_id: inst, output_index: 0 },
                      value: ada(1000000),
                      memo,
                    }
                  Funds { policy: pol, self: inst, received: [], held: [], deposits: [c] }
                }

                fn inbox_state() -> inbox_t.State {
                  inbox_t.State {
                    owner: own,
                    urgent: 0,
                    refs: 0,
                    bonus: 0,
                    tags: 0,
                    shares: 0,
                    extra: 0,
                    reply: None,
                    keys: 0,
                    names: 0,
                    flag: False,
                    pick: None,
                    kind: inbox_t.Plain,
                  }
                }

                pub fn tips_credit(memo: Data) -> Data {
                  let s = tips.credit(tips_t.State { owner: own, credits: [], taken: [], last: None }, ctx(0), deposit(memo))
                  let d: Data = s
                  d
                }

                pub fn inbox_post(memo: Data) -> Data {
                  let s = inbox.post(inbox_state(), ctx(0), deposit(memo))
                  let d: Data = s
                  d
                }

                pub fn inbox_keyed(memo: Data) -> Data {
                  let s = inbox.keyed(inbox_state(), ctx(0), deposit(memo))
                  let d: Data = s
                  d
                }

                pub fn inbox_named(memo: Data) -> Data {
                  let s = inbox.named(inbox_state(), ctx(0), deposit(memo))
                  let d: Data = s
                  d
                }

                pub fn inbox_valued(memo: Data) -> Data {
                  let s = inbox.valued(inbox_state(), ctx(0), deposit(memo))
                  let d: Data = s
                  d
                }

                pub fn kiosk_buy(price: kiosk_t.Oracle_State) -> Data {
                  let cfg = kiosk_t.Config { oracle: ForeignInstance { policy: pol, instance: inst }, max_age_ms: 60000 }
                  let s = kiosk.buy(kiosk_t.State { owner: own, sold: 0 }, cfg, price, 2, ctx(6000000))
                  let d: Data = s
                  d
                }

                pub fn tipper_tip(jar: tipper_t.Tips_State) -> Data {
                  let cfg = tipper_t.Config { jar: ForeignInstance { policy: jar_pol, instance: inst }, cap: 10000000 }
                  let f = Funds { policy: pol, self: inst, received: [], held: [], deposits: [] }
                  let s = tipper.tip(tipper_t.State { owner: own, tipped: 0, last_tag: #"00" }, cfg, jar, own, #"01", 2000000, ctx(2000000), f)
                  let d: Data = s
                  d
                }

                %LEAVES%
                pub fn q_init(params: q_t.Config) -> Data {
                  let s = q.init(params, ctx(0))
                  let d: Data = s
                  d
                }

                pub fn q_bump(params: q_t.Config) -> Data {
                  let s = q.bump(q_t.State { owner: own, fee: 0, tag: #"", a: 0, b: #"" }, params)
                  let d: Data = s
                  d
                }

                pub fn r3_c8p(params: c8p_t.Config) -> Data {
                  let s = c8p.init(params, ctx(0))
                  let d: Data = s
                  d
                }

                pub fn r3_c9d(params: c9d_t.Config) -> Data {
                  let s = c9d.init(params, ctx(0))
                  let d: Data = s
                  d
                }

                pub fn r3_c9f(params: c9f_t.Config) -> Data {
                  let s = c9f.init(params, ctx(0))
                  let d: Data = s
                  d
                }

                pub fn r3_c10s(params: c10s_t.Config) -> Data {
                  let s = c10s.init(params, False, ctx(0))
                  let d: Data = s
                  d
                }

                fn q3_state() -> q3_t.State {
                  q3_t.State { owner: own, fee: 0, tag: #"", pr: q3_t.Pq { a: 0, b: #"" }, xs: [] }
                }

                pub fn q3_match_enum(params: q3_t.Config) -> Data {
                  let d: Data = q3.match_enum(q3_state(), params)
                  d
                }

                pub fn q3_match_opt(params: q3_t.Config) -> Data {
                  let d: Data = q3.match_opt(q3_state(), params)
                  d
                }

                pub fn q3_match_opt_rec(params: q3_t.Config) -> Data {
                  let d: Data = q3.match_opt_rec(q3_state(), params)
                  d
                }

                pub fn q3_list_map(params: q3_t.Config) -> Data {
                  let d: Data = q3.list_map(q3_state(), params)
                  d
                }

                pub fn q3_list_fold(params: q3_t.Config) -> Data {
                  let d: Data = q3.list_fold(q3_state(), params)
                  d
                }

                pub fn q3_map_fold(params: q3_t.Config) -> Data {
                  let d: Data = q3.map_fold(q3_state(), params, ctx(0))
                  d
                }

                pub fn q3_via_if(params: q3_t.Config) -> Data {
                  let d: Data = q3.via_if(q3_state(), params, True)
                  d
                }

                pub fn r4_c11i(params: c11i_t.Config) -> Bool {
                  expect c11i.invariant__safe(c11i_t.State { owner: own, seen: 0 }, params)
                  True
                }

                pub fn r4_c11g(params: c11g_t.Config) -> Bool {
                  expect c11g.invariant__safe(c11g_t.State { owner: own, seen: 0 }, params)
                  True
                }

                // The state saves params.box exactly as the params hold it (the data compared, not the values).
                pub fn r4_c12w(params: c12w_t.Config) -> Bool {
                  let s = c12w.init(params, ctx(0))
                  let saved: Data = s.saved
                  let given: Data = params.box
                  expect saved == given
                  True
                }

                // The state's v is the read state's v as its datum holds it (wire order in, wire order out).
                pub fn r4_rv_copy(t: rv_t.SV_State) -> Bool {
                  let cfg = rv_t.Config { src: ForeignInstance { policy: jar_pol, instance: inst } }
                  let s = rv.copy_value(rv_t.State { owner: own, v: [] }, cfg, t)
                  let saved: Data = s.v
                  let given: Data = t.v
                  expect saved == given
                  True
                }

                pub fn rr_pick(t: rr_t.S_State) -> Data {
                  let cfg = rr_t.Config { src: ForeignInstance { policy: jar_pol, instance: inst } }
                  let s = rr.pick(rr_t.State { owner: own, tag: #"", n: 0 }, cfg, t)
                  let d: Data = s
                  d
                }

                pub fn rr_copy(t: rr_t.S_State) -> Data {
                  let cfg = rr_t.Config { src: ForeignInstance { policy: jar_pol, instance: inst } }
                  let s = rr.copy(rr_t.State { owner: own, tag: #"", n: 0 }, cfg, t)
                  let d: Data = s
                  d
                }

                fn pa_state() -> pa_t.State {
                  pa_t.State { owner: own, k: None, n: 0 }
                }

                pub fn pa_key_of(params: pa_t.Config) -> Data {
                  let d: Data = pa.key_of(pa_state(), params)
                  d
                }

                pub fn pa_same(params: pa_t.Config) -> Data {
                  let d: Data = pa.same(pa_state(), params)
                  d
                }

                pub fn pa_kind(params: pa_t.Config) -> Data {
                  let d: Data = pa.kind(pa_state(), params)
                  d
                }

                pub fn ra_look(t: ra_t.SA_State) -> Data {
                  let cfg = ra_t.Config { src: ForeignInstance { policy: jar_pol, instance: inst } }
                  let d: Data = ra.look(ra_t.State { owner: own, k: None }, cfg, t)
                  d
                }

                // Review r10 on #238 (C30): the state as its datum holds it.
                pub fn r11_mb_pick(s: mb_t.State) -> Data {
                  let d: Data = mb.pick(s)
                  d
                }

                pub fn p_init(params: p_t.Config) -> Data {
                  let s = p.init(params, ctx(0))
                  let d: Data = s
                  d
                }
                """.replace("%TIPS%", module(tips)).replace("%INBOX%", module(inbox)).replace("%KIOSK%", module(kiosk))
                .replace("%TIPPER%", module(tipper)).replace("%P%", module(p)).replace("%PA%", module(pa)).replace("%RA%", module(ra)).replace("%L%", module(l)).replace("%Q%", module(q)).replace("%K%", module(kk)).replace("%R3USE%", r3Uses(r3)).replace("%RR%", module(rr)).replace("%RV%", module(rv)).replace("%LEAVES%", leafProbes());
        dir = tmp.resolve("raw");
        JscV2AikenCompileTest.project(dir, concat(List.of(tips, inbox, kiosk, tipper, p, pa, sa, ra, l, q, src, rr, kk, sv, rv), r3.values()), Map.of("lib/raw/probes.ak", probes));
    }

    @org.junit.jupiter.api.AfterAll
    static void report() {
        System.out.println("[aiken] raw data: " + cases + " generated-function calls on raw data, " + refused + " refused as the JuLC side refuses them");
    }

    static String r3Uses(Map<String, JscV2.AikenLowered> r3) {
        var sb = new StringBuilder();
        r3.forEach((n, a) -> sb.append("use ").append(module(a)).append("/transitions as ").append(n.toLowerCase(java.util.Locale.ROOT)).append("\n")
                .append("use ").append(module(a)).append("/types as ").append(n.toLowerCase(java.util.Locale.ROOT)).append("_t\n"));
        return sb.toString();
    }

    static List<JscV2.AikenLowered> concat(List<JscV2.AikenLowered> a, java.util.Collection<JscV2.AikenLowered> b) {
        var out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    static String leafProbes() {
        var sb = new StringBuilder();
        var empty = new StringBuilder("kk_t.State { owner: own");
        LEAVES.keySet().forEach(n -> empty.append(", k").append(n.replace("_", "")).append(": []"));
        empty.append(" }");
        for (String n : LEAVES.keySet()) {
            sb.append("pub fn lkeep_").append(n).append("(memo: Data) -> Data {\n")
                    .append("  let s = kk.keep_").append(n).append("(").append(empty).append(", ctx(0), deposit(memo))\n")
                    .append("  let d: Data = s\n  d\n}\n\n");
        }
        for (String n : LEAVES.keySet()) {
            for (String f : List.of("take", "lov", "none"))
            sb.append("pub fn l").append(f.equals("take") ? "" : f).append("_").append(n).append("(memo: Data) -> Data {\n")
                    .append("  let s = l.").append(f).append("_").append(n).append("(l_t.State { owner: own, n: 0 }, ctx(0), deposit(memo))\n")
                    .append("  let d: Data = s\n  d\n}\n\n");
        }
        return sb.toString();
    }

    // ---- exported functions on JuLC's VM ---------------------------------------------------------------------------

    static Program fn(String name) {
        return PROGRAMS.computeIfAbsent(name, k -> {
            String code = (String) Json.object(JscV2AikenCompileTest.aiken.export(dir, "raw/probes", name, TraceLevel.SILENT)).get("compiledCode");
            byte[] cbor = HexFormat.of().parseHex(code);
            int head = switch (cbor[0] & 0xFF) {
                case 0x58 -> 2;
                case 0x59 -> 3;
                case 0x5A -> 5;
                default -> throw new IllegalStateException("not a CBOR byte string: " + code.substring(0, 8));
            };
            byte[] flat = new byte[cbor.length - head];
            System.arraycopy(cbor, head, flat, 0, flat.length);
            return UplcFlatDecoder.decodeProgram(flat);
        });
    }

    /** "ok" or "refused". */
    static String run(String fn, PlutusData arg) {
        Term t = Term.apply(fn(fn).term(), Term.const_(Constant.data(arg)));
        EvalResult r = VM.evaluate(Program.plutusV3(t));
        cases++;
        if (r instanceof EvalResult.Success) return "ok";
        refused++;
        return "refused";
    }

    /**
     * Each malformed input refused. Verdicts only: an exported program carries no traces on JuLC's VM, so the keys
     * ({@code #memo:}, {@code #read:}, {@code #params:}) are JscV2AikenReviewR1Test's (aiken check); each malformed input
     * here differs from its honest control, which is accepted, in one place.
     */
    static void refuses(String fn, Map<String, PlutusData> bad) {
        for (var e : bad.entrySet()) {
            String r = run(fn, e.getValue());
            assertTrue(r.startsWith("refused"), fn + ": " + e.getKey() + " must be refused, as the JuLC side refuses it: " + r);
        }
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static PlutusData c(int tag, PlutusData... fs) {
        return PlutusData.constr(tag, fs);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(BigInteger.valueOf(v));
    }

    static PlutusData b(byte[] v) {
        return PlutusData.bytes(v);
    }

    static byte[] fill(int n, int v) {
        byte[] x = new byte[n];
        java.util.Arrays.fill(x, (byte) v);
        return x;
    }

    static PlutusData pmap(PlutusData... kv) {
        var ps = new ArrayList<PlutusData.Pair>();
        for (int k = 0; k < kv.length; k += 2) ps.add(new PlutusData.Pair(kv[k], kv[k + 1]));
        return new PlutusData.MapData(ps);
    }

    static PlutusData plist(PlutusData... xs) {
        return new PlutusData.ListData(List.of(xs));
    }

    static PlutusData with(PlutusData x, int at, PlutusData v) {
        var fs = new ArrayList<>(((PlutusData.ConstrData) x).fields());
        fs.set(at, v);
        return new PlutusData.ConstrData(((PlutusData.ConstrData) x).tag(), fs);
    }

    static final byte[] TP = fill(28, 0x70);

    /** JscV2M2cHostileInputTest.badValues, as data. */
    static Map<String, PlutusData> badValues() {
        var m = new LinkedHashMap<String, PlutusData>();
        m.put("a Value that is an integer", i(1));
        m.put("a Value that is a list", plist());
        m.put("a Value with a zero quantity", pmap(b(TP), pmap(b(new byte[]{1}), i(0))));
        m.put("a Value with an empty token map", pmap(b(TP), pmap()));
        m.put("a Value with a 33-byte name", pmap(b(TP), pmap(b(new byte[33]), i(1))));
        m.put("a Value with a quantity of 2^127", pmap(b(TP), pmap(b(new byte[]{1}), PlutusData.integer(BigInteger.ONE.shiftLeft(127)))));
        m.put("a Value whose quantity is bytes", pmap(b(TP), pmap(b(new byte[]{1}), b(new byte[]{1}))));
        m.put("a Value of policies #0000 and #ff", pmap(b(new byte[]{0, 0}), pmap(b(new byte[]{1}), i(1)), b(new byte[]{(byte) 0xFF}),
                pmap(b(new byte[]{1}), i(1))));
        m.put("a Value with a 29-byte policy", pmap(b(fill(29, 0x70)), pmap(b(new byte[]{1}), i(1))));
        return m;
    }

    // ---- memos -----------------------------------------------------------------------------------------------------

    @Test
    void memos_thatAreNotTheActionsMemoType_areRefused() {
        byte[] a = fill(28, 0x11);
        var bad = new LinkedHashMap<String, PlutusData>();
        bad.put("a memo of tag 1", c(1, b(a), b(new byte[]{1})));
        bad.put("a memo with one field", c(0, b(a)));
        bad.put("a memo with three fields", c(0, b(a), b(new byte[]{1}), i(1)));
        bad.put("a memo whose key has 27 bytes", c(0, b(new byte[27]), b(new byte[]{1})));
        bad.put("a memo whose key has 29 bytes", c(0, b(new byte[29]), b(new byte[]{1})));
        bad.put("a memo with no fields", c(0));
        bad.put("a memo whose tag is an integer", c(0, b(a), i(1)));
        bad.put("a memo whose tag is a record", c(0, b(a), c(0)));
        refuses("tips_credit", bad);
        assertEquals("ok", run("tips_credit", c(0, b(a), b(new byte[]{1}))), "the honest memo");
    }

    @Test
    void inboxMemos_everyDecoderBranch_areRefused() {
        PlutusData reply = c(0, c(1, b(fill(28, 0x5C))), c(0, c(0, c(0, b(fill(28, 0x5D))))));
        PlutusData slip = c(0, c(0), c(1), c(0), plist(), pmap(), pmap(), reply);
        PlutusData k28 = b(fill(28, 0x11));
        var bad = new LinkedHashMap<String, PlutusData>();
        bad.put("a slip of tag 1", new PlutusData.ConstrData(1, ((PlutusData.ConstrData) slip).fields()));
        bad.put("a slip with six fields", new PlutusData.ConstrData(0, ((PlutusData.ConstrData) slip).fields().subList(0, 6)));
        var eight = new ArrayList<>(((PlutusData.ConstrData) slip).fields());
        eight.add(i(0));
        bad.put("a slip with eight fields", new PlutusData.ConstrData(0, eight));
        bad.put("a slip that is a map", pmap());
        bad.put("a Bool of tag 2", with(slip, 0, c(2)));
        bad.put("a Bool of tag 7", with(slip, 0, c(7)));
        bad.put("a True with a field", with(slip, 0, c(1, i(1))));
        bad.put("a False with a field", with(slip, 0, c(0, i(1))));
        bad.put("a Bool that is an integer", with(slip, 0, i(1)));
        bad.put("an Option of tag 3", with(slip, 1, c(3, i(5))));
        bad.put("a Some with two fields", with(slip, 1, c(0, i(5), i(6))));
        bad.put("a Some with no field", with(slip, 1, c(0)));
        bad.put("a None with a field", with(slip, 1, c(1, i(5))));
        bad.put("a Some of bytes", with(slip, 1, c(0, b(new byte[]{5}))));
        bad.put("an enum of tag 2", with(slip, 2, c(2)));
        bad.put("an enum of tag 5", with(slip, 2, c(5, i(1))));
        bad.put("a Plain with a field", with(slip, 2, c(0, i(1))));
        bad.put("a Bonus with no field", with(slip, 2, c(1)));
        bad.put("a Bonus with two fields", with(slip, 2, c(1, i(1), i(2))));
        bad.put("a List that is an integer", with(slip, 3, i(0)));
        bad.put("a List holding an integer", with(slip, 3, plist(i(1))));
        bad.put("a Map with a 27-byte key", with(slip, 4, pmap(b(new byte[27]), i(1))));
        bad.put("a Map with an integer key", with(slip, 4, pmap(i(1), i(1))));
        bad.put("a Map with a bytes value", with(slip, 4, pmap(k28, b(new byte[]{1}))));
        bad.put("a Map that is a list", with(slip, 4, plist()));
        badValues().forEach((k, v) -> bad.put(k + " (in the slip)", with(slip, 5, v)));
        bad.put("an Address of tag 1", with(slip, 6, new PlutusData.ConstrData(1, ((PlutusData.ConstrData) reply).fields())));
        bad.put("an Address whose payment hash has 27 bytes", with(slip, 6, with(reply, 0, c(1, b(new byte[27])))));
        bad.put("an Address whose payment credential has tag 2", with(slip, 6, with(reply, 0, c(2, b(fill(28, 0x5C))))));
        bad.put("an Address with a pointer", with(slip, 6, with(reply, 1, c(0, c(1, i(1), i(2), i(3))))));
        bad.put("an Address whose stake is of tag 3", with(slip, 6, with(reply, 1, c(3))));
        bad.put("an Address with one field", with(slip, 6, c(0, ((PlutusData.ConstrData) reply).fields().get(0))));
        refuses("inbox_post", bad);
        assertEquals("ok", run("inbox_post", slip), "the honest slip");

        refuses("inbox_keyed", Map.of("a 27-byte Key memo", b(new byte[27]), "an integer Key memo", i(1)));
        refuses("inbox_named", Map.of("an integer Bytes memo", i(1), "a Bytes memo that is a record", c(0)));
        refuses("inbox_valued", badValues());
        assertEquals("ok", run("inbox_keyed", k28), "an honest Key memo");
        assertEquals("ok", run("inbox_named", b(new byte[]{1, 2})), "an honest Bytes memo");
        assertEquals("ok", run("inbox_valued", pmap(b(TP), pmap(b(new byte[]{1}), i(1)))), "an honest Value memo");
    }

    // ---- every leaf, unread (review r1 on #236, I7) -----------------------------------------------------------------

    @Test
    void leavesOfAnotherKind_inPositionsNeverRead_areRefused() {
        PlutusData one = i(1), bytes = b(new byte[]{1}), k = b(fill(28, 0x11));
        // Each leaf type: honest data, and data whose Int or Bytes leaves are of another kind (Java's unIData/unBData fail).
        var honest = new LinkedHashMap<String, PlutusData>();
        var bad = new LinkedHashMap<String, Map<String, PlutusData>>();
        honest.put("int", one);
        bad.put("int", Map.of("an Int memo of bytes", bytes, "an Int memo that is a record", c(0)));
        honest.put("bytes", bytes);
        bad.put("bytes", Map.of("a Bytes memo of an integer (Inbox.named, I7)", one, "a Bytes memo that is a list", plist()));
        honest.put("opt_int", c(0, one));
        bad.put("opt_int", Map.of("a Some(Int) of bytes", c(0, bytes)));
        honest.put("opt_bytes", c(0, bytes));
        bad.put("opt_bytes", Map.of("a Some(Bytes) of an integer", c(0, one)));
        honest.put("rec", c(0, one, bytes));
        bad.put("rec", Map.of("a record's Int field of bytes", c(0, bytes, bytes), "a record's Bytes field of an integer", c(0, one, one)));
        honest.put("list_int", plist(one, i(2)));
        bad.put("list_int", Map.of("a List<Int> element of bytes", plist(one, bytes)));
        honest.put("list_bytes", plist(bytes));
        bad.put("list_bytes", Map.of("a List<Bytes> element of an integer", plist(bytes, one)));
        honest.put("map_int", pmap(k, one));
        bad.put("map_int", Map.of("a Map value Int of bytes", pmap(k, bytes)));
        honest.put("map_bytes", pmap(k, bytes));
        bad.put("map_bytes", Map.of("a Map value Bytes of an integer", pmap(k, one)));
        honest.put("enum", c(1, one, bytes));
        bad.put("enum", Map.of("a variant's Int field of bytes", c(1, bytes, bytes), "a variant's Bytes field of an integer", c(1, one, one)));
        var problems = new ArrayList<String>();
        for (String n : LEAVES.keySet()) {
            if (!run("l_" + n, honest.get(n)).equals("ok")) problems.add("the honest " + LEAVES.get(n) + " memo is refused");
            for (String f : List.of("l_", "llov_", "lnone_", "lkeep_")) {
                if (!run(f + n, honest.get(n)).equals("ok")) problems.add(f + ": the honest " + LEAVES.get(n) + " memo is refused");
                bad.get(n).forEach((what, d) -> {
                    if (run(f + n, d).equals("ok")) problems.add(f + ": " + what + " is accepted (the JuLC side refuses it)");
                });
            }
        }
        assertEquals(List.of(), problems);
    }

    // ---- read states -----------------------------------------------------------------------------------------------

    @Test
    void readStates_failingTheCheckedInputRules_areRefused() {
        byte[] pub = fill(28, 0x33);
        assertEquals("ok", run("kiosk_buy", c(0, b(pub), i(3_000_000), i(0))), "Kiosk's honest read state");
        refuses("kiosk_buy", Map.of("a state whose publisher has 27 bytes", c(0, b(new byte[27]), i(3_000_000), i(0))));
        // Tipper reads Tips' state, whose taken is a stored Value it never reads (review r1 C4 on the JuLC side).
        PlutusData jar = c(0, b(fill(28, 0x0A)), pmap(), pmap(), c(1));
        assertEquals("ok", run("tipper_tip", jar), "Tipper's honest read state");
        var bad = new LinkedHashMap<String, PlutusData>();
        badValues().forEach((k, v) -> bad.put(k + " (taken)", with(jar, 2, v)));
        refuses("tipper_tip", bad);
    }

    // ---- leaves read out of data nothing decoded (review r2 on #236, Fable M5) -------------------------------------

    @Test
    void paramsAndReadStateLeavesOfAnotherKind_readIntoTheState_areRefused() {
        PlutusData one = i(1), bytes = b(new byte[]{1});
        PlutusData params = c(0, one, bytes, c(0, i(2), b(new byte[]{3})));
        var badParams = new LinkedHashMap<String, PlutusData>();
        badParams.put("a fee (Int) of bytes", with(params, 0, bytes));
        badParams.put("a tag (Bytes) of an integer", with(params, 1, one));
        badParams.put("a nested pr.a (Int) of bytes", with(params, 2, c(0, bytes, b(new byte[]{3}))));
        badParams.put("a nested pr.b (Bytes) of an integer", with(params, 2, c(0, i(2), one)));
        var problems = new ArrayList<String>();
        for (String fn : List.of("q_init", "q_bump")) {
            if (!run(fn, params).equals("ok")) problems.add(fn + ": the honest params are refused");
            badParams.forEach((what, d) -> {
                if (run(fn, d).equals("ok")) problems.add(fn + ": " + what + " is accepted (the Java lowering's accessor fails)");
            });
        }
        PlutusData t = c(0, b(fill(28, 0x0A)), b(new byte[]{4}), i(9), c(1));
        if (!run("rr_copy", t).equals("ok")) problems.add("rr_copy: the honest read state is refused");
        if (run("rr_copy", with(t, 1, i(4))).equals("ok")) problems.add("rr_copy: a read state's tag (Bytes) of an integer is accepted");
        if (run("rr_copy", with(t, 2, b(new byte[]{9}))).equals("ok")) problems.add("rr_copy: a read state's n (Int) of bytes is accepted");
        assertEquals(List.of(), problems);
    }

    @Test
    void routesPastPerReadChecks_patternsSelectionsHelpersLambdasAndBranches_areRefused() {
        // Review r3 on #236 (Codex C8-C10): with the params and read states decoded in full at entry, every route sees
        // checked data. Each honest deployment is accepted; each leaf of another kind is refused (JuLC refuses each too:
        // its accessor runs where the field is read, or at the const's declaration for C10).
        PlutusData one = i(1), b1 = b(new byte[]{1}), b4 = b(new byte[]{4});
        var problems = new ArrayList<String>();
        java.util.function.BiConsumer<String, Map<String, PlutusData>> verdicts = (fn, cases) -> cases.forEach((what, d) -> {
            boolean honest = what.startsWith("honest");
            if (run(fn, d).equals("ok") != honest) problems.add(fn + ": " + what + (honest ? " is refused" : " is accepted (JuLC refuses it)"));
        });
        PlutusData pack = c(0, i(9), b4);
        var c8 = new LinkedHashMap<String, PlutusData>();
        c8.put("honest", c(0, pack));
        c8.put("a pattern-bound n (Int) of bytes", c(0, c(0, b4, b4)));
        c8.put("a pattern-bound tag (Bytes) of an integer", c(0, c(0, i(9), i(9))));
        verdicts.accept("r3_c8p", c8);
        PlutusData row = c(0, one, b1);
        PlutusData d9 = c(0, pack, c(0, row), c(1), c(0, i(2), b(new byte[]{2})), i(7));
        var c9 = new LinkedHashMap<String, PlutusData>();
        c9.put("honest, choice Some, first None", d9);
        c9.put("honest, choice None, first Some", with(with(d9, 1, c(1)), 2, c(0, row)));
        c9.put("a pattern-bound n of bytes", with(d9, 0, c(0, b4, b4)));
        c9.put("Some(v)'s v.a of bytes", with(d9, 1, c(0, c(0, b1, b1))));
        c9.put("Some(v)'s v.b of an integer", with(d9, 1, c(0, c(0, one, one))));
        c9.put("first ?? other selecting other, other.b of an integer", with(d9, 3, c(0, i(2), i(2))));
        c9.put("first ?? other selecting first, first.a of bytes", with(d9, 2, c(0, c(0, b1, b1))));
        verdicts.accept("r3_c9d", c9);
        PlutusData df = c(0, row, plist(row), c(0, i(3), b(new byte[]{3})), c(0, i(4), b4));
        var cf = new LinkedHashMap<String, PlutusData>();
        cf.put("honest, rows not empty", df);
        cf.put("honest, rows empty", with(df, 1, plist()));
        cf.put("rows.map(r => r.a) over an a of bytes", with(df, 1, plist(c(0, b1, b1))));
        cf.put("rows.map(r => r.b) over a b of an integer", with(df, 1, plist(c(0, one, one))));
        cf.put("wrap(params.row) over row.a of bytes", with(df, 0, c(0, b1, b1)));
        cf.put("carry(params.second).b of an integer", with(df, 2, c(0, i(3), i(3))));
        cf.put("if-selected third.a of bytes", with(df, 3, c(0, b4, b4)));
        cf.put("if-selected row.b of an integer (rows empty)", with(with(df, 1, plist()), 0, c(0, one, one)));
        verdicts.accept("r3_c9f", cf);
        var c10 = new LinkedHashMap<String, PlutusData>();
        c10.put("honest", c(0, i(5), b1));
        c10.put("a fee of bytes, read only in a branch not taken", c(0, b1, b1));
        c10.put("a tag of an integer, read only in a branch not taken", c(0, i(5), i(5)));
        verdicts.accept("r3_c10s", c10);
        PlutusData t = c(0, b(fill(28, 0x0A)), b4, i(9), c(0, i(5)));
        var pick = new LinkedHashMap<String, PlutusData>();
        pick.put("honest Some", t);
        pick.put("honest None", with(t, 3, c(1)));
        pick.put("a read state's pattern-bound Some(v) of bytes", with(t, 3, c(0, b1)));
        verdicts.accept("rr_pick", pick);
        assertEquals(List.of(), problems);
    }

    @Test
    void aMatchBindingAStoredValue_readsItWhateverTheList() {
        // Review r10 on #238 (Codex C30): `!xs.contains(match t { Pack { v } => Pack { v }, Blank => Blank })`. JuLC
        // evaluates the argument first, its bound field through ValueAdapter.fromWire, so a stored Value it cannot make
        // canonical is refused even when xs is empty (the composed validators are compared on #238's
        // AikenMatchBoxDifferentialTest). The emitter computes the match before list.any.
        PlutusData blank = c(1);
        java.util.function.Function<PlutusData, PlutusData> pack = v -> c(0, v);
        PlutusData empty = pmap(), one = pmap(b(new byte[0]), pmap(b(new byte[0]), i(1)));
        PlutusData zero = pmap(b(new byte[0]), pmap(b(new byte[0]), i(0))), noTokens = pmap(b(TP), pmap());
        var cases = new LinkedHashMap<String, Boolean>();
        var states = new LinkedHashMap<String, PlutusData>();
        for (var xs : Map.of("xs = []", plist(), "xs = [Blank]", plist(blank)).entrySet()) {
            states.put("Blank, " + xs.getKey(), c(0, blank, xs.getValue()));
            cases.put("Blank, " + xs.getKey(), xs.getKey().equals("xs = []"));   // Blank in [Blank]: found
            states.put("Pack {}, " + xs.getKey(), c(0, pack.apply(empty), xs.getValue()));
            cases.put("Pack {}, " + xs.getKey(), true);
            states.put("Pack {\"\": 1}, " + xs.getKey(), c(0, pack.apply(one), xs.getValue()));
            cases.put("Pack {\"\": 1}, " + xs.getKey(), true);
            states.put("Pack {\"\": 0}, " + xs.getKey(), c(0, pack.apply(zero), xs.getValue()));
            cases.put("Pack {\"\": 0}, " + xs.getKey(), false);
            states.put("Pack {TP: {}}, " + xs.getKey(), c(0, pack.apply(noTokens), xs.getValue()));
            cases.put("Pack {TP: {}}, " + xs.getKey(), false);
        }
        // Found: the require refuses (the control on a populated list).
        states.put("Pack {\"\": 1}, xs = [Pack {\"\": 1}]", c(0, pack.apply(one), plist(pack.apply(one))));
        cases.put("Pack {\"\": 1}, xs = [Pack {\"\": 1}]", false);
        var problems = new ArrayList<String>();
        cases.forEach((what, ok) -> {
            if (run("r11_mb_pick", states.get(what)).equals("ok") != ok) problems.add(what + (ok ? " is refused" : " is accepted (JuLC refuses it)"));
        });
        assertEquals(List.of(), problems);
    }

    @Test
    void fablesSevenShapes_areRefused() {
        // Review r3 on #236 (Fable): each shape on honest params (accepted) and on params with the leaf it reads of another
        // kind (refused, as JuLC refuses it: scratchpad fr3/julc-q3.out).
        PlutusData[] g = {i(5), c(0, i(1), b(new byte[]{1})), c(1, i(2), b(new byte[]{2})), c(0, i(3)), plist(i(4)),
                pmap(b(new byte[]{5}), i(6)), c(0, c(0, i(1), b(new byte[]{1})))};
        java.util.function.BiFunction<Integer, PlutusData, PlutusData> with = (at, v) -> {
            var x = g.clone();
            x[at] = v;
            return c(0, x);
        };
        var cases = new LinkedHashMap<String, PlutusData>();
        cases.put("q3_match_enum", with.apply(2, c(1, b(new byte[]{2}), i(2))));
        cases.put("q3_match_opt", with.apply(3, c(0, b(new byte[]{3}))));
        cases.put("q3_match_opt_rec", with.apply(6, c(0, c(0, b(new byte[]{1}), i(1)))));
        cases.put("q3_list_map", with.apply(4, plist(b(new byte[]{4}))));
        cases.put("q3_list_fold", with.apply(4, plist(b(new byte[]{4}))));
        cases.put("q3_map_fold", with.apply(5, pmap(b(new byte[]{5}), b(new byte[]{6}))));
        cases.put("q3_via_if", with.apply(1, c(0, b(new byte[]{1}), i(1))));
        var problems = new ArrayList<String>();
        cases.forEach((fn, bad) -> {
            if (!run(fn, c(0, g)).equals("ok")) problems.add(fn + ": the honest params are refused");
            if (run(fn, bad).equals("ok")) problems.add(fn + ": the targeted params are accepted (JuLC refuses them)");
        });
        assertEquals(List.of(), problems);
    }

    @Test
    void round4_invariantsReadCheckedParams_andRecordsHoldingAValueAreCopiedAsTheyAre() {
        // Review r4 on #236. C11: an invariant reading an Int and a Bytes params field refuses either of another kind (JuLC's
        // accessor fails), accepts the honest params and one whose never-read field is of another kind. C12: a params
        // record holding a Value (token names in wire order, or reversed) is copied into the state as the params hold it,
        // as JuLC copies it; so is a read state's record forwarded as a datum.
        PlutusData b1 = b(new byte[]{1}), b4 = b(new byte[]{4});
        var problems = new ArrayList<String>();
        java.util.function.BiConsumer<String, Map<String, PlutusData>> verdicts = (fn, cases) -> cases.forEach((what, d) -> {
            boolean honest = what.startsWith("honest") || what.startsWith("accepted");
            if (run(fn, d).equals("ok") != honest) problems.add(fn + ": " + what + (honest ? " is refused" : " is accepted (JuLC refuses it)"));
        });
        for (String fn : List.of("r4_c11i", "r4_c11g")) {
            var inv = new LinkedHashMap<String, PlutusData>();
            inv.put("honest", c(0, i(5), b1, i(0)));
            inv.put("a fee (Int) of bytes", c(0, b4, b1, i(0)));
            inv.put("a tag (Bytes) of an integer", c(0, i(5), i(9), i(0)));
            inv.put("accepted: never, never read, of bytes", c(0, i(5), b1, b4));
            verdicts.accept(fn, inv);
        }
        assertEquals("refused", run("r4_c11g", c(0, i(0), b1, i(0))), "C11g: a zero fee breaks the invariant");
        byte[] tp = fill(28, 0x70);
        PlutusData wire = pmap(b(tp), pmap(b(new byte[]{1}), i(1), b(new byte[]{2}), i(2)));
        PlutusData raw = pmap(b(tp), pmap(b(new byte[]{2}), i(2), b(new byte[]{1}), i(1)));
        var box = new LinkedHashMap<String, PlutusData>();
        box.put("honest: a box with its names in wire order, copied as it is", c(0, c(0, wire)));
        box.put("honest: a box with its names reversed, copied as it is", c(0, c(0, raw)));
        verdicts.accept("r4_c12w", box);
        // Fable: an honest multi-asset Value (names in wire order: shorter first) copied out of a read state keeps it.
        PlutusData multi = pmap(b(tp), pmap(b(new byte[]{2}), i(2), b(new byte[]{1, 1}), i(1)));
        verdicts.accept("r4_rv_copy", Map.of("honest: a read multi-asset Value in wire order, copied as it is", c(0, b(fill(28, 0x0A)), multi)));
        assertEquals(List.of(), problems);
        // A read state's record cannot be copied whole: the reader's state holds its own types only, and a foreign record
        // is no send datum (ADR-0018 D5), so a read Value is reached only through its field (made canonical on both sides).
        var m6 = JscModules.of(Map.of("t/raw/SB.jsc", SB, "t/raw/RB.jsc", RB));
        var e = assertThrows(org.julclang.state.dsl.JscException.class, () -> JscV2.lowerAiken(RB, "RB.jsc", "t/raw/RB.jsc", m6, JavaLibraries.NONE));
        assertTrue(e.getMessage().contains("SB.Box cannot be a send's datum"), e.getMessage());
    }

    @Test
    void aFnCannotReachTheParams() {
        // Review r4 on #236 (Codex's fncapture): a fn body has no params to read (JSC0433), so no route starts there.
        var e = assertThrows(org.julclang.state.dsl.JscException.class, () -> JscV2.lowerAiken("""
                jsc 1
                package t.raw
                contract Fc {
                  params { fee: Int }
                  state { owner: Key, seen: Int }
                  fn read(): Int = params.fee
                  init() { return { owner: caller, seen: read() } }
                }
                """, "Fc.jsc"));
        assertTrue(e.getMessage().contains("params is not available in a fn"), e.getMessage());
    }

    @Test
    void malformedFieldsNeverRead_areRefusedAtEntry_aDeliberateDifference() {
        // Review r3 on #236: stricter than JuLC by design (I2's safe direction; an I8 exception for malformed deployment
        // inputs only). Each params field a method reads is decoded in full: q_bump reads pr (for pr.a and pr.b), so a
        // trailing field in pr is refused (JuLC's accessors read a and b only). A field never read is not decoded, so a
        // trailing params field passes, as in JuLC. A read state is decoded in full.
        PlutusData params = c(0, i(1), b(new byte[]{1}), c(0, i(2), b(new byte[]{3})));
        assertEquals("ok", run("q_bump", params), "the honest params");
        assertEquals("refused", run("q_bump", with(params, 2, c(0, i(2), b(new byte[]{3}), i(9)))), "a trailing field in pr, which q_bump reads");
        assertEquals("ok", run("q_bump", c(0, i(1), b(new byte[]{1}), c(0, i(2), b(new byte[]{3})), i(9))), "a trailing params field, never read");
        PlutusData t = c(0, b(fill(28, 0x0A)), b(new byte[]{4}), i(9), c(0, b(new byte[]{1})));
        assertEquals("refused", run("rr_copy", t), "a read state's o, never read by copy, of another kind");
    }

    // ---- params (M1) -----------------------------------------------------------------------------------------------

    /** AddressAdapter.addressData's verdict, by its body (tags and field counts on the data). */
    static boolean addressOk(PlutusData a) {
        return a instanceof PlutusData.ConstrData ac && ac.tag() == 0 && ac.fields().size() == 2 && credentialOk(ac.fields().get(0))
                && stakeOk(ac.fields().get(1));
    }

    static boolean credentialOk(PlutusData c) {
        return c instanceof PlutusData.ConstrData cc && (cc.tag() == 0 || cc.tag() == 1) && cc.fields().size() == 1
                && cc.fields().get(0) instanceof PlutusData.BytesData h && h.value().length == 28;
    }

    static boolean stakeOk(PlutusData s) {
        if (!(s instanceof PlutusData.ConstrData sc)) return false;
        if (sc.tag() == 1) return sc.fields().isEmpty();
        return sc.tag() == 0 && sc.fields().size() == 1 && sc.fields().get(0) instanceof PlutusData.ConstrData h && h.tag() == 0
                && h.fields().size() == 1 && credentialOk(h.fields().get(0));
    }

    @Test
    void params_areDecidedOnTheData_asJulcDecidesThem() {
        PlutusData h = b(fill(28, 0x44));
        PlutusData admin = b(fill(28, 0x55));
        var treasuries = new LinkedHashMap<String, PlutusData>();
        treasuries.put("the ledger's enterprise address", c(0, c(0, h), c(1)));
        treasuries.put("a staked script address", c(0, c(1, h), c(0, c(0, c(0, h)))));
        treasuries.put("an address of tag 5 (Fable M1)", c(5, c(0, h), c(1)));
        treasuries.put("a credential of tag 9 with two fields, a None with a field, a third field", c(0, c(9, h, i(1)), c(1, i(3)), i(9)));
        treasuries.put("a credential of tag 2", c(0, c(2, h), c(1)));
        treasuries.put("a credential with two fields", c(0, c(1, h, i(5)), c(1)));
        treasuries.put("a None with a field", c(0, c(0, h), c(1, i(3))));
        treasuries.put("a Some with two fields", c(0, c(0, h), c(0, c(0, c(0, h)), i(1))));
        treasuries.put("a pointer", c(0, c(0, h), c(0, c(1, i(1), i(2), i(3)))));
        treasuries.put("a staking hash of tag 2", c(0, c(0, h), c(0, c(2, c(0, h)))));
        treasuries.put("a one-byte payment hash", c(0, c(0, b(new byte[]{1})), c(1)));
        treasuries.put("an address with one field", c(0, c(0, h)));
        int accepted = 0;
        for (var e : treasuries.entrySet()) {
            boolean julc = addressOk(e.getValue());
            String r = run("p_init", c(0, e.getValue(), admin));
            assertEquals(julc ? "ok" : "refused", r.startsWith("ok") ? "ok" : "refused", e.getKey() + ": " + r);
            if (julc) accepted++;
        }
        assertEquals(2, accepted);
        String shortAdmin = run("p_init", c(0, c(0, c(0, h), c(1)), b(new byte[27])));
        assertTrue(shortAdmin.startsWith("refused"), "a 27-byte admin: " + shortAdmin);
    }

    // ---- params and read-state addresses (#236, the author's address helpers) ---------------------------------------

    /**
     * An action's params addresses and credential are decoded in full where the action reads them (checkParams,
     * {@code jaddr.address_from_data} / {@code credential_from_data} with the #params: key), before any address helper
     * sees them: so the helpers only ever read checked addresses here. The verdicts JuLC gives (AddressAdapter as JuLC
     * compiles it, julc-state-aiken's AddressParityTest on the same shapes) are noted per row: where JuLC refuses, Aiken
     * refuses; where JuLC accepts a malformed deployment input (an address's tag never read, a trailing field, a
     * Constr 2 [] staking part), Aiken refuses at entry, the deliberate difference of
     * {@code malformedFieldsNeverRead_areRefusedAtEntry_aDeliberateDifference} (I2's safe direction).
     */
    @Test
    void paramsAddressesReadInActions_areDecodedBeforeTheHelpersReadThem() {
        PlutusData h = b(fill(28, 0x44));
        PlutusData key = c(0, h), honest = c(0, key, c(1));
        java.util.function.BiFunction<PlutusData, PlutusData, PlutusData> params = (t, o) -> c(0, t, o, key);
        assertEquals("ok", run("pa_key_of", params.apply(honest, honest)), "the ledger's address");
        assertEquals("ok", run("pa_same", params.apply(honest, honest)), "the same address");
        assertEquals("ok", run("pa_kind", c(0, honest, honest, c(1, h))), "a script credential");
        var keyOf = new LinkedHashMap<String, PlutusData>();
        keyOf.put("an address of tag 5 (JuLC: accepts, its tag never read)", params.apply(c(5, key, c(1)), honest));
        keyOf.put("a credential's trailing field (JuLC: accepts)", params.apply(c(0, c(0, h, i(1)), c(1)), honest));
        keyOf.put("a credential of tag 7 (JuLC: refuses, no branch)", params.apply(c(0, c(7, h), c(1)), honest));
        keyOf.put("a script hash that is no bytes (JuLC: refuses, decoded)", params.apply(c(0, c(1, i(5)), c(1)), honest));
        refuses("pa_key_of", keyOf);
        PlutusData odd = c(0, c(7, h), c(1));
        var same = new LinkedHashMap<String, PlutusData>();
        same.put("two equal data with a credential of tag 7 (JuLC: refuses)", params.apply(odd, odd));
        same.put("Constr 2 [] against None (JuLC: accepts, not present and empty)", params.apply(c(0, key, c(2)), honest));
        same.put("a pointer whose slot is bytes, against a hash (JuLC: refuses, decoded)",
                params.apply(c(0, key, c(0, c(1, h, i(2), i(3)))), c(0, key, c(0, c(0, key)))));
        refuses("pa_same", same);
        var kind = new LinkedHashMap<String, PlutusData>();
        kind.put("a guard of tag 7 (JuLC: refuses, no branch)", c(0, honest, honest, c(7, h)));
        kind.put("a guard key whose hash is no bytes (JuLC: refuses, decoded in its branch)", c(0, honest, honest, c(0, i(5))));
        refuses("pa_kind", kind);
    }

    /**
     * A read state's address is checked before it is read (#read:, AddressAdapter.addressOk's rule on both sides), so a
     * malformed one never reaches paymentKey: refused by both, whatever paymentKey would make of it.
     */
    @Test
    void readStateAddresses_areCheckedBeforeTheyAreRead() {
        PlutusData h = b(fill(28, 0x44));
        PlutusData owner = b(fill(28, 0x0A));
        assertEquals("ok", run("ra_look", c(0, owner, c(0, c(0, h), c(1)))), "the ledger's address");
        var bad = new LinkedHashMap<String, PlutusData>();
        bad.put("an address of tag 5 (paymentKey would accept it)", c(0, owner, c(5, c(0, h), c(1))));
        bad.put("a credential of tag 7", c(0, owner, c(0, c(7, h), c(1))));
        bad.put("a credential with a trailing field (paymentKey would accept it)", c(0, owner, c(0, c(0, h, i(1)), c(1))));
        bad.put("a None with a field", c(0, owner, c(0, c(0, h), c(1, i(3)))));
        refuses("ra_look", bad);
    }
}
