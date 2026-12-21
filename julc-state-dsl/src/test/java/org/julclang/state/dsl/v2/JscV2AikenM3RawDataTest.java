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

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.b;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.c;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.fill;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.i;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.plist;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.pmap;
import static org.julclang.state.dsl.v2.JscV2AikenRawDataTest.with;

/**
 * ADR-0026 M3: the generated transitions on raw data at M3's new input positions (as {@link JscV2AikenRawDataTest} does
 * for M2's): each applied as data to the generated function ({@code aiken export}, which checks no argument) and run on
 * JuLC's VM.
 * <ul>
 *   <li>The prior state of an init migrate: another contract's datum (the previous version's), a checked input decoded
 *       in full at entry (#old:), as a read state is: each leaf of another kind, a short key, a wrong option tag refused,
 *       as JuLC's accessors and its checked-input rule refuse them.</li>
 *   <li>The purposes' arguments, the ledger's data (the script context): a certificate, decoded as joust/ledger's
 *       TxCert, whose deposit and refund are {@code Option<Int>} as JuLC's (Some from protocol version 10 on, review F19
 *       on #226; a non-option refused), each verdict the interpreter's;
 *       a voter and a governance action id read by position and by field; a withdrawal's amount and sends; a proposal's
 *       nested action (a Rational, a LedgerMap).</li>
 *   <li>The same contract's datums (an owned object, the shared state, a move's destination, an admitted object): read
 *       as the M1 and M2 input state is, trusted (this contract's validator wrote them; the processor's validator decodes
 *       its Holding). The honest data is accepted and computes JuLC's result.</li>
 * </ul>
 */
class JscV2AikenM3RawDataTest {

    static final String V1 = """
            jsc 1
            package t.m3raw

            contract V1 {
              state { owner: Key, n: Int, tag: Bytes, o: Option<Int>, next: Bytes }
              init() { return { owner: caller, n: 0, tag: #00, o: None, next: # } }
              destroy upgrade() only owner migrates to next { }
            }
            """;

    static final String V2 = """
            jsc 1
            package t.m3raw

            import contract { V1 } from "./V1.jsc"

            contract V2 {
              params { previous: Hash }
              state { owner: Key, n: Int, tag: Bytes, o: Int }
              init() { return { owner: caller, n: 0, tag: #00, o: 0 } }
              init migrate from params.previous(old: V1.State) {
                return { owner: old.owner, n: old.n + 1, tag: old.tag, o: old.o ?? 7 }
              }
            }
            """;

    static final String G = """
            jsc 1
            package t.m3raw

            contract G {
              params { pool: Key, banned: Bytes, gov: Credential }
              state { owner: Key }
              init() { return { owner: caller } }

              withdraw take(amount: Int, to: Key) authorized params.gov {
                send(wallet(to), Value.lovelace(amount))
              }

              certify cert(c: TxCert) authorized params.gov {
                return match c {
                  RegStaking { credential, deposit } => credential == params.gov && (deposit ?? 0) == 5,
                  UnRegStaking { refund } => match refund { Some(r) => r == 7, None => false },
                  DelegStaking { delegatee } => match delegatee {
                    Stake { poolId } => poolId == params.pool,
                    _ => false
                  },
                  _ => false
                }
              }

              vote judge(voter: Voter, action: GovernanceActionId, choice: Vote) authorized params.gov {
                const drep = match voter { DRepVoter => true, _ => false }
                return drep && action.txId != params.banned && action.govActionIx < 3 && match choice { VoteYes => true, _ => false }
              }

              propose rail(p: ProposalProcedure) {
                return p.deposit > 0 && recent(ids(ancestor(p.governanceAction))) && match p.governanceAction {
                  UpdateCommittee { newQuorum } => newQuorum.numerator * 2 > newQuorum.denominator,
                  TreasuryWithdrawals { withdrawals } => withdrawals.fold(0, (acc, k, v) => acc + v) <= 100,
                  _ => true
                }
              }

              // Review C2 on #243: helpers taking and returning nested ledger types (Option, List of GovernanceActionId).
              fn ancestor(a: GovernanceAction): Option<GovernanceActionId> = match a {
                ParameterChange { id } => id,
                HardForkInitiation { id } => id,
                NoConfidence { id } => id,
                UpdateCommittee { id } => id,
                NewConstitution { id } => id,
                _ => None
              }
              fn ids(o: Option<GovernanceActionId>): List<GovernanceActionId> = match o { Some(x) => [x], None => [] }
              fn recent(xs: List<GovernanceActionId>): Bool = xs.all(x => x.govActionIx < 5)

              // Review C9 on #243: a credential and an option compared as JuLC reads them (a program with ledger reads).
              view sameCred(a: Credential, b: Credential): Bool = a == b
              view noScript(o: Option<Key>): Bool = o == None
              // Review C10 on #243: an accepting wildcard over a ledger enum (the boundary decode refuses unknown tags).
              fn approves(v: Vote): Bool = match v { VoteNo => false, _ => true }
            }
            """;

    static final String O = """
            jsc 1
            package t.m3raw

            contract O {
              state { owner: Key, seats: Int }
              owned Seat { owner: Key, level: Int }

              init() { return { owner: caller, seats: 0 } }

              owned init Seat.issue(f: shared, lv: Int) {
                require(f.seats < 10, "the house is full")
                return { owner: caller, level: lv + f.seats }
              }

              owned action Seat.raise(to: into, by: Int) only owner {
                return { ...state, level: level + by + to.seats }
              }

              action take(id: Bytes, s: Seat) admits Seat {
                return { ...state, seats: seats + s.level }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

    /**
     * Review r10 on #238 (Codex C30) in an M3 shape: an owned object holding a Ticket that binds a Value, matched as
     * structural contains's argument in an owned action. JuLC computes the argument first (its field through
     * ValueAdapter.fromWire); the emitter must compute the match before list.any, whatever the list.
     */
    static final String OM = """
            jsc 1
            package t.m3raw

            enum Ticket { Pack { v: Value }, Blank }

            contract Om {
              state { owner: Key, boxes: Int }
              owned Box { owner: Key, t: Ticket, xs: List<Ticket> }

              init() { return { owner: caller, boxes: 0 } }

              owned init Box.make() {
                return { owner: caller, t: Blank, xs: [] }
              }

              owned action Box.pick() only owner {
                require(!xs.contains(match t {
                  Pack { v } => Pack { v },
                  Blank => Blank
                }), "found")
                return state
              }

              owned destroy Box.close() only owner {
                pay(owner, balance)
              }
            }
            """;

    @TempDir
    static Path tmp;

    /**
     * The coordinator's decision 1: every leaf kind of an own state copied out of each trusted position (the shared
     * state, a move's destination, an admitted object, an owned method's object) into the result, where Aiken's
     * optimiser would fold the leaf's unpacking against the data the result is built from.
     */
    static final String P = """
            jsc 1
            package t.m3raw

