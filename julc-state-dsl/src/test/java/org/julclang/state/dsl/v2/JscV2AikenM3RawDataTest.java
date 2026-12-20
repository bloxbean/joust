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
                  RegStaking { deposit } => (deposit ?? 0) == 5,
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
                return p.deposit > 0 && match p.governanceAction {
                  UpdateCommittee { newQuorum } => newQuorum.numerator * 2 > newQuorum.denominator,
                  TreasuryWithdrawals { withdrawals } => withdrawals.fold(0, (acc, k, v) => acc + v) <= 100,
                  _ => true
                }
              }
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
        String probes = """
                use cardano/address as caddr
                use cardano/governance.{GovernanceActionId, ProposalProcedure, Vote, Voter}
                use joust/context.{Ctx}
                use joust/ledger.{TxCert}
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

                const own = #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

                const pool = #"0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"

                fn ctx() -> Ctx {
                  Ctx { caller: own, received: 0, balance: 0, valid_from: 0, valid_to: 10 }
                }

                fn gp() -> g_t.Config {
                  g_t.Config { pool, banned: #"bb", gov: caddr.Script(own) }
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

                pub fn g_cert(c: TxCert) -> Bool {
                  g.cert(gp(), c)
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

                // A proposal holds opaque types (ProtocolParametersUpdate, Rational): no export boundary may name it, so the
                // probe takes its data and decodes it with the stdlib's type, as the validator's script context does.
                pub fn g_rail(d: Data) -> Bool {
                  expect p: ProposalProcedure = d
                  g.rail(gp(), p)
                }

                pub fn g_take(amount: Int) -> Data {
                  let s = g.take(gp(), amount, own)
                  let d: Data = s
                  d
                }

                pub fn o_issue(f: o_t.State) -> Data {
                  let s = o.issue(f, 2, ctx())
                  let d: Data = s
                  d
                }

                pub fn o_raise(s: o_t.Seat) -> Data {
                  let r = o.raise(s, o_t.State { owner: own, seats: 3 }, 1, ctx())
                  let d: Data = r
                  d
                }

                pub fn o_raise_into(to: o_t.State) -> Data {
                  let r = o.raise(o_t.Seat { owner: own, level: 1 }, to, 1, ctx())
                  let d: Data = r
                  d
                }

                pub fn o_leave(s: o_t.Seat) -> Data {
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

                pub fn p_issue(f: p_t.State) -> Data {
                  let r = pc.issue(f, ctx())
                  let d: Data = r
                  d
                }

                pub fn p_raise_into(to: p_t.State) -> Data {
                  let r = pc.raise(p_seat(), to, ctx())
                  let d: Data = r
                  d
                }

                pub fn p_keep(s: p_t.Seat) -> Data {
                  let r = pc.keep(s)
                  let d: Data = r
                  d
                }

                pub fn p_take(s: p_t.Seat) -> Data {
                  let r = pc.take(p_state(), #"01", s, ctx())
                  let d: Data = r
                  d
                }

                pub fn p_leave(s: p_t.Seat) -> Data {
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

                pub fn o_seat(s: o_t.Seat) -> Data {
                  let r = o.take(o_t.State { owner: own, seats: 3 }, #"01", s, ctx())
                  let d: Data = r
                  d
                }
                """.replace("%V2%", v2.modulePath()).replace("%G%", g.modulePath()).replace("%O%", o.modulePath()).replace("%P%", pc.modulePath()).replace("%Q%", qc.modulePath());
        dir = tmp.resolve("m3raw");
        JscV2AikenCompileTest.project(dir, List.of(v1, v2, g, o, pc, qc), Map.of("lib/raw/probes.ak", probes));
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

    static EvalResult eval(String fn, PlutusData arg) {
        return VM.evaluate(Program.plutusV3(Term.apply(fn(fn).term(), Term.const_(Constant.data(arg)))));
    }

    /** "ok" or "refused". */
    static String run(String fn, PlutusData arg) {
        return eval(fn, arg) instanceof EvalResult.Success ? "ok" : "refused";
    }

    /** The value of a call that succeeds, as data (a Bool as constr 0 or 1, a record as its data). */
    static Object value(String fn, PlutusData arg) {
        var r = eval(fn, arg);
        assertInstanceOf(EvalResult.Success.class, r, fn + " on " + arg);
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
    @Test
    void aCertificate_withSomeDepositOrSomeRefund_getsJulcsVerdict() {
        PlutusData cred = script(1);
        Interpreter.CredV credV = new Interpreter.CredV(true, Interpreter.Bytes.of(fill(28, 1)));
        Interpreter.Bytes pool = Interpreter.Bytes.of(fill(28, 0x0c)), other = Interpreter.Bytes.of(fill(28, 0x0d));
        var vectors = new LinkedHashMap<String, Object[]>();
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
        var params = new Interpreter.Rec(Ir.PARAMS, List.of(pool, Interpreter.Bytes.of(new byte[]{(byte) 0xbb}), credV));
        var interp = new Interpreter(p, Interpreter.JDK_HASHES).withParams(params);
        int some = 0;
        for (var e : vectors.entrySet()) {
            boolean julc = (Boolean) interp.transition("cert", null, List.of(e.getValue()[1]), null).value();
            assertEquals(julc ? TRUE : FALSE, value("g_cert", (PlutusData) e.getValue()[0]), e.getKey() + ": the interpreter's verdict");
            if (e.getKey().contains("Some")) some++;
        }
        assertEquals(4, some);
        assertEquals(TRUE, value("g_cert", c(0, cred, c(0, i(5)))), "Some(deposit) decodes and is read");
        assertEquals(TRUE, value("g_cert", c(1, cred, c(0, i(7)))), "Some(refund) decodes and is read");
        refuses("g_cert", Map.of("a deposit that is not an option", c(0, cred, b(new byte[]{5})),
                "a refund that is not an option", c(1, cred, i(7))));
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

    /**
     * The coordinator's rule for the same contract's datums (an owned object, the shared state, a move's destination, an
     * admitted object): whatever ill-typed data reaches the generated transition, it accepts only what the Java lowering
     * (compiled by JuLC) accepts, with the same result. Each position is mutated in read and unread fields alike (Seat's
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
                new Position("P.leave's object", P, "p_leave", full, d -> new Object[]{d, ctxData(5)}, "leave"));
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
