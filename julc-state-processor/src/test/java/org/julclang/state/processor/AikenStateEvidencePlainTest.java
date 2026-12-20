package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenStateEvidence.c;
import static org.julclang.state.processor.AikenStateEvidence.illTyped;
import static org.julclang.state.processor.AikenStateEvidence.with;

/**
 * Review R2 on #243, the coordinator's evidence for the M1/M2 plain state: an action's or destroy's state, ill-typed in
 * every way (the M1 leaf kinds of contract S, and an M2 state T with a map and an address), against the composed
 * validators of m2b's processor over its own emitter (no entry decode of the plain state). Each vector's transaction
 * carries the continuing output (or the payouts) the Aiken transition computes for it, so only the validator's own checks
 * can refuse. Whatever Aiken's validator accepts, JuLC's must accept.
 */
class AikenStateEvidencePlainTest {

    static final String S = """
            jsc 1
            package t.plainev

            type Pt = { a: Int, b: Bytes }
            enum Mode { Plain, Weighted { factor: Int } }

            contract S {
              state { owner: Key, tag: Bytes, n: Int, live: Bool, note: Option<Int>, xs: List<Int>, pt: Pt, mode: Mode }

              init() {
                return { owner: caller, tag: #, n: 0, live: true, note: None, xs: [], pt: Pt { a: 0, b: # }, mode: Plain }
              }

              action bump() open { return { ...state, n: n + 1 } }

              action addA() open { return { ...state, n: n + pt.a } }

              action weigh() open { return { ...state, n: match mode { Plain => 0, Weighted { factor } => factor } } }

              action fresh() open {
                return { owner: caller, tag: #, n: 0, live: false, note: None, xs: [], pt: Pt { a: 1, b: #01 }, mode: Plain }
              }

              action pick() open { return { owner, tag, n: (note ?? 0) + xs.length, live: !live, note, xs, pt, mode } }

              destroy close() only owner { pay(owner, balance) }
            }
            """;

    static final String T = """
            jsc 1
            package t.plainev

            import { paymentKey } from "std/address"

            contract T {
              state { owner: Key, m: Map<Bytes, Int>, who: Address, n: Int }

              init(w: Address) { return { owner: caller, m: Map.empty(), who: w, n: 0 } }

              action bump() open { return { ...state, n: n + 1 } }

              action peek() open { return { owner, m, who, n: m.get(#01) ?? 0 } }

              action hand() only owner { return { ...state, owner: paymentKey(who) ?? owner } }
            }
            """;

    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static AikenDslDifferential.Built built;
    static final Map<String, Map<String, Program>> PROBES = new LinkedHashMap<>();
    static final Map<String, Map<String, AikenStateEvidence.Signature>> SIGS = new LinkedHashMap<>();
    static final Map<String, String> VALIDATORS = new LinkedHashMap<>();

    @BeforeAll
    static void build() throws Exception {
        var s = new LinkedHashMap<String, String>();
        s.put("t/plainev/S.jsc", S);
        s.put("t/plainev/T.jsc", T);
        built = AikenDslDifferential.build(s, List.of("t.plainev.S", "t.plainev.T"));
        Path project = AikenStateEvidence.project(built.work());
        for (String k : List.of("S", "T")) {
            String lower = k.toLowerCase();
            String tr = Files.readString(project.resolve("lib/t/plainev/" + lower + "/transitions.ak"));
            assertTrue(!tr.contains("state__checked") && !tr.contains("#state:"), k + ": no entry decode of the plain state");
            var sigs = AikenStateEvidence.transitions(project, "t/plainev/" + lower + "/transitions");
            SIGS.put(k, sigs);
            PROBES.put(k, AikenStateEvidence.probes(AikenTestSupport.aiken(), project, "t/plainev/" + lower + "/transitions",
                    "t/plainev/" + lower + "/types", sigs));
            VALIDATORS.put(k, Files.readString(project.resolve("validators/" + lower + ".ak")));
        }
    }

    // ------------------------------------------------------------------ data

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData ref(TxOutRef r) {
        return PlutusData.constr(0, b(r.txId().hash()), PlutusData.integer(r.index()));
    }