            contract P {
              state { owner: Key, tag: Bytes, seats: Int, live: Bool, note: Option<Int>, xs: List<Int> }
              owned Seat { owner: Key, tag: Bytes, level: Int, live: Bool, note: Option<Int>, xs: List<Int> }

              init() { return { owner: caller, tag: utf8(""), seats: 0, live: true, note: None, xs: [] } }

              owned init Seat.issue(f: shared) {
                return { owner: f.owner, tag: f.tag, level: f.seats, live: f.live, note: f.note, xs: f.xs }
              }

              owned action Seat.raise(to: into) only owner {
                return { owner: to.owner, tag: to.tag, level: to.seats, live: to.live, note: to.note, xs: to.xs }
              }

              owned action Seat.keep() only owner {
                return { ...state, level: level + 1 }
              }

              action take(id: Bytes, s: Seat) admits Seat {
                return { owner: s.owner, tag: s.tag, seats: s.level, live: s.live, note: s.note, xs: s.xs }
              }

              action donate(k: Int) batched {
                return { ...state, seats: seats + k }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

    /**
     * The coordinator's strict-loops check: each walk over a list or map (any, all, find, contains, a map's
     * any/all/get/has), on a state whose element after the walk's stopping point is malformed. The walks run on the
     * contract's state, which nothing decodes at entry, so they meet the malformed element as the loop leaves it.
     */
    /**
     * Review R8 on #243: an owned type and a state holding the richer kinds (an enum with fields, a list of records, a
     * Map, an Address, a Value, an Option&lt;Key&gt;, a Credential), copied whole out of every position.
     */
    static final String R = """
            jsc 1
            package t.m3raw

            contract R(maxDatumBytes = 4096) {
              enum Tier { Low, Mid { boost: Int }, High { who: Key, extra: Option<Int> } }
              type Note = { text: Bytes, by: Key }
              state { owner: Key, seats: Int, tier: Tier, notes: List<Note>, m: Map<Bytes, Int>, where: Address, pot: Value, who: Option<Key>, cr: Credential }
              owned Seat { owner: Key, level: Int, tier: Tier, notes: List<Note>, m: Map<Bytes, Int>, where: Address, pot: Value, who: Option<Key>, cr: Credential }

              init(where: Address, cr: Credential) { return { owner: caller, seats: 0, tier: Low, notes: [], m: Map.empty(), where, pot: Value.none(), who: None, cr } }

              owned init Seat.issue(f: shared) {
                return { owner: f.owner, level: f.seats, tier: f.tier, notes: f.notes, m: f.m, where: f.where, pot: f.pot, who: f.who, cr: f.cr }
              }

              owned action Seat.raise(to: into) only owner {
                return { owner: to.owner, level: to.seats, tier: to.tier, notes: to.notes, m: to.m, where: to.where, pot: to.pot, who: to.who, cr: to.cr }
              }

              owned action Seat.keep() only owner {
                return { ...state, level: level + 1 }
              }

              action take(id: Bytes, seat: Seat) admits Seat {
                return { owner: seat.owner, seats: seat.level, tier: seat.tier, notes: seat.notes, m: seat.m, where: seat.where, pot: seat.pot, who: seat.who, cr: seat.cr }
              }

              action bump() open {
                return { ...state, seats: seats + 1 }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

    static final String Q = """
            jsc 1
            package t.m3raw

            contract Q {
              state { owner: Key, n: Int, xs: List<Int>, m: Map<Bytes, Int> }

              init() { return { owner: caller, n: 0, xs: [], m: Map.empty() } }

              action anyx() { return { ...state, n: xs.any(x => x > 0) ? 1 : 0 } }

              action allx() { return { ...state, n: xs.all(x => x > 5) ? 1 : 0 } }

              action findx() { return { ...state, n: xs.find(x => x > 0) ?? 9 } }

              action hasx() { return { ...state, n: xs.contains(1) ? 1 : 0 } }

              action anym() { return { ...state, n: m.any((k, v) => v > 0) ? 1 : 0 } }

              action allm() { return { ...state, n: m.all((k, v) => v > 5) ? 1 : 0 } }

              action getm() { return { ...state, n: m.get(#01) ?? 9 } }

              action hasm() { return { ...state, n: m.has(#01) ? 1 : 0 } }
            }
            """;

    @BeforeAll
    static void project() throws Exception {
        JscV2AikenCompileTest.compiler();
        var mods = JscModules.of(Map.of("t/m3raw/V1.jsc", V1, "t/m3raw/V2.jsc", V2));
        var v1 = JscV2.lowerAiken(V1, "V1.jsc", "t/m3raw/V1.jsc", mods, JavaLibraries.NONE);
        var v2 = JscV2.lowerAiken(V2, "V2.jsc", "t/m3raw/V2.jsc", mods, JavaLibraries.NONE);
        var g = JscV2.lowerAiken(G, "G.jsc");
        var o = JscV2.lowerAiken(O, "O.jsc");
        var pc = JscV2.lowerAiken(P, "P.jsc");
        var qc = JscV2.lowerAiken(Q, "Q.jsc");
        var rc = JscV2.lowerAiken(R, "R.jsc");
        var om = JscV2.lowerAiken(OM, "Om.jsc");
        String probes = """
                use cardano/address as caddr
                use cardano/governance.{GovernanceActionId, Vote, Voter}
                use joust/context.{Ctx}
                use joust/ledger.{ProposalProcedure, TxCert}
                use joust/ledger as jl
                use joust/address as jaddr
                use %V2%/transitions as v2
                use %V2%/types.{Config, V1_State}
                use %G%/transitions as g
                use %G%/types as g_t
                use %O%/transitions as o
                use %O%/types as o_t
                use %P%/transitions as pc
                use %P%/types as p_t
                use %Q%/transitions as qc
                use %Q%/types as q_t
                use %R%/transitions as rc
                use %R%/types as r_t
                use %OM%/transitions as om
                use %OM%/types as om_t

                const own = #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

                const pool = #"0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"

                fn ctx() -> Ctx {
                  Ctx { caller: own, received: 0, balance: 0, valid_from: 0, valid_to: 10 }
                }

                // The deployment's params, the same fixture the Java side builds (gParams; review C6 on #243).
                fn gp() -> g_t.Config {
                  g_t.Config { pool, banned: #"bb", gov: caddr.Script(#"01010101010101010101010101010101010101010101010101010101") }
                }

                fn id1() -> GovernanceActionId {
                  GovernanceActionId { transaction: #"aa", proposal_procedure: 1 }
                }

                fn drep() -> Voter {
                  governance.DelegateRepresentative(caddr.Script(own))
                }

                pub fn v2_migrate(old: V1_State) -> Data {
                  let s = v2.migrate(Config { previous: pool }, old)
                  let d: Data = s
                  d
                }

                pub fn g_cert(prm: g_t.Config, c: TxCert) -> Bool {
                  g.cert(prm, c)
                }

                pub fn g_judge(v: Voter) -> Bool {
                  g.judge(gp(), v, id1(), governance.Yes)
                }

                pub fn g_judge_id(id: GovernanceActionId) -> Bool {
                  g.judge(gp(), drep(), id, governance.Yes)
                }

                pub fn g_judge_vote(v: Vote) -> Bool {
                  g.judge(gp(), drep(), id1(), v)
                }

                // A proposal holds an opaque type (Rational): no export boundary may name it, so the probe takes its data and
                // decodes it with JOUST's type (joust/ledger: a ParameterChange's parameters as Data, review C3 on #243).
                pub fn g_rail(d: Data) -> Bool {
                  expect p: ProposalProcedure = d
                  g.rail(gp(), p)
                }

                pub fn g_take(amount: Int) -> Data {
                  let s = g.take(gp(), amount, own)
                  let d: Data = s
                  d
                }

                // Review R2 on #243: each datum behind the typed expect the composed validator reads it with (expect
                // shared: State, held: Holding, destination__: State, arriving__: Seat, current: State), as on chain.
                pub fn o_issue(d: Data) -> Data {
                  expect f: o_t.State = d
                  let s = o.issue(f, 2, ctx())
                  let d: Data = s
                  d
                }

                pub fn o_raise(d: Data) -> Data {
                  expect s: o_t.Seat = d
                  let r = o.raise(s, o_t.State { owner: own, seats: 3 }, 1, ctx())
                  let d: Data = r
                  d
                }

                pub fn o_raise_into(d: Data) -> Data {
                  expect to: o_t.State = d
                  let r = o.raise(o_t.Seat { owner: own, level: 1 }, to, 1, ctx())
                  let d: Data = r
                  d
                }

                pub fn o_leave(d: Data) -> Data {
                  expect s: o_t.Seat = d
                  let r = o.leave(s, Ctx { caller: own, received: 0, balance: 5, valid_from: 0, valid_to: 10 })
                  let d: Data = r
                  d
                }

                fn p_state() -> p_t.State {
                  p_t.State { owner: own, tag: #"07", seats: 3, live: True, note: Some(4), xs: [1, 2] }
                }

                fn p_seat() -> p_t.Seat {
                  p_t.Seat { owner: own, tag: #"07", level: 3, live: True, note: Some(4), xs: [1, 2] }
                }

                pub fn p_issue(d: Data) -> Data {
                  expect f: p_t.State = d
                  let r = pc.issue(f, ctx())
                  let d: Data = r
                  d
                }

                pub fn p_raise_into(d: Data) -> Data {
                  expect to: p_t.State = d
                  let r = pc.raise(p_seat(), to, ctx())
                  let d: Data = r
                  d
                }

                pub fn p_keep(d: Data) -> Data {
                  expect s: p_t.Seat = d
                  let r = pc.keep(s)
                  let d: Data = r
                  d
                }

                pub fn p_take(d: Data) -> Data {
                  expect s: p_t.Seat = d
                  let r = pc.take(p_state(), #"01", s, ctx())
                  let d: Data = r
                  d
                }

                // Review C9 on #243: the readings the emitted equalities call, on raw data (no typed decode in between).
                pub fn g_same_cred(a: Data, b: Data) -> Bool {
                  jaddr.same_credential_data(a, b)
                }
                pub fn g_no_script(o: Data) -> Bool {
                  !jl.is_present(o)
                }
                // Review C10 on #243: the boundary's typed decode, then the transition's accepting wildcard.
                pub fn g_approves(d: Data) -> Bool {
                  expect v: Vote = d
                  g.approves(v)
                }

                // Review R8 on #243: R's positions, each datum behind a typed expect.
                pub fn r_issue(fd: Data) -> Data {
                  expect f: r_t.State = fd
                  let d: Data = rc.issue(f, ctx())
                  d
                }
                pub fn r_raise(sd: Data, td: Data) -> Data {
                  expect s: r_t.Seat = sd
                  expect to: r_t.State = td
                  let d: Data = rc.raise(s, to, ctx())
                  d
                }
                pub fn r_keep(sd: Data) -> Data {
                  expect s: r_t.Seat = sd
                  let d: Data = rc.keep(s)
                  d
                }
                pub fn r_take(std: Data, sd: Data) -> Data {
                  expect st: r_t.State = std
                  expect s: r_t.Seat = sd
                  let d: Data = rc.take(st, #"01", s, ctx())
                  d
                }
                pub fn r_bump(std: Data) -> Data {
                  expect st: r_t.State = std
                  let d: Data = rc.bump(st)
                  d
                }
                pub fn r_leave(sd: Data) -> Data {
                  expect s: r_t.Seat = sd
                  let d: Data = rc.leave(s, ctx())
                  d
                }

                pub fn p_take_state(d: Data) -> Data {
                  expect st: p_t.State = d
                  let r = pc.take(st, #"01", p_seat(), ctx())
                  let d: Data = r
                  d
                }
                pub fn p_donate(d: Data) -> Data {
                  expect st: p_t.State = d
                  let r = pc.donate(st, 2, ctx())
                  let d: Data = r
                  d
                }
                pub fn o_take_state(d: Data) -> Data {
                  expect st: o_t.State = d
                  let r = o.take(st, #"01", o_t.Seat { owner: own, level: 4 }, ctx())
                  let d: Data = r
                  d
                }
                pub fn p_leave(d: Data) -> Data {
                  expect s: p_t.Seat = d
                  let r = pc.leave(s, Ctx { caller: own, received: 0, balance: 5, valid_from: 0, valid_to: 10 })
                  let d: Data = r
                  d
                }

                pub fn q_anyx(s: q_t.State) -> Data {
                  let r = qc.anyx(s)
                  let d: Data = r
                  d
                }

                pub fn q_allx(s: q_t.State) -> Data {
                  let r = qc.allx(s)
                  let d: Data = r
                  d
                }

                pub fn q_findx(s: q_t.State) -> Data {
                  let r = qc.findx(s)
                  let d: Data = r
                  d
                }

                pub fn q_hasx(s: q_t.State) -> Data {
                  let r = qc.hasx(s)
                  let d: Data = r
                  d
                }

                pub fn q_anym(s: q_t.State) -> Data {
                  let r = qc.anym(s)
                  let d: Data = r
                  d
                }

                pub fn q_allm(s: q_t.State) -> Data {
                  let r = qc.allm(s)
                  let d: Data = r
                  d
                }

                pub fn q_getm(s: q_t.State) -> Data {
                  let r = qc.getm(s)
                  let d: Data = r
                  d
                }

                pub fn q_hasm(s: q_t.State) -> Data {
                  let r = qc.hasm(s)
                  let d: Data = r
                  d
                }

                // C30 in an owned action: the object behind the validator's typed expect (expect held: Holding, its value).
                pub fn om_pick(d: Data) -> Data {
                  expect s: om_t.Box = d
                  let r = om.pick(s)
                  let d: Data = r
                  d
                }

                pub fn o_seat(d: Data) -> Data {
                  expect s: o_t.Seat = d
                  let r = o.take(o_t.State { owner: own, seats: 3 }, #"01", s, ctx())
                  let d: Data = r
                  d
                }
                """.replace("%V2%", v2.modulePath()).replace("%G%", g.modulePath()).replace("%O%", o.modulePath()).replace("%P%", pc.modulePath()).replace("%Q%", qc.modulePath()).replace("%R%", rc.modulePath()).replace("%OM%", om.modulePath());
        dir = tmp.resolve("m3raw");
        JscV2AikenCompileTest.project(dir, List.of(v1, v2, g, o, pc, qc, rc, om), Map.of("lib/raw/probes.ak", probes));
    }

    static Path dir;
    static final JulcVm VM = JulcVm.create();
    static final Map<String, Program> PROGRAMS = new HashMap<>();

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

    static EvalResult eval(String fn, PlutusData... args) {
        Term t = fn(fn).term();
        for (PlutusData a : args) t = Term.apply(t, Term.const_(Constant.data(a)));
        return VM.evaluate(Program.plutusV3(t));
    }

    /** "ok" or "refused". */
    static String run(String fn, PlutusData... args) {
        return eval(fn, args) instanceof EvalResult.Success ? "ok" : "refused";
    }

    /** The value of a call that succeeds, as data (a Bool as constr 0 or 1, a record as its data). */
    static Object value(String fn, PlutusData... args) {
        var r = eval(fn, args);
        assertInstanceOf(EvalResult.Success.class, r, fn + " on " + java.util.Arrays.toString(args));
        Term t = ((EvalResult.Success) r).resultTerm();
        if (t instanceof Term.Const k && k.value() instanceof Constant.DataConst d) return d.value();
        if (t instanceof Term.Const k && k.value() instanceof Constant.BoolConst bc) return bc.value() ? TRUE : FALSE;
        return t;
    }

    static void refuses(String fn, Map<String, PlutusData> bad) {
        for (var e : bad.entrySet()) assertEquals("refused", run(fn, e.getValue()), fn + ": " + e.getKey() + " must be refused");
    }

    static final PlutusData TRUE = c(1), FALSE = c(0);

    static PlutusData key(int v) {
        return b(fill(28, v));
    }

    static PlutusData script(int v) {
        return c(1, key(v));
    }

    // ---- the prior state ---------------------------------------------------------------------------------------------

    @Test
    void thePriorState_isACheckedInputDecodedInFull() {
        PlutusData old = c(0, key(0x0a), i(4), b(new byte[]{9}), c(0, i(2)), b(new byte[0]));
        assertEquals(c(0, key(0x0a), i(5), b(new byte[]{9}), i(2)), value("v2_migrate", old), "the honest prior state adopted");
        assertEquals(c(0, key(0x0a), i(5), b(new byte[]{9}), i(7)), value("v2_migrate", with(old, 3, c(1))), "None ?? 7");
        var bad = new LinkedHashMap<String, PlutusData>();
        bad.put("an owner of 27 bytes (#old:, the checked-input rule)", with(old, 0, b(new byte[27])));
        bad.put("an owner of an integer", with(old, 0, i(1)));
        bad.put("an n (Int) of bytes", with(old, 1, b(new byte[]{1})));
        bad.put("a tag (Bytes) of an integer", with(old, 2, i(1)));
        bad.put("an o (Option<Int>) of tag 2", with(old, 3, c(2)));
        bad.put("an o (Option<Int>) holding bytes", with(old, 3, c(0, b(new byte[]{1}))));
        bad.put("a next (Bytes, never read) of an integer", with(old, 4, i(0)));
        bad.put("a prior state of another constructor", c(1, key(0x0a), i(4), b(new byte[]{9}), c(1), b(new byte[0])));
        refuses("v2_migrate", bad);
    }

    // ---- the purposes' arguments -------------------------------------------------------------------------------------

    /**
     * Review F19 on #226: from protocol version 10 the ledger passes {@code Some(deposit)} and {@code Some(refund)}; a
     * certificate is decoded as joust/ledger's TxCert (Option fields, as JuLC's {@code Optional<BigInteger>}). Each vector's
     * verdict is the interpreter's (the reference both backends must equal), computed on the same certificate here.
     */
    /** G's params, one fixture for both sides (review C6 on #243): the interpreter's record and the data the probe takes. */
    static final byte[] G_POOL = fill(28, 0x0c), G_GOV = fill(28, 1);

    static Interpreter.Rec gParams(byte[] pool) {
        return new Interpreter.Rec(Ir.PARAMS, List.of(Interpreter.Bytes.of(pool), Interpreter.Bytes.of(new byte[]{(byte) 0xbb}),
                new Interpreter.CredV(true, Interpreter.Bytes.of(G_GOV))));
    }

    static PlutusData gParamsData(byte[] pool) {
        return c(0, b(pool), b(new byte[]{(byte) 0xbb}), c(1, b(G_GOV)));
    }

    @Test
    void aCertificate_withSomeDepositOrSomeRefund_getsJulcsVerdict() {
        PlutusData cred = script(1);
        Interpreter.CredV credV = new Interpreter.CredV(true, Interpreter.Bytes.of(fill(28, 1)));
        Interpreter.CredV otherCred = new Interpreter.CredV(true, Interpreter.Bytes.of(fill(28, 2)));
        Interpreter.Bytes pool = Interpreter.Bytes.of(fill(28, 0x0c)), other = Interpreter.Bytes.of(fill(28, 0x0d));
        var vectors = new LinkedHashMap<String, Object[]>();
        // The certificate's credential compared with params.gov (C6): the params' credential, another one, a key.
        vectors.put("RegStaking Some(5) of another credential", new Object[]{c(0, script(2), c(0, i(5))),
                gov("RegStaking", otherCred, Interpreter.Opt.some(java.math.BigInteger.valueOf(5)))});
        vectors.put("RegStaking Some(5) of a key", new Object[]{c(0, c(0, b(fill(28, 1))), c(0, i(5))),
                gov("RegStaking", new Interpreter.CredV(false, Interpreter.Bytes.of(fill(28, 1))), Interpreter.Opt.some(java.math.BigInteger.valueOf(5)))});
        // RegStaking (tag 0): deposit Option<Int>.
        vectors.put("RegStaking Some(5)", new Object[]{c(0, cred, c(0, i(5))), gov("RegStaking", credV, Interpreter.Opt.some(java.math.BigInteger.valueOf(5)))});
        vectors.put("RegStaking Some(4)", new Object[]{c(0, cred, c(0, i(4))), gov("RegStaking", credV, Interpreter.Opt.some(java.math.BigInteger.valueOf(4)))});
        vectors.put("RegStaking None", new Object[]{c(0, cred, c(1)), gov("RegStaking", credV, Interpreter.Opt.NONE)});
        // UnRegStaking (tag 1): refund Option<Int>.
        vectors.put("UnRegStaking Some(7)", new Object[]{c(1, cred, c(0, i(7))), gov("UnRegStaking", credV, Interpreter.Opt.some(java.math.BigInteger.valueOf(7)))});
        vectors.put("UnRegStaking Some(8)", new Object[]{c(1, cred, c(0, i(8))), gov("UnRegStaking", credV, Interpreter.Opt.some(java.math.BigInteger.valueOf(8)))});
        vectors.put("UnRegStaking None", new Object[]{c(1, cred, c(1)), gov("UnRegStaking", credV, Interpreter.Opt.NONE)});
        // DelegStaking (tag 2) to Stake (tag 0) of the pool, of another pool; to StakeVote (tag 2).
        vectors.put("DelegStaking Stake(pool)", new Object[]{c(2, cred, c(0, b(fill(28, 0x0c)))),
                gov("DelegStaking", credV, new Interpreter.GovV("Delegatee", "Stake", List.of(pool)))});
        vectors.put("DelegStaking Stake(other)", new Object[]{c(2, cred, c(0, b(fill(28, 0x0d)))),
                gov("DelegStaking", credV, new Interpreter.GovV("Delegatee", "Stake", List.of(other)))});
        vectors.put("DelegStaking StakeVote", new Object[]{c(2, cred, c(2, b(fill(28, 0x0c)), c(1))),
                gov("DelegStaking", credV, new Interpreter.GovV("Delegatee", "StakeVote", List.of(pool, new Interpreter.GovV("DRep", "AlwaysAbstain", List.of()))))});
        // PoolRegister (tag 7).
        vectors.put("PoolRegister", new Object[]{c(7, b(fill(28, 1)), b(fill(28, 2))),
                new Interpreter.GovV("TxCert", "PoolRegister", List.of(Interpreter.Bytes.of(fill(28, 1)), Interpreter.Bytes.of(fill(28, 2))))});
        Ir.Program p = JscV2.check(G, "G.jsc", null);
        var interp = new Interpreter(p, Interpreter.JDK_HASHES).withParams(gParams(G_POOL));
        PlutusData prm = gParamsData(G_POOL);
        int some = 0, trues = 0;
        for (var e : vectors.entrySet()) {
            boolean julc = (Boolean) interp.transition("cert", null, List.of(e.getValue()[1]), null).value();
            assertEquals(julc ? TRUE : FALSE, value("g_cert", prm, (PlutusData) e.getValue()[0]), e.getKey() + ": the interpreter's verdict");
            if (e.getKey().contains("Some")) some++;
            if (julc) trues++;
        }
        assertEquals(6, some);
        assertTrue(trues >= 3 && trues < vectors.size(), "both verdicts occur: " + trues);
        assertEquals(TRUE, value("g_cert", prm, c(0, cred, c(0, i(5)))), "Some(deposit) decodes and is read, the credential is params.gov");
        assertEquals(FALSE, value("g_cert", prm, c(0, script(2), c(0, i(5)))), "another credential");
        assertEquals(TRUE, value("g_cert", prm, c(1, cred, c(0, i(7)))), "Some(refund) decodes and is read");
        for (var e : Map.of("a deposit that is not an option", c(0, cred, b(new byte[]{5})), "a refund that is not an option", c(1, cred, i(7))).entrySet()) {
            assertEquals("refused", run("g_cert", prm, e.getValue()), e.getKey());
        }
    }

    static Interpreter.GovV gov(String ctor, Object... fields) {
        return new Interpreter.GovV("TxCert", ctor, List.of(fields));
    }

    @Test
    void aVoter_anActionId_andAVote_areReadByPositionAndField() {
        assertEquals(TRUE, value("g_judge", c(1, script(1))), "DRepVoter (DelegateRepresentative, tag 1)");
        assertEquals(FALSE, value("g_judge", c(0, script(1))), "CommitteeVoter");
        assertEquals(FALSE, value("g_judge", c(2, b(fill(28, 1)))), "StakePoolVoter (a key hash)");
        assertEquals(TRUE, value("g_judge_id", c(0, b(new byte[]{(byte) 0xaa}), i(2))));
        assertEquals(FALSE, value("g_judge_id", c(0, b(new byte[]{(byte) 0xbb}), i(2))), "the banned transaction");
        assertEquals(FALSE, value("g_judge_id", c(0, b(new byte[]{(byte) 0xaa}), i(3))), "govActionIx 3");
        assertEquals(TRUE, value("g_judge_vote", c(1)), "VoteYes (Yes, tag 1)");
        assertEquals(FALSE, value("g_judge_vote", c(0)), "VoteNo");
        assertEquals(FALSE, value("g_judge_vote", c(2)), "Abstain");
    }

    @Test
    void aProposal_readsItsNestedActionRationalAndLedgerMap() {
        PlutusData ret = c(0, b(fill(28, 1)));
        // UpdateCommittee (ConstitutionalCommittee, tag 4): ancestor, evicted, added (a map), quorum (a Rational).
        PlutusData committee = c(4, c(1), plist(), pmap(), c(0, i(2), i(3)));
        assertEquals(TRUE, value("g_rail", c(0, i(1), ret, committee)), "2 * 2 > 3");
        assertEquals(FALSE, value("g_rail", c(0, i(1), ret, with(committee, 3, c(0, i(1), i(3))))), "1 * 2 > 3");
        assertEquals(FALSE, value("g_rail", c(0, i(0), ret, committee)), "no deposit");
        // TreasuryWithdrawals (TreasuryWithdrawal, tag 2): a LedgerMap<Credential, Int> in the ledger's order.
        assertEquals(TRUE, value("g_rail", c(0, i(1), ret, c(2, pmap(script(1), i(60), script(2), i(40)), c(1)))));
        assertEquals(FALSE, value("g_rail", c(0, i(1), ret, c(2, pmap(script(1), i(60), script(1), i(41)), c(1)))), "duplicates kept");
        assertEquals(TRUE, value("g_rail", c(0, i(1), ret, c(6))), "InfoAction (NicePoll)");
        // Review C2 on #243: the ancestor through the helpers (Option and List of GovernanceActionId, module-qualified).
        PlutusData version = c(0, i(10), i(0));
        assertEquals(TRUE, value("g_rail", c(0, i(1), ret, c(1, c(1), version))), "HardFork without an ancestor");
        assertEquals(TRUE, value("g_rail", c(0, i(1), ret, c(1, c(0, c(0, b(fill(32, 0x0d)), i(4))), version))), "ancestor ix 4");
        assertEquals(FALSE, value("g_rail", c(0, i(1), ret, c(1, c(0, c(0, b(fill(32, 0x0d)), i(5))), version))), "ancestor ix 5");
        assertEquals(FALSE, value("g_rail", c(0, i(1), ret, c(3, c(0, c(0, b(fill(32, 0x0d)), i(9)))))), "NoConfidence, ancestor ix 9");
        // Review C3 on #243: the FourWay test's accepted Guardrail vector, unchanged: a ParameterChange (tag 0) whose
        // parameters are a constructor (d87980), opaque to JuLC, decodes and is accepted; so do a map and an integer.
        PlutusData script = c(0, b(fill(28, 0x5c)));
        for (PlutusData params : List.of(c(0), pmap(), i(1))) {
            assertEquals(TRUE, value("g_rail", c(0, i(1), ret, c(0, c(1), params, script))), "ParameterChange with parameters " + params);
        }
    }

    @Test
    void aWithdrawal_sendsTheAmount() {
        assertEquals("ok", run("g_take", i(5_000_000)));
        // The sends' totals and kinds are the validator's (ADR-0010 D1): the transition sends what the body says.
        assertEquals("ok", run("g_take", i(0)));
    }

    // ---- the same contract's datums ----------------------------------------------------------------------------------

    @Test
    void anOwnedObject_theSharedState_aDestination_andAnArrivingObject_computeJulcsResult() {
        assertEquals(c(0, key(0x0a), i(5)), value("o_issue", c(0, key(0x0b), i(3))), "lv + f.seats");
        refuses("o_issue", Map.of("a full house (a require, not a shape)", c(0, key(0x0b), i(10))));
        assertEquals(c(0, key(0x0b), i(8)), value("o_raise", c(0, key(0x0b), i(4))), "level + by + to.seats");
        assertEquals(c(0, key(0x0a), i(6)), value("o_raise_into", c(0, key(0x0b), i(4))));
        assertEquals(c(0, key(0x0a), i(7)), value("o_seat", c(0, key(0x0b), i(4))), "seats + s.level");
    }

    // ---- ill-typed same-contract datums: Aiken accepts => the Java lowering accepts -------------------------------------

    /** The Java lowering of {@link #O}, compiled by JuLC (its testkit), the reference on raw data. */
    static final Map<String, org.julclang.testkit.JulcEval> JULC = new HashMap<>();

    static org.julclang.testkit.JulcEval julc(String source) {
        return JULC.computeIfAbsent(source, src -> org.julclang.testkit.JulcEval.forSource(JscV2.lower(src, "X.jsc").java()));
    }

    static PlutusData ctxData(long balance) {
        return c(0, key(0x0a), i(0), i(balance), i(0), i(10));
    }

    /** The Java lowering's verdict and result on {@code args} ("refused", or "ok:" and its result's data). */
    static String julcRun(String source, String method, Object... args) {
        org.julclang.testkit.CallResult r;
        try {
            r = julc(source).call(method, args);
        } catch (RuntimeException e) {
            return "refused";
        }
        try {
            return "ok:" + r.asData();
        } catch (RuntimeException notData) {
            return "ok:" + new PlutusData.ListData(r.asList());   // a destroy's payouts: a list
        }
    }

    /** {@code d}'s ill-typed variants: each leaf of the other kind, an extra field, another tag, a field missing. */
    static Map<String, PlutusData> illTyped(PlutusData d) {
        var out = new LinkedHashMap<String, PlutusData>();
        var fs = ((PlutusData.ConstrData) d).fields();
        for (int k = 0; k < fs.size(); k++) {
            PlutusData other = fs.get(k) instanceof PlutusData.IntData ? b(new byte[]{1}) : i(1);
            out.put("field " + k + " of the other kind", with(d, k, other));
            out.put("field " + k + " a constructor", with(d, k, c(0)));
            out.put("field " + k + " a list", with(d, k, new PlutusData.ListData(List.of())));
            if (fs.get(k) instanceof PlutusData.ConstrData inner) {
                // A Bool's or an Option's tag out of range, a field more, its field of another kind.
                out.put("field " + k + " of tag " + (inner.tag() + 2), with(d, k, new PlutusData.ConstrData(inner.tag() + 2, inner.fields())));
                var more = new java.util.ArrayList<>(inner.fields());
                more.add(i(9));
                out.put("field " + k + " with a field more", with(d, k, new PlutusData.ConstrData(inner.tag(), more)));
                if (!inner.fields().isEmpty()) out.put("field " + k + "'s field of another kind", with(d, k, with(inner, 0, b(new byte[]{1}))));
            }
            if (fs.get(k) instanceof PlutusData.ListData l && !l.items().isEmpty()) {
                var items = new java.util.ArrayList<>(l.items());
                items.add(b(new byte[]{1}));
                out.put("field " + k + " with a last item of another kind", with(d, k, new PlutusData.ListData(items)));
                items = new java.util.ArrayList<>(l.items());
                items.set(0, c(0));
                out.put("field " + k + " with a first item of another kind", with(d, k, new PlutusData.ListData(items)));
            }
        }
        var more = new java.util.ArrayList<>(fs);
        more.add(i(9));
        out.put("an extra field", new PlutusData.ConstrData(0, more));
        out.put("tag 1", new PlutusData.ConstrData(1, fs));
        out.put("a field missing", new PlutusData.ConstrData(0, fs.subList(0, fs.size() - 1)));
        out.put("not a constructor", i(0));
        return out;
    }

    @Test
    void anOwnedMatchBindingAStoredValue_readsItWhateverTheList() {
        // Review r10 on #238 (C30) in an M3 shape: `!xs.contains(match t { Pack { v } => .., Blank => Blank })` in an owned
        // action. JuLC computes the argument first, its Value through ValueAdapter.fromWire, so an object holding a Value it
        // cannot make canonical is refused even when xs is empty; so is the generated owned action.
        String t = JscV2.lowerAiken(OM, "Om.jsc").transitionsAk();
        int any = t.indexOf("list.any(");
        assertTrue(any > 0, t);
        assertTrue(t.lastIndexOf("jvalue.from_wire(", any) >= 0 && t.lastIndexOf("jvalue.from_wire(", any) < any,
                "the match's from_wire is computed before list.any\n" + t);
        PlutusData blank = c(1);
        java.util.function.Function<PlutusData, PlutusData> pack = v -> c(0, v);
        java.util.function.Function<PlutusData, PlutusData> lovelace = q -> new PlutusData.MapData(List.of(
                new PlutusData.Pair(b(new byte[0]), new PlutusData.MapData(List.of(new PlutusData.Pair(b(new byte[0]), q))))));
        PlutusData zero = lovelace.apply(i(0)), one = lovelace.apply(i(1));
        PlutusData emptyTokens = new PlutusData.MapData(List.of(new PlutusData.Pair(b(fill(28, 0x0d)), new PlutusData.MapData(List.of()))));
        PlutusData empty = new PlutusData.MapData(List.of());
        int compared = 0;
        for (PlutusData xs : List.of(new PlutusData.ListData(List.of()), new PlutusData.ListData(List.of(blank)))) {
            for (PlutusData tk : List.of(blank, pack.apply(empty), pack.apply(one), pack.apply(zero), pack.apply(emptyTokens))) {
                PlutusData box = c(0, key(0x0a), tk, xs);
                String j = julcRun(OM, "pick", box);
                String a = run("om_pick", box).equals("ok") ? "ok:" + value("om_pick", box) : "refused";
                assertEquals(j.startsWith("ok:"), a.startsWith("ok:"), "pick " + box + ": JuLC " + j + " / Aiken " + a);
                compared++;
            }
        }
        // The canonical controls are accepted and the malformed ones refused, by both.
        PlutusData nil = new PlutusData.ListData(List.of());
        assertEquals("refused", run("om_pick", c(0, key(0x0a), pack.apply(zero), nil)), "a zero quantity, xs empty");
        assertEquals("refused", run("om_pick", c(0, key(0x0a), pack.apply(emptyTokens), nil)), "an empty token map, xs empty");
        assertEquals("ok", run("om_pick", c(0, key(0x0a), pack.apply(one), nil)));
        assertEquals("ok", run("om_pick", c(0, key(0x0a), pack.apply(empty), nil)));
        System.out.println("[aiken] C30 owned: " + compared + " objects, each as JuLC reads it");
    }

    /**
     * Review r11 C34 in M3's shapes: the operands run in JuLC's order in an owned action, an owned destroy's effect, and the
     * withdraw, certify and vote handlers (their sends and Bool results), as in Shop's actions (JscV2AikenEmitterTest's
     * aComparisonsOperands_runInJulcsOrder). JavaEmitter lowers bytes {@code a > b} and {@code a >= b} as
     * {@code lessThan(b, a)} and {@code lessThanEquals(b, a)}, so JuLC runs the right operand first; everything else runs left
     * to right (Int comparisons, bytes {@code <}, a send's address then its lovelace, pay's recipient then its amount). Each
     * operand can fail, so each is bound and forced where it runs: the first one's binding is written first.
     * (AikenOperandOrderM3DifferentialTest, on #244, runs the owned rows on both backends.)
     */
    @Test
    void theOperandsOfM3Bodies_runInJulcsOrder() {
        String helpers = """
                jsc 1
                package t.m3order
                fn lb(i: Int, v: Bytes): Bytes {
                  require(i >= 0, "lhs")
                  v
                }
                fn rb(i: Int, v: Bytes): Bytes {
                  require(i >= 0, "rhs")
                  v
                }
                fn li(i: Int, v: Int): Int {
                  require(i >= 0, "lhs")
                  v
                }
                fn ri(i: Int, v: Int): Int {
                  require(i >= 0, "rhs")
                  v
                }
                fn lk(i: Int): Key {
                  require(i >= 0, "lhs")
                  asKey(#0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a)
                }
                """;
        // Two contracts: a withdraw handler is not supported beside owned objects (K42).
        String owned = helpers + """
                contract M3Owned {
                  state { owner: Key }
                  owned Seat { owner: Key, a: Int, b: Int }
                  init() { return { owner: caller } }
                  owned init Seat.issue(f: shared) { return { owner: caller, a: 0, b: 0 } }
                  owned action Seat.ogt() only owner {
                    require(lb(a, #02) > rb(b, #01), "found")
                    return state
                  }
                  owned action Seat.oge() only owner {
                    require(lb(a, #02) >= rb(b, #01), "found")
                    return state
                  }
                  owned action Seat.olt() only owner {
                    require(lb(a, #01) < rb(b, #02), "found")
                    return state
                  }
                  owned action Seat.oigt() only owner {
                    require(li(a, 2) > ri(b, 1), "found")
                    return state
                  }
                  owned destroy Seat.leave() only owner {
                    pay(lk(a), ri(b, balance))
                  }
                }
                """;
        String purposes = helpers + """
                contract M3Purposes {
                  params { gov: Credential }
                  state { owner: Key }
                  init() { return { owner: caller } }
                  withdraw take(amount: Int) authorized params.gov {
                    require(lb(amount, #02) > rb(amount, #01), "found")
                    send(wallet(lk(amount)), Value.lovelace(ri(amount, amount)))
                  }
                  certify cert(c: TxCert) authorized params.gov {
                    return lb(0, #02) >= rb(0, #01)
                  }
                  vote judge(voter: Voter, action: GovernanceActionId, choice: Vote) authorized params.gov {
                    return li(action.govActionIx, 1) < ri(action.govActionIx, 2)
                  }
                }
                """;
        String t = JscV2.lowerAiken(owned, "M3Owned.jsc").transitionsAk() + "\n" + JscV2.lowerAiken(purposes, "M3Purposes.jsc").transitionsAk();
        // fn name -> the pairs (first, second) in the order JuLC runs them
        var rows = new LinkedHashMap<String, List<String[]>>();
        rows.put("ogt", List.<String[]>of(new String[]{"rb(", "lb("}));
        rows.put("oge", List.<String[]>of(new String[]{"rb(", "lb("}));
        rows.put("olt", List.<String[]>of(new String[]{"lb(", "rb("}));
        rows.put("oigt", List.<String[]>of(new String[]{"li(", "ri("}));
        rows.put("leave", List.<String[]>of(new String[]{"lk(", "ri("}));
        rows.put("take", List.<String[]>of(new String[]{"rb(", "lb("}, new String[]{"lk(", "ri("}));
        rows.put("cert", List.<String[]>of(new String[]{"rb(", "lb("}));
        rows.put("judge", List.<String[]>of(new String[]{"li(", "ri("}));
        for (var row : rows.entrySet()) {
            int at = t.indexOf("pub fn " + row.getKey() + "(");
            assertTrue(at >= 0, row.getKey() + "\n" + t);
            int end = t.indexOf("\npub fn ", at + 1);
            String body = t.substring(at, end < 0 ? t.length() : end);
            int from = 0;
            for (String[] pair : row.getValue()) {
                int first = body.indexOf(pair[0], from), second = body.indexOf(pair[1], from);
                assertTrue(first > 0 && second > 0, row.getKey() + ": " + pair[0] + " and " + pair[1] + "\n" + body);
                assertTrue(first < second, row.getKey() + ": " + pair[0] + " runs before " + pair[1] + " (JuLC's order)\n" + body);
                from = Math.max(first, second);
            }
        }
    }

    /**
     * Review C9 on #243: in a program with certify, vote or propose handlers, ledger values reach the transition through
     * the validator's {@code let} (no decode), so its equalities read a credential and an option as JuLC does, never as
     * whole data. The emitted views call those readings; each reading, on raw data (a field more, another index), gives
     * the Java lowering's answer on JuLC.
     */
    @Test
    void credentialsAndOptions_areComparedAsJulcReadsThem() throws Exception {
        String t = JscV2.lowerAiken(G, "G.jsc").transitionsAk();
        assertTrue(t.contains("jaddr.same_credential(a, b)"), t);
        assertTrue(t.contains("eq__opt__key(o, None)") && t.contains("j__ledger.is_present(a)") && t.contains("j__ledger.is_empty(b)"), t);
        assertTrue(t.contains("_ -> True"), "approves' wildcard: " + t);
        PlutusData state = c(0, b(fill(28, 0x0a)));
        PlutusData k = c(0, b(fill(28, 0x01))), kExtra = c(0, b(fill(28, 0x01)), i(0)), s1 = c(1, b(fill(28, 0x01))),
                k2 = c(0, b(fill(28, 0x02))), bad = c(2, b(fill(28, 0x01))), notBytes = c(0, i(1)),
                sNotBytes = c(1, i(7));
        int compared = 0;
        for (PlutusData[] ab : new PlutusData[][]{{k, k}, {k, kExtra}, {kExtra, k}, {k, s1}, {s1, s1}, {k, k2}, {bad, k}, {k, bad}, {s1, bad},
                {notBytes, k}, {k, notBytes}, {s1, k},
                // The coordinator's pair on #243: a key against a script whose hash is not bytes. JuLC's sameCredential
                // decodes both hashes before it compares the kinds, so it fails; so must Aiken (not False).
                {k, sNotBytes}, {sNotBytes, k}}) {
            String j = julcRun(G, "sameCred", state, ab[0], ab[1]);
            String a = run("g_same_cred", ab[0], ab[1]).equals("ok") ? "ok:" + value("g_same_cred", ab[0], ab[1]) : "refused";
            assertEquals(j, a, "sameCred " + java.util.Arrays.toString(ab));
            compared++;
        }
        for (PlutusData o : List.of(c(1), c(1, i(0)), c(0, b(fill(28, 1))), c(0, b(fill(28, 1)), i(9)), c(2), c(0))) {
            String j = julcRun(G, "noScript", state, o);
            String a = run("g_no_script", o).equals("ok") ? "ok:" + value("g_no_script", o) : "refused";
            assertEquals(j, a, "noScript " + o);
            compared++;
        }
        // C10: the typed decode at the boundary refuses Vote's unknown tag 3; on the known tags the wildcard accepts as JuLC.
        assertEquals("refused", run("g_approves", c(3)), "Vote tag 3 at the boundary");
        assertEquals(FALSE, value("g_approves", c(0)));
        assertEquals(TRUE, value("g_approves", c(1)));
        assertEquals(TRUE, value("g_approves", c(2)));
        System.out.println("[aiken] ledger readings: " + compared + " raw credentials and options, each as JuLC reads it");
    }

    /**
     * Review R1 on #243: Aiken refuses what the reference accepts in two of ADR-0026 D12's classes, each pinned in its
     * direction here.
     * <ul>
     * <li>Class 1 (params and read states, the entry check): a purpose handler's params, decoded at entry (#params:,
     * review r3 on #236). A Key of 27 bytes is refused where the interpreter answers. A handler runs with no instance, so no
     * init checked the params; only a mis-deployed contract (whose init refuses the same params on both backends) meets
     * this. Kept as a documented refuse-more.</li>
     * <li>Class 2 (the typed decode of the states a JOUST validator writes: own and object states, destinations, arriving
     * values, migrate priors): the composed validator's typed expect walks the whole datum, where JuLC's accessors check
     * only the fields read, so an unread field of another kind is refused (unreachable for a datum the validator wrote).</li>
     * </ul>
     */
    @Test
    void theRefuseMoreClasses_areRefusedByAikenAndAcceptedByTheReference() {
        // 1. A destination whose owner (never read by raise) is an integer.
        PlutusData into = c(0, i(1), i(4));
        assertEquals("refused", run("o_raise_into", into), "the validator's typed expect walks the whole datum");
        assertTrue(julcRun(O, "raise", c(0, key(0x0a), i(1)), into, java.math.BigInteger.ONE, ctxData(0)).startsWith("ok:"),
                "JuLC reads only to.seats");
        // 2. Params whose pool is a Key of 27 bytes, and a delegation to that pool.
        byte[] shortPool = fill(27, 0x0c);
        PlutusData cert = c(2, script(1), c(0, b(shortPool)));
        var interp = new Interpreter(JscV2.check(G, "G.jsc", null), Interpreter.JDK_HASHES).withParams(gParams(shortPool));
        Object reference = interp.transition("cert", null, List.of(gov("DelegStaking", new Interpreter.CredV(true, Interpreter.Bytes.of(fill(28, 1))),
                new Interpreter.GovV("Delegatee", "Stake", List.of(Interpreter.Bytes.of(shortPool))))), null).value();
        assertEquals(Boolean.TRUE, reference, "the interpreter compares the pools");
        assertEquals("refused", run("g_cert", gParamsData(shortPool), cert), "the params' entry decode refuses a Key of 27 bytes (#params:)");
        assertEquals(TRUE, value("g_cert", gParamsData(G_POOL), c(2, script(1), c(0, b(G_POOL)))), "and accepts the well-formed deployment");
    }

    /**
     * The coordinator's rule for the same contract's datums (an owned object, the shared state, a move's destination, an
     * admitted object, the instance state of an admitting or batched action): whatever ill-typed data the composed validator
     * hands the generated transition, it accepts only what the Java lowering (compiled by JuLC) accepts, with the same
     * result. Each probe reads its datum with a typed expect written here, standing in for the one the composed validator
     * uses (review R2 on #243: the transitions no longer decode own states again). This pins the transitions behind such
     * a read, not the validator: that each composed arm reads every own state with a typed expect is the processor's
     * to pin (review R6 on #243; the r1 evidence ran the vectors through both composed validators in scratch worktrees of
     * m3b and m2b, not yet as tests of those branches).
     * Each position is mutated in read and unread fields alike (Seat's
     * owner is copied, its level read; State's owner unread or copied, its seats read).
     */
    @Test
    void illTypedSameContractDatums_areAcceptedOnlyWhereTheJavaLoweringAcceptsThem() {
        PlutusData seat = c(0, key(0x0b), i(4)), state = c(0, key(0x0b), i(3));
        PlutusData honestState = c(0, key(0x0a), i(3)), honestSeat = c(0, key(0x0a), i(1));
        record Position(String what, String source, String aiken, PlutusData honest, java.util.function.Function<PlutusData, Object[]> julcArgs,
                        String method) {}
        PlutusData full = c(0, key(0x0b), b(new byte[]{7}), i(3), c(1), c(0, i(4)), new PlutusData.ListData(List.of(i(1), i(2))));
        PlutusData pState = c(0, key(0x0a), b(new byte[]{7}), i(3), c(1), c(0, i(4)), new PlutusData.ListData(List.of(i(1), i(2))));
        var positions = List.of(
                // O: Int and Key leaves, read (seats, level) and copied (a Seat's owner), or never read (a State's owner).
                new Position("O.issue's shared state", O, "o_issue", state, d -> new Object[]{d, java.math.BigInteger.TWO, ctxData(0)}, "issue"),
                new Position("O.raise's object", O, "o_raise", seat, d -> new Object[]{d, honestState, java.math.BigInteger.ONE, ctxData(0)}, "raise"),
                new Position("O.raise's destination (into)", O, "o_raise_into", state, d -> new Object[]{honestSeat, d, java.math.BigInteger.ONE, ctxData(0)}, "raise"),
                new Position("O.take's arriving object", O, "o_seat", seat, d -> new Object[]{honestState, new byte[]{1}, d, ctxData(0)}, "take"),
                new Position("O.leave's object", O, "o_leave", seat, d -> new Object[]{d, ctxData(5)}, "leave"),
                // P: every leaf kind (Key, Bytes, Int, Bool, Option<Int>, List<Int>) copied out of each position.
                new Position("P.issue's shared state", P, "p_issue", full, d -> new Object[]{d, ctxData(0)}, "issue"),
                new Position("P.raise's destination (into)", P, "p_raise_into", full, d -> new Object[]{pState, d, ctxData(0)}, "raise"),
                new Position("P.keep's object", P, "p_keep", full, d -> new Object[]{d}, "keep"),
                new Position("P.take's arriving object", P, "p_take", full, d -> new Object[]{pState, new byte[]{1}, d, ctxData(0)}, "take"),
                new Position("P.leave's object", P, "p_leave", full, d -> new Object[]{d, ctxData(5)}, "leave"),
                // Review C1 on #243: the instance state of an admitting action, mutated while the arriving object is honest,
                // and a batched action's instance state.
                new Position("O.take's instance state (admits)", O, "o_take_state", state,
                        d -> new Object[]{d, new byte[]{1}, c(0, key(0x0a), i(4)), ctxData(0)}, "take"),
                new Position("P.take's instance state (admits)", P, "p_take_state", full, d -> new Object[]{d, new byte[]{1}, pState, ctxData(0)}, "take"),
                new Position("P.donate's instance state (batched)", P, "p_donate", full, d -> new Object[]{d, java.math.BigInteger.TWO, ctxData(0)}, "donate"));
        var problems = new java.util.ArrayList<String>();
        int vectors = 0, bothRefuse = 0;
        for (Position p : positions) {
            // The honest call: both accept, with the same result.
            String jh = julcRun(p.source(), p.method(), p.julcArgs().apply(p.honest()));
            assertTrue(jh.startsWith("ok:"), p.what() + ": the Java lowering on the honest datum: " + jh);
            assertEquals(jh, "ok:" + value(p.aiken(), p.honest()), p.what() + ": the honest result");
            for (var e : illTyped(p.honest()).entrySet()) {
                vectors++;
                String j = julcRun(p.source(), p.method(), p.julcArgs().apply(e.getValue()));
                var r = eval(p.aiken(), e.getValue());
                if (!(r instanceof EvalResult.Success)) {
                    if (j.equals("refused")) bothRefuse++;
                    continue;   // Aiken refuses: safe whatever the reference does
                }
                Object a = value(p.aiken(), e.getValue());
                if (!j.equals("ok:" + a)) problems.add(p.what() + ", " + e.getKey() + ": Aiken accepts (" + a + "), the Java lowering " + j);
            }
        }
        System.out.println("[aiken] ill-typed same-contract datums: " + vectors + " vectors, " + bothRefuse + " refused by both");
        assertEquals(List.of(), problems);
    }

    /**
     * Review R8 on #243: the richer kinds (R: an enum with fields, a list of records, a Map, an Address, a Value, an
     * Option&lt;Key&gt;, a Credential), every node of each datum mutated ({@link #deep}: another kind, other tags, a field
     * more or less, items and pairs added, reordered, repeated, bytes shorter and longer), at every position (an owned
     * init's shared state, a move's destination and object, an owned action's and destroy's object, an admitted object,
     * an admitting action's instance state, an open action's state). Behind a typed expect, whatever Aiken accepts the
     * Java lowering on JuLC accepts, with the same result.
     */
    @Test
    void richOwnStates_mutatedAtEveryNode_areAcceptedOnlyWhereTheJavaLoweringAcceptsThem() {
        PlutusData tier = c(2, key(0x0c), c(0, i(2)));
        PlutusData notes = new PlutusData.ListData(List.of(c(0, b(new byte[]{1}), key(0x0d)), c(0, b(new byte[]{2}), key(0x0e))));
        PlutusData m = new PlutusData.MapData(List.of(new PlutusData.Pair(b(new byte[]{1}), i(1)), new PlutusData.Pair(b(new byte[]{2}), i(2))));
        PlutusData where = c(0, c(0, key(0x0f)), c(0, c(0, c(0, key(0x10)))));
        PlutusData pot = new PlutusData.MapData(List.of(
                new PlutusData.Pair(b(new byte[0]), new PlutusData.MapData(List.of(new PlutusData.Pair(b(new byte[0]), i(5))))),
                new PlutusData.Pair(key(0x33), new PlutusData.MapData(List.of(new PlutusData.Pair(b(new byte[]{9}), i(2)))))));
        PlutusData who = c(0, key(0x11)), cr = c(1, key(0x12));
        PlutusData state = c(0, key(0x0a), i(3), tier, notes, m, where, pot, who, cr);
        PlutusData seat = c(0, key(0x0a), i(1), tier, notes, m, where, pot, who, cr);
        PlutusData ctx = ctxData(0);
        // Every position here is an own or object state, a destination or an arriving value: D12 class 2 (the typed decode
        // of the states a JOUST validator writes). Class 1 (params, read states) is pinned by theRefuseMoreClasses_*.
        record Position(String what, String aiken, String method, PlutusData honest,
                        java.util.function.Function<PlutusData, PlutusData[]> aikenArgs, java.util.function.Function<PlutusData, Object[]> julcArgs) {
            int d12Class() {
                return 2;
            }
        }
        var positions = List.of(
                new Position("R.issue's shared state", "r_issue", "issue", state, d -> new PlutusData[]{d}, d -> new Object[]{d, ctx}),
                new Position("R.raise's destination (into)", "r_raise", "raise", state, d -> new PlutusData[]{seat, d}, d -> new Object[]{seat, d, ctx}),
                new Position("R.raise's object (unread)", "r_raise", "raise", seat, d -> new PlutusData[]{d, state}, d -> new Object[]{d, state, ctx}),
                new Position("R.keep's object", "r_keep", "keep", seat, d -> new PlutusData[]{d}, d -> new Object[]{d}),
                new Position("R.take's arriving object", "r_take", "take", seat, d -> new PlutusData[]{state, d}, d -> new Object[]{state, new byte[]{1}, d, ctx}),
                new Position("R.take's instance state (admits)", "r_take", "take", state, d -> new PlutusData[]{d, seat}, d -> new Object[]{d, new byte[]{1}, seat, ctx}),
                new Position("R.bump's state", "r_bump", "bump", state, d -> new PlutusData[]{d}, d -> new Object[]{d}),
                new Position("R.leave's object", "r_leave", "leave", seat, d -> new PlutusData[]{d}, d -> new Object[]{d, ctx}));
        var problems = new java.util.ArrayList<String>();
        var byPosition = new LinkedHashMap<String, int[]>();   // vectors, refused by both, by Aiken only, accepted by both
        int vectors = 0, bothRefuse = 0, aikenOnlyRefuses = 0, bothAccept = 0;
        for (Position p : positions) {
            int[] row = byPosition.computeIfAbsent(p.what() + " | class " + p.d12Class(), k -> new int[4]);
            String jh = julcRun(R, p.method(), p.julcArgs().apply(p.honest()));
            assertTrue(jh.startsWith("ok:"), p.what() + ": the Java lowering on the honest datum: " + jh);
            assertEquals(jh, "ok:" + value(p.aiken(), p.aikenArgs().apply(p.honest())), p.what() + ": the honest result");
            for (var e : deep(p.honest()).entrySet()) {
                vectors++;
                row[0]++;
                String j = julcRun(R, p.method(), p.julcArgs().apply(e.getValue()));
                PlutusData[] args = p.aikenArgs().apply(e.getValue());
                if (!(eval(p.aiken(), args) instanceof EvalResult.Success)) {
                    if (j.equals("refused")) {
                        bothRefuse++;
                        row[1]++;
                    } else {
                        aikenOnlyRefuses++;
                        row[2]++;
                    }
                    continue;
                }
                Object a = value(p.aiken(), args);
                if (!j.equals("ok:" + a)) problems.add(p.what() + ", " + e.getKey() + ": Aiken accepts (" + a + "), the Java lowering " + j);
                else {
                    bothAccept++;
                    row[3]++;
                }
            }
        }
        System.out.println("[aiken] rich own states, every node mutated: " + vectors + " vectors, " + bothRefuse + " refused by both, "
                + aikenOnlyRefuses + " by Aiken only (all D12 class 2), " + bothAccept + " accepted by both alike");
        byPosition.forEach((k, r) -> System.out.println("[aiken] rich | " + k + " | " + r[0] + " | " + r[1] + " | " + r[2] + " | " + r[3]));
        assertEquals(List.of(), problems);
        assertTrue(vectors > 1000 && aikenOnlyRefuses > 0, vectors + " vectors");
    }

    /** Every node of {@code d} mutated: another kind, other tags, a field more or less, items and pairs added, reordered. */
    static Map<String, PlutusData> deep(PlutusData d) {
        var out = new LinkedHashMap<String, PlutusData>();
        deep(d, "", x -> x, out);
        return out;
    }

    private static void deep(PlutusData n, String path, java.util.function.Function<PlutusData, PlutusData> put, Map<String, PlutusData> out) {
        PlutusData one = b(new byte[]{1});
        if (!path.isEmpty()) {
            if (!(n instanceof PlutusData.IntData)) out.put(path + " an int", put.apply(i(1)));
            if (!(n instanceof PlutusData.BytesData)) out.put(path + " bytes", put.apply(one));
            if (!(n instanceof PlutusData.ConstrData)) out.put(path + " constr 0", put.apply(c(0)));
            if (!(n instanceof PlutusData.ListData)) out.put(path + " a list", put.apply(new PlutusData.ListData(List.of())));
            if (!(n instanceof PlutusData.MapData)) out.put(path + " a map", put.apply(new PlutusData.MapData(List.of())));
        }
        switch (n) {
            case PlutusData.BytesData bd -> {
                if (bd.value().length > 0) out.put(path + " a byte shorter", put.apply(b(java.util.Arrays.copyOf(bd.value(), bd.value().length - 1))));
                out.put(path + " 33 bytes", put.apply(b(new byte[33])));
            }
            case PlutusData.IntData id -> {
                out.put(path + " negative", put.apply(i(-1)));
                out.put(path + " zero", put.apply(i(0)));
            }
            case PlutusData.ConstrData cd -> {
                var fs = cd.fields();
                for (int t : new int[]{0, 1, 2, 3, 7}) if (t != cd.tag()) out.put(path + " tag " + t, put.apply(new PlutusData.ConstrData(t, fs)));
                var more = new java.util.ArrayList<>(fs);
                more.add(i(9));
                out.put(path + " a field more", put.apply(new PlutusData.ConstrData(cd.tag(), more)));
                if (!fs.isEmpty()) out.put(path + " a field less", put.apply(new PlutusData.ConstrData(cd.tag(), fs.subList(0, fs.size() - 1))));
                for (int k = 0; k < fs.size(); k++) {
                    int at = k;
                    deep(fs.get(k), path + "/" + k, x -> put.apply(with(cd, at, x)), out);
                }
            }
            case PlutusData.ListData l -> {
                var items = new java.util.ArrayList<>(l.items());
                items.add(one);
                out.put(path + " + a bytes item", put.apply(new PlutusData.ListData(items)));
                items = new java.util.ArrayList<>(l.items());
                items.add(0, i(1));
                out.put(path + " an int item first", put.apply(new PlutusData.ListData(items)));
                if (l.items().size() > 1) {
                    items = new java.util.ArrayList<>(l.items());
                    java.util.Collections.reverse(items);
                    out.put(path + " reversed", put.apply(new PlutusData.ListData(items)));
                }
                for (int k = 0; k < l.items().size(); k++) {
                    int at = k;
                    deep(l.items().get(k), path + "[" + k + "]", x -> {
                        var c2 = new java.util.ArrayList<>(l.items());
                        c2.set(at, x);
                        return put.apply(new PlutusData.ListData(c2));
                    }, out);
                }
            }
            case PlutusData.MapData md -> {
                var es = md.entries();
                java.util.function.Function<List<PlutusData.Pair>, PlutusData> mk = ps -> put.apply(new PlutusData.MapData(ps));
                var x = new java.util.ArrayList<>(es);
                x.add(new PlutusData.Pair(i(1), i(1)));
                out.put(path + " + int->int", mk.apply(x));
                x = new java.util.ArrayList<>(es);
                x.add(new PlutusData.Pair(one, one));
                out.put(path + " + bytes->bytes", mk.apply(x));
                x = new java.util.ArrayList<>(es);
                x.add(new PlutusData.Pair(b(new byte[33]), i(1)));
                out.put(path + " + 33 bytes->1", mk.apply(x));
                if (es.size() > 1) {
                    x = new java.util.ArrayList<>(es);
                    java.util.Collections.reverse(x);
                    out.put(path + " reversed", mk.apply(x));
                }
                if (!es.isEmpty()) {
                    x = new java.util.ArrayList<>(es);
                    x.add(es.get(0));
                    out.put(path + " first pair repeated", mk.apply(x));
                }
                for (int k = 0; k < es.size(); k++) {
                    int at = k;
                    deep(es.get(k).key(), path + "{" + k + "}.key", y -> {
                        var c2 = new java.util.ArrayList<>(es);
                        c2.set(at, new PlutusData.Pair(y, es.get(at).value()));
                        return mk.apply(c2);
                    }, out);
                    deep(es.get(k).value(), path + "{" + k + "}.value", y -> {
                        var c2 = new java.util.ArrayList<>(es);
                        c2.set(at, new PlutusData.Pair(es.get(at).key(), y));
                        return mk.apply(c2);
                    }, out);
                }
            }
        }
    }

    /**
     * The coordinator's strict-loops check: a walk that stops early (Aiken's list.any/all/find/has, a map's any/all,
     * jmap's get/has) over a state whose element past the stopping point is malformed. The Java lowering walks the same
     * way (recursive helpers over || and &&, JuLC's lookup): neither side reads past the stopping point, so whatever
     * Aiken accepts JuLC accepts, with the same result (measured 2026-12-20: no walk diverges).
     */
    @Test
    void walksThatStopEarly_acceptOnlyWhatTheJavaLoweringAccepts() {
        PlutusData one = i(1), bad = b(new byte[]{1});
        java.util.function.BiFunction<List<PlutusData>, List<PlutusData[]>, PlutusData> seat = (xs, m) -> {
            var pairs = new java.util.ArrayList<PlutusData.Pair>();
            for (PlutusData[] e : m) pairs.add(new PlutusData.Pair(e[0], e[1]));
            return c(0, key(0x0a), i(0), new PlutusData.ListData(xs), new PlutusData.MapData(pairs));
        };
        List<PlutusData> goodXs = List.of(one, i(2)), badXs = List.of(one, bad);
        List<PlutusData[]> goodM = List.of(new PlutusData[]{b(new byte[]{1}), one}, new PlutusData[]{b(new byte[]{2}), i(2)});
        var badMs = new LinkedHashMap<String, List<PlutusData[]>>();
        badMs.put("a later value of another kind", List.of(new PlutusData[]{b(new byte[]{1}), one}, new PlutusData[]{b(new byte[]{2}), bad}));
        badMs.put("a later key of another kind", List.of(new PlutusData[]{b(new byte[]{1}), one}, new PlutusData[]{i(7), i(2)}));
        var problems = new java.util.ArrayList<String>();
        int vectors = 0, accepted = 0;
        for (String mth : List.of("anyx", "allx", "findx", "hasx", "anym", "allm", "getm", "hasm")) {
            boolean onList = mth.endsWith("x");
            PlutusData honest = seat.apply(goodXs, goodM);
            String jh = julcRun(Q, mth, honest);
            assertEquals(jh, "ok:" + value("q_" + mth, honest), mth + ": the honest result");
            var cases = new LinkedHashMap<String, PlutusData>();
            if (onList) cases.put("a later item of another kind", seat.apply(badXs, goodM));
            else badMs.forEach((k, m) -> cases.put(k, seat.apply(goodXs, m)));
            for (var e : cases.entrySet()) {
                vectors++;
                if (!(eval("q_" + mth, e.getValue()) instanceof EvalResult.Success)) continue;
                accepted++;
                Object a = value("q_" + mth, e.getValue());
                String j = julcRun(Q, mth, e.getValue());
                if (!j.equals("ok:" + a)) problems.add(mth + ", " + e.getKey() + ": Aiken accepts (" + a + "), the Java lowering " + j);
            }
        }
        System.out.println("[aiken] walks that stop early: " + vectors + " vectors, " + accepted + " accepted by Aiken (and so by JuLC)");
        assertTrue(accepted > 0, "the vectors reach past a walk's stopping point");
        assertEquals(List.of(), problems);
    }
}
