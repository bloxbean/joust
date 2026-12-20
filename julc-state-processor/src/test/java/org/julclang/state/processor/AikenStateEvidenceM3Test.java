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
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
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

/**
 * Review R2 on #243, the coordinator's evidence: the ill-typed own-state vectors of JscV2AikenM3RawDataTest (contracts O
 * and P, every position: the shared state of an owned init, an owned action's object, a move's destination, an admitted
 * object, an owned destroy's object; and, for C1, the instance state of the admitting action) against the composed
 * validators. The transitions decode no state at entry (#243 r1 removed {@code #state:}): the validator's typed
 * {@code expect} is the own-state check (I2). Each vector's transaction carries the continuing output the Aiken transition
 * computes for it, so only the validator's own checks can refuse. Whatever Aiken's validator accepts, JuLC's must accept,
 * and in every position the validator refuses some vector the transition alone accepts (review R6 on #243 r2).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenStateEvidenceM3Test {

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

              action take(id: Bytes, seat: Seat) admits Seat {
                return { ...state, seats: seats + seat.level }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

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

              action take(id: Bytes, seat: Seat) admits Seat {
                return { owner: seat.owner, tag: seat.tag, seats: seat.level, live: seat.live, note: seat.note, xs: seat.xs }
              }

              owned destroy Seat.leave() only owner {
                pay(owner, balance)
              }
            }
            """;

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x6D);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] INST_A = AikenEvaluationOrderTest.fill(32, 0x1A);
    static final byte[] INST_B = AikenEvaluationOrderTest.fill(32, 0x1B);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.TWO);
    static final TxOutRef A_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2A)), BigInteger.ZERO);
    static final TxOutRef B_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef OBJ_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ONE);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final BigInteger LV = BigInteger.TWO, BY = BigInteger.ONE;

    static AikenDslDifferential.Built built;
    static final Map<String, Map<String, Program>> PROBES = new LinkedHashMap<>();
    static byte[] objId;

    @BeforeAll
    static void build() throws Exception {
        var s = new LinkedHashMap<String, String>();
        s.put("t/m3raw/O.jsc", O);
        s.put("t/m3raw/P.jsc", P);
        built = AikenDslDifferential.build(s, List.of("t.m3raw.O", "t.m3raw.P"));
        Path project = AikenStateEvidence.project(built.work());
        for (String k : List.of("O", "P")) {
            String lower = k.toLowerCase();
            // The transitions decode no state at entry (#243 r1 removed #state:): the validator's typed expect is the only check.
            String tr = Files.readString(project.resolve("lib/t/m3raw/" + lower + "/transitions.ak"));
            assertTrue(!tr.contains("state__checked") && !tr.contains("#state:"), k + ": the transitions decode no state at entry (#state: is gone)");
            var sigs = AikenStateEvidence.transitions(project, "t/m3raw/" + lower + "/transitions");
            PROBES.put(k, AikenStateEvidence.probes(AikenTestSupport.aiken(), project, "t/m3raw/" + lower + "/transitions",
                    "t/m3raw/" + lower + "/types", sigs));
        }
        objId = AikenOwnedEvaluationTest.objectId(SEED);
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

    static PlutusData ctx(long balance) {
        return PlutusData.constr(0, b(ALICE), i(0), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static TxOut at(byte[] name, PlutusData datum, long lovelace) {
        return AikenOwnedEvaluationTest.at(POLICY, name, datum, lovelace);
    }

    static Value token(byte[] name, long q) {
        return Value.singleton(new PolicyId(POLICY), new TokenName(name), BigInteger.valueOf(q));
    }

    static PlutusData holding(byte[] instance, PlutusData seat) {
        return PlutusData.constr(0, b(instance), seat);
    }

    static long minAda(String k) {
        return built.irs().get(k).minAda();
    }

    static PlutusData honestState(String k) {
        return k.equals("O") ? c(0, b(ALICE), i(3))
                : c(0, b(ALICE), b(new byte[]{7}), i(3), c(1), c(0, i(4)), PlutusData.list(i(1), i(2)));
    }

    static PlutusData honestSeat(String k) {
        return k.equals("O") ? c(0, b(ALICE), i(4))
                : c(0, b(ALICE), b(new byte[]{7}), i(3), c(1), c(0, i(4)), PlutusData.list(i(1), i(2)));
    }

    /** The Aiken transition's result, or {@code fallback} when it refuses (the validator, which calls it, refuses then). */
    static PlutusData or(PlutusData r, PlutusData fallback) {
        return r != null ? r : fallback;
    }

    // ------------------------------------------------------------------ the transactions

    static PlutusData issueTx(String k, PlutusData shared) {
        var pr = PROBES.get(k);
        PlutusData made = k.equals("O") ? AikenStateEvidence.call(pr, "issue", shared, LV, ctx(0))
                : AikenStateEvidence.call(pr, "issue", shared, ctx(0));
        PlutusData honest = k.equals("O") ? AikenStateEvidence.call(pr, "issue", honestState(k), LV, ctx(0))
                : AikenStateEvidence.call(pr, "issue", honestState(k), ctx(0));
        PlutusData redeemer = k.equals("O") ? c(2, ref(SEED), b(INST_A), PlutusData.integer(LV), ctx(0)) : c(2, ref(SEED), b(INST_A), ctx(0));
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer).validRange(window())
                .input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(),
                        Optional.empty())))
                .referenceInput(new TxInInfo(A_REF, at(INST_A, shared, minAda(k))))
                .mint(token(objId, 1))
                .output(at(objId, holding(INST_A, or(made, honest)), minAda(k)))
                .signer(new PubKeyHash(ALICE)).buildPlutusData();
    }

    /** The move: the object (in instance A) raised into instance B, which admits it; evaluated on the object's side or B's. */
    static PlutusData moveTx(String k, PlutusData seat, PlutusData bState, boolean objectSide) {
        var pr = PROBES.get(k);
        PlutusData raised = k.equals("O") ? AikenStateEvidence.call(pr, "raise", seat, bState, BY, ctx(0))
                : AikenStateEvidence.call(pr, "raise", seat, bState, ctx(0));
        PlutusData honestRaised = k.equals("O") ? AikenStateEvidence.call(pr, "raise", honestSeat(k), honestState(k), BY, ctx(0))
                : AikenStateEvidence.call(pr, "raise", honestSeat(k), honestState(k), ctx(0));
        PlutusData taken = AikenStateEvidence.call(pr, "take", bState, objId, seat, ctx(0));
        PlutusData honestTaken = AikenStateEvidence.call(pr, "take", honestState(k), objId, honestSeat(k), ctx(0));
        PlutusData raise = k.equals("O") ? c(1, b(INST_B), PlutusData.integer(BY), ctx(0)) : c(1, b(INST_B), ctx(0));
        PlutusData take = c(0, b(objId), ctx(0));
        PlutusData held = holding(INST_A, seat);
        var sb = (objectSide ? ScriptContextTestBuilder.spending(OBJ_REF, held).redeemer(raise)
                : ScriptContextTestBuilder.spending(B_REF, bState).redeemer(take)).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(objId, held, minAda(k))))
                .input(new TxInInfo(B_REF, at(INST_B, bState, minAda(k))))
                .output(at(objId, holding(INST_B, or(raised, honestRaised)), minAda(k)))
                .output(at(INST_B, or(taken, honestTaken), minAda(k)))
                .signer(new PubKeyHash(ALICE));
        if (objectSide) sb.redeemerEntry(new ScriptPurpose.Spending(B_REF), take);
        else sb.redeemerEntry(new ScriptPurpose.Spending(OBJ_REF), raise);
        return sb.buildPlutusData();
    }

    static PlutusData keepTx(PlutusData seat) {
        var pr = PROBES.get("P");
        PlutusData next = or(AikenStateEvidence.call(pr, "keep", seat), AikenStateEvidence.call(pr, "keep", honestSeat("P")));
        PlutusData held = holding(INST_A, seat);
        return ScriptContextTestBuilder.spending(OBJ_REF, held).redeemer(c(2)).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(objId, held, minAda("P"))))
                .output(at(objId, holding(INST_A, next), minAda("P")))
                .signer(new PubKeyHash(ALICE)).buildPlutusData();
    }

    static PlutusData leaveTx(String k, PlutusData seat) {
        var pr = PROBES.get(k);
        long in = minAda(k);
        PlutusData payouts = AikenStateEvidence.call(pr, "leave", seat, ctx(in));
        PlutusData held = holding(INST_A, seat);
        var sb = ScriptContextTestBuilder.spending(OBJ_REF, held).redeemer(c(k.equals("O") ? 2 : 3, ctx(in))).validRange(window())
                .input(new TxInInfo(OBJ_REF, at(objId, held, in)))
                .mint(token(objId, -1))
                .signer(new PubKeyHash(ALICE));
        // Each payout the transition computes, to its key when it is one (else to the honest owner), tagged with the input (I7).
        var list = payouts instanceof PlutusData.ListData l ? l.items() : List.<PlutusData>of(c(0, b(ALICE), i(in)));
        for (PlutusData p : list) {
            var f = ((PlutusData.ConstrData) p).fields();
            byte[] to = f.get(0) instanceof PlutusData.BytesData bd && bd.value().length == 28 ? bd.value() : ALICE;
            BigInteger q = f.get(1) instanceof PlutusData.IntData id ? id.value() : BigInteger.valueOf(in);
            sb.output(new TxOut(wallet(to), Value.lovelace(q), new OutputDatum.OutputDatumInline(ref(OBJ_REF)), Optional.empty()));
        }
        return sb.buildPlutusData();
    }

    // ------------------------------------------------------------------ the evidence

    record Position(String contract, String name, PlutusData honest, java.util.function.Function<PlutusData, PlutusData> tx,
                    java.util.function.Function<PlutusData, Boolean> transitionAccepts) {}

    static List<Position> positions() {
        var out = new ArrayList<Position>();
        for (String k : List.of("O", "P")) {
            var pr = PROBES.get(k);
            out.add(new Position(k, "issue: the shared state (reference input)", honestState(k), d -> issueTx(k, d),
                    d -> (k.equals("O") ? AikenStateEvidence.call(pr, "issue", d, LV, ctx(0)) : AikenStateEvidence.call(pr, "issue", d, ctx(0))) != null));
            out.add(new Position(k, "raise: the object (owned action's subject)", honestSeat(k), d -> moveTx(k, d, honestState(k), true),
                    d -> (k.equals("O") ? AikenStateEvidence.call(pr, "raise", d, honestState(k), BY, ctx(0))
                            : AikenStateEvidence.call(pr, "raise", d, honestState(k), ctx(0))) != null));
            out.add(new Position(k, "raise: the destination (into)", honestState(k), d -> moveTx(k, honestSeat(k), d, true),
                    d -> (k.equals("O") ? AikenStateEvidence.call(pr, "raise", honestSeat(k), d, BY, ctx(0))
                            : AikenStateEvidence.call(pr, "raise", honestSeat(k), d, ctx(0))) != null));
            out.add(new Position(k, "take: the instance state (C1, admits)", honestState(k), d -> moveTx(k, honestSeat(k), d, false),
                    d -> AikenStateEvidence.call(pr, "take", d, objId, honestSeat(k), ctx(0)) != null));
            out.add(new Position(k, "take: the arriving object", honestSeat(k), d -> moveTx(k, d, honestState(k), false),
                    d -> AikenStateEvidence.call(pr, "take", honestState(k), objId, d, ctx(0)) != null));
            if (k.equals("P")) {
                out.add(new Position(k, "keep: the object (owned action's subject)", honestSeat(k), AikenStateEvidenceM3Test::keepTx,
                        d -> AikenStateEvidence.call(pr, "keep", d) != null));
            }
            out.add(new Position(k, "leave: the object (owned destroy)", honestSeat(k), d -> leaveTx(k, d),
                    d -> AikenStateEvidence.call(pr, "leave", d, ctx(minAda(k))) != null));
        }
        return out;
    }

    @Test
    void anIllTypedOwnState_isAcceptedByTheComposedAikenValidatorOnlyWhereJulcsAccepts() {
        var table = new StringBuilder(AikenStateEvidence.HEADER + "\n");
        var all = new ArrayList<String>();
        int total = 0, totalAccepted = 0;
        for (Position p : positions()) {
            Program j = built.julc(p.contract()), a = built.aiken(p.contract());
            // The honest datum: both validators accept the same transaction.
            PlutusData honest = p.tx().apply(p.honest());
            EvalResult hj = AikenRawContextGate.evaluate(j, honest), ha = AikenRawContextGate.evaluate(a, honest);
            assertTrue(hj.isSuccess() && ha.isSuccess(), p.contract() + " " + p.name() + ": the honest transaction: JuLC " + hj + " / Aiken " + ha);
            var t = new AikenStateEvidence.Tally();
            for (var e : illTyped(p.honest()).entrySet()) {
                t.vectors++;
                boolean alone = p.transitionAccepts().apply(e.getValue());
                if (alone) t.transitionAccepts++;
                PlutusData tx = p.tx().apply(e.getValue());
                boolean rj = AikenRawContextGate.evaluate(j, tx).isSuccess(), ra = AikenRawContextGate.evaluate(a, tx).isSuccess();
                if (alone && !ra) t.refusedAtEntry++;
                if (!ra && !rj) t.bothRefuse++;
                else if (!ra) t.aikenRefusesOnly++;
                else if (rj) {
                    t.bothAccept++;
                    System.out.println("[evidence] both accept: " + p.contract() + " " + p.name() + ", " + e.getKey());
                }
                else {
                    t.aikenAcceptsOnly++;
                    t.divergences.add(p.contract() + " " + p.name() + ", " + e.getKey());
                }
            }
            // The pin (review R6 on #243 r2): the composed validator refuses vectors the transition alone accepts, so the arm
            // reads the datum with a typed expect; a generator change that stops decoding it fails here (or as a divergence).
            assertTrue(t.refusedAtEntry > 0, p.contract() + " " + p.name() + ": no vector the transition accepts is refused by the validator: "
                    + t.row(p.contract() + " " + p.name()));
            total += t.vectors;
            totalAccepted += t.transitionAccepts;
            table.append(t.row(p.contract() + " " + p.name())).append("\n");
            all.addAll(t.divergences);
        }
        System.out.println("[evidence] M3 composed validators: " + total + " vectors, "
                + totalAccepted + " accepted by the Aiken transition alone, " + all.size() + " accepted by Aiken's validator and refused by JuLC's\n" + table);
        assertEquals(List.of(), all);
    }
}