    static PlutusData ctx(long received, long balance) {
        return PlutusData.constr(0, b(ALICE), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static TxOut stateOut(PlutusData datum, long lovelace) {
        return new TxOut(script(), Value.lovelace(BigInteger.valueOf(lovelace)).merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID),
                BigInteger.ONE)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static long minAda(String k) {
        return built.irs().get(k).minAda();
    }

    static PlutusData honest(String k) {
        PlutusData key = b(ALICE);
        if (k.equals("S")) {
            return c(0, key, b(new byte[]{7}), i(3), c(1), c(0, i(4)), PlutusData.list(i(1), i(2)), c(0, i(5), b(new byte[]{9})), c(1, i(6)));
        }
        PlutusData addr = c(0, c(0, key), c(1));   // Address { PubKeyCredential(alice), None }
        PlutusData m = PlutusData.map(new PlutusData.Pair(b(new byte[]{1}), i(5)), new PlutusData.Pair(b(new byte[]{2}), i(6)));
        return c(0, key, m, addr, i(3));
    }

    /** The redeemer constructor of {@code method} in the validator's Calls (its declaration order), with the fields it carries. */
    static int callIndex(String k, String method) {
        String v = VALIDATORS.get(k);
        String calls = v.substring(v.indexOf("pub type Calls {"), v.indexOf("\n}", v.indexOf("pub type Calls {")) + 2);
        var m = java.util.regex.Pattern.compile("\\n\\s+Call(\\w+)").matcher(calls);
        int n = 0;
        while (m.find()) {
            if (m.group(1).equalsIgnoreCase(method)) return n;
            n++;
        }
        throw new AssertionError(k + ": no call " + method + " in " + calls);
    }

    /** Whether {@code method}'s Calls constructor carries a ctx (it has fields in the validator). */
    static boolean takesCtx(String k, String method) {
        String v = VALIDATORS.get(k);
        var m = java.util.regex.Pattern.compile("\\n\\s+Call" + Character.toUpperCase(method.charAt(0)) + method.substring(1) + "( \\{[^}]*})?\\n").matcher(v);
        assertTrue(m.find(), method);
        return m.group(1) != null && m.group(1).contains("ctx");
    }

    // ------------------------------------------------------------------ the transactions

    static final long IN = 20_000_000;

    /** An action on the instance: the state input, the continuing output with the Aiken transition's result for {@code state}. */
    static PlutusData actionTx(String k, String method, PlutusData state) {
        boolean withCtx = takesCtx(k, method);
        PlutusData cx = ctx(0, IN - minAda(k));
        String fn = AikenNamesProbe.value(method);
        var sig = SIGS.get(k).get(fn);
        Object[] args = sig.types().contains("Ctx") ? new Object[]{state, cx} : new Object[]{state};
        PlutusData next = AikenStateEvidence.call(PROBES.get(k), fn, args);
        Object[] honestArgs = sig.types().contains("Ctx") ? new Object[]{honest(k), cx} : new Object[]{honest(k)};
        if (next instanceof PlutusData.ConstrData cd && cd.fields().size() == 2 && sig.types().size() > 0 && VALIDATORS.get(k).contains("Outcome")) {
            next = cd.fields().get(0);
        }
        PlutusData out = next != null ? next : AikenStateEvidence.call(PROBES.get(k), fn, honestArgs);
        PlutusData redeemer = withCtx ? c(callIndex(k, method), cx) : c(callIndex(k, method));
        var sb = ScriptContextTestBuilder.spending(OWN, state).redeemer(redeemer).validRange(window())
                .input(new TxInInfo(OWN, stateOut(state, IN)))
                .output(stateOut(out, IN))
                .signer(new PubKeyHash(ALICE));
        return sb.buildPlutusData();
    }

    /** S.close: the payouts the Aiken transition computes, the instance token burned. */
    static PlutusData closeTx(PlutusData state) {
        PlutusData cx = ctx(0, IN);
        PlutusData payouts = AikenStateEvidence.call(PROBES.get("S"), "close", state, cx);
        var sb = ScriptContextTestBuilder.spending(OWN, state).redeemer(c(callIndex("S", "close"), cx)).validRange(window())
                .input(new TxInInfo(OWN, stateOut(state, IN)))
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE.negate()))
                .signer(new PubKeyHash(ALICE));
        var list = payouts instanceof PlutusData.ListData l ? l.items() : List.<PlutusData>of(c(0, b(ALICE), i(IN)));
        for (PlutusData p : list) {
            var f = ((PlutusData.ConstrData) p).fields();
            byte[] to = f.get(0) instanceof PlutusData.BytesData bd && bd.value().length == 28 ? bd.value() : ALICE;
            BigInteger q = f.get(1) instanceof PlutusData.IntData id ? id.value() : BigInteger.valueOf(IN);
            sb.output(new TxOut(wallet(to), Value.lovelace(q), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty()));
        }
        return sb.buildPlutusData();
    }

