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

    @BeforeAll
    static void project() throws Exception {
        JscV2AikenCompileTest.compiler();
        var mods = JscModules.of(Map.of("t/m3raw/V1.jsc", V1, "t/m3raw/V2.jsc", V2));
        var v1 = JscV2.lowerAiken(V1, "V1.jsc", "t/m3raw/V1.jsc", mods, JavaLibraries.NONE);
        var v2 = JscV2.lowerAiken(V2, "V2.jsc", "t/m3raw/V2.jsc", mods, JavaLibraries.NONE);
        var g = JscV2.lowerAiken(G, "G.jsc");
        var o = JscV2.lowerAiken(O, "O.jsc");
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

                pub fn o_seat(s: o_t.Seat) -> Data {
                  let r = o.take(o_t.State { owner: own, seats: 3 }, #"01", s, ctx())
                  let d: Data = r
                  d
                }
                """.replace("%V2%", v2.modulePath()).replace("%G%", g.modulePath()).replace("%O%", o.modulePath());
        dir = tmp.resolve("m3raw");
        JscV2AikenCompileTest.project(dir, List.of(v1, v2, g, o), Map.of("lib/raw/probes.ak", probes));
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
}
