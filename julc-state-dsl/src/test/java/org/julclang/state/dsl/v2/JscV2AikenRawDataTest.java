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
              state { owner: Key, tag: Bytes, n: Int }
              init() { return { owner: caller, tag: #00, n: 0 } }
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
        var l = JscV2.lowerAiken(leaves(), "L.jsc");
        var q = JscV2.lowerAiken(Q, "Q.jsc");
        var kk = JscV2.lowerAiken(kept(), "K.jsc");
        var m5 = JscModules.of(Map.of("t/raw/S.jsc", S, "t/raw/RR.jsc", RR));
        var src = JscV2.lowerAiken(S, "S.jsc", "t/raw/S.jsc", m5, JavaLibraries.NONE);
        var rr = JscV2.lowerAiken(RR, "RR.jsc", "t/raw/RR.jsc", m5, JavaLibraries.NONE);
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
                use %L%/transitions as l
                use %L%/types as l_t
                use %Q%/transitions as q
                use %K%/transitions as kk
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

                pub fn rr_copy(t: rr_t.S_State) -> Data {
                  let cfg = rr_t.Config { src: ForeignInstance { policy: jar_pol, instance: inst } }
                  let s = rr.copy(rr_t.State { owner: own, tag: #"", n: 0 }, cfg, t)
                  let d: Data = s
                  d
                }

                pub fn p_init(params: p_t.Config) -> Data {
                  let s = p.init(params, ctx(0))
                  let d: Data = s
                  d
                }
                """.replace("%TIPS%", module(tips)).replace("%INBOX%", module(inbox)).replace("%KIOSK%", module(kiosk))
                .replace("%TIPPER%", module(tipper)).replace("%P%", module(p)).replace("%L%", module(l)).replace("%Q%", module(q)).replace("%K%", module(kk)).replace("%RR%", module(rr)).replace("%LEAVES%", leafProbes());
        dir = tmp.resolve("raw");
        JscV2AikenCompileTest.project(dir, List.of(tips, inbox, kiosk, tipper, p, l, q, src, rr, kk), Map.of("lib/raw/probes.ak", probes));
    }

    @org.junit.jupiter.api.AfterAll
    static void report() {
        System.out.println("[aiken] raw data: " + cases + " generated-function calls on raw data, " + refused + " refused as the JuLC side refuses them");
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
        PlutusData t = c(0, b(fill(28, 0x0A)), b(new byte[]{4}), i(9));
        if (!run("rr_copy", t).equals("ok")) problems.add("rr_copy: the honest read state is refused");
        if (run("rr_copy", with(t, 1, i(4))).equals("ok")) problems.add("rr_copy: a read state's tag (Bytes) of an integer is accepted");
        if (run("rr_copy", with(t, 2, b(new byte[]{9}))).equals("ok")) problems.add("rr_copy: a read state's n (Int) of bytes is accepted");
        assertEquals(List.of(), problems);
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
}