    /** M2 map and address mutations beyond the generic ones: a key or value of another kind, keys out of order or repeated. */
    static Map<String, PlutusData> mapAndAddress(PlutusData t) {
        var out = new LinkedHashMap<String, PlutusData>();
        PlutusData one = b(new byte[]{1}), two = b(new byte[]{2});
        out.put("m: a value of another kind", with(t, 1, PlutusData.map(new PlutusData.Pair(one, b(new byte[]{5})), new PlutusData.Pair(two, i(6)))));
        out.put("m: a later value of another kind", with(t, 1, PlutusData.map(new PlutusData.Pair(one, i(5)), new PlutusData.Pair(two, two))));
        out.put("m: a key of another kind", with(t, 1, PlutusData.map(new PlutusData.Pair(i(1), i(5)), new PlutusData.Pair(two, i(6)))));
        out.put("m: keys descending", with(t, 1, PlutusData.map(new PlutusData.Pair(two, i(6)), new PlutusData.Pair(one, i(5)))));
        out.put("m: a key repeated", with(t, 1, PlutusData.map(new PlutusData.Pair(one, i(5)), new PlutusData.Pair(one, i(6)))));
        out.put("who: a credential of tag 2", with(t, 2, c(0, c(2, b(ALICE)), c(1))));
        out.put("who: a key of 27 bytes", with(t, 2, c(0, c(0, b(new byte[27])), c(1))));
        out.put("who: a stake part of tag 2", with(t, 2, c(0, c(0, b(ALICE)), c(2))));
        out.put("who: a pointer", with(t, 2, c(0, c(0, b(ALICE)), c(0, c(1, i(1), i(2), i(3))))));
        out.put("who: a credential with an int hash", with(t, 2, c(0, c(0, i(1)), c(1))));
        out.put("owner: 27 bytes", with(t, 0, b(new byte[27])));
        return out;
    }

    record Position(String contract, String name, java.util.function.Function<PlutusData, PlutusData> tx,
                    java.util.function.Function<PlutusData, Boolean> transitionAccepts) {}

    static List<Position> positions() {
        var out = new ArrayList<Position>();
        for (String m : List.of("bump", "addA", "weigh", "fresh", "pick")) {
            String fn = AikenNamesProbe.value(m);
            out.add(new Position("S", m + " (action)", d -> actionTx("S", m, d), d -> accepts("S", fn, d)));
        }
        out.add(new Position("S", "close (destroy)", AikenStateEvidencePlainTest::closeTx, d -> accepts("S", "close", d)));
        for (String m : List.of("bump", "peek", "hand")) {
            out.add(new Position("T", m + " (action)", d -> actionTx("T", m, d), d -> accepts("T", m, d)));
        }
        return out;
    }

    static boolean accepts(String k, String method, PlutusData state) {
        var sig = SIGS.get(k).get(method);
        Object[] args = sig.types().contains("Ctx") ? new Object[]{state, ctx(0, IN - minAda(k))} : new Object[]{state};
        return AikenStateEvidence.call(PROBES.get(k), method, args) != null;
    }

    /** The Aiken name of a .jsc method (snake case). */
    static final class AikenNamesProbe {
        static String value(String m) {
            return m.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase();
        }
    }

    @Test
    void anIllTypedPlainState_isAcceptedByTheComposedAikenValidatorOnlyWhereJulcsAccepts() {
        var table = new StringBuilder(AikenStateEvidence.HEADER + "\n");
        var all = new ArrayList<String>();
        int total = 0, totalAccepted = 0;
        for (Position p : positions()) {
            Program j = built.julc(p.contract()), a = built.aiken(p.contract());
            PlutusData honestTx = p.tx().apply(honest(p.contract()));
            EvalResult hj = ValidatorTest.evaluate(j, honestTx), ha = ValidatorTest.evaluate(a, honestTx);
            assertTrue(hj.isSuccess() && ha.isSuccess(), p.contract() + " " + p.name() + ": the honest transaction: JuLC " + hj + " / Aiken " + ha);
            var vectors = new LinkedHashMap<>(illTyped(honest(p.contract())));
            if (p.contract().equals("T")) vectors.putAll(mapAndAddress(honest("T")));
            var t = new AikenStateEvidence.Tally();
            for (var e : vectors.entrySet()) {
                t.vectors++;
                boolean alone = p.transitionAccepts().apply(e.getValue());
                if (alone) t.transitionAccepts++;
                PlutusData tx = p.tx().apply(e.getValue());
                boolean rj = ValidatorTest.evaluate(j, tx).isSuccess(), ra = ValidatorTest.evaluate(a, tx).isSuccess();
                if (alone && !ra) t.refusedAtEntry++;
                if (!ra && !rj) t.bothRefuse++;
                else if (!ra) t.aikenRefusesOnly++;
                else if (rj) {
                    t.bothAccept++;
                    System.out.println("[evidence] both accept: " + p.contract() + " " + p.name() + ", " + e.getKey());
                } else {
                    t.aikenAcceptsOnly++;
                    t.divergences.add(p.contract() + " " + p.name() + ", " + e.getKey());
                }
            }
            total += t.vectors;
            totalAccepted += t.transitionAccepts;
            table.append(t.row(p.contract() + " " + p.name())).append("\n");
            all.addAll(t.divergences);
        }
        System.out.println("[evidence] M1/M2 composed validators (m2b processor and emitter, no plain-state decode): " + total + " vectors, "
                + totalAccepted + " accepted by the Aiken transition alone, " + all.size() + " accepted by Aiken's validator and refused by JuLC's\n" + table);
        assertEquals(List.of(), all);
    }
}
