package org.julclang.state.aiken;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.julclang.core.PlutusData.bytes;
import static org.julclang.core.PlutusData.constr;
import static org.julclang.core.PlutusData.integer;

/**
 * ADR-0026 D10 (#245 r2): the boundaries the D10 lists cite for the support-library checks that Aiken itself makes dead
 * or that only ledger data reaches. Measured on Aiken's output (the pinned compiler), on JuLC's VM:
 * <ul>
 *   <li>a handler's typed redeemer, and a state read with {@code expect s: T = d} (a generated validator's own state and its
 *   read states), are decoded in full before any generated check runs: every constructor tag, every field count and
 *   every field's kind (an address's, a credential's, a staking part's, a pointer's integers). Byte-string lengths are
 *   not checked (a 1-byte hash decodes);</li>
 *   <li>a validator's params are not decoded at all (a credential of constructor 2 reaches the handler), so a generated
 *   params check is the only refusal of a malformed params field;</li>
 *   <li>{@code auth.authorized} fails on a credential of another constructor, and the withdrawals it reads never hold one
 *   (compared as data, a constructor-2 credential is never withdrawn from);</li>
 *   <li>{@code reads.foreign_state} fails on a reference input whose payment credential is of another constructor, even
 *   one before the instance's holder.</li>
 * </ul>
 * This is an Aiken check with no JuLC twin (the JuLC validator decodes only what it reads): it refuses more, never less,
 * so I2 (Aiken accepts implies JuLC accepts) holds through it.
 */
class AikenDecodeBoundaryTest {

    @TempDir
    static Path tmp;
    static Path dir;
    /**
     * #245 r3 V512: the fixture built at every trace level the suites use (the D10 entries resting on it are relied on in
     * the traced runs too), each test measured at each.
     */
    static final Map<TraceLevel, Blueprint> BLUEPRINTS = new java.util.EnumMap<>(TraceLevel.class);

    static final byte[] K = fill(28, 0x11), S = fill(28, 0x22), POLICY = fill(28, 0x33), INSTANCE = fill(32, 0x44);

    @BeforeAll
    static void build() {
        TestAiken.compiler();
        dir = AikenProject.builder("joust/decode").files(TestAiken.fixture("decode", "lib/decode/probe.ak", "validators/decode.ak")).build()
                .writeTo(tmp.resolve("decode"));
        for (TraceLevel l : TraceLevel.values()) BLUEPRINTS.put(l, TestAiken.compiler().build(dir, l));
    }

    static Program program(TraceLevel level, String name) {
        String code = BLUEPRINTS.get(level).validator("decode." + name).compiledCode();
        byte[] cbor = HexFormat.of().parseHex(code);
        int flat = ScriptHandOff.flatSize(code);
        return UplcFlatDecoder.decodeProgram(Arrays.copyOfRange(cbor, cbor.length - flat, cbor.length));
    }

    /** Whether {@code p}, applied to {@code params}, accepts the script context {@code ctx}. */
    static boolean accepts(Program p, PlutusData params, PlutusData ctx) {
        Term t = Term.apply(Term.apply(p.term(), Term.const_(Constant.data(params))), Term.const_(Constant.data(ctx)));
        return TestAiken.VM.evaluate(Program.plutusV3(t)) instanceof EvalResult.Success;
    }

    static byte[] fill(int n, int v) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) v);
        return b;
    }

    static Program fn(TraceLevel level, String name) {
        return TestAiken.exported(TestAiken.compiler().export(dir, "decode/probe", name, level));
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static PlutusData cred(int tag, PlutusData... fields) {
        return constr(tag, fields);
    }

    static PlutusData key() {
        return cred(0, bytes(K));
    }

    static final PlutusData NONE = constr(1);

    static PlutusData address(PlutusData payment, PlutusData stake) {
        return constr(0, payment, stake);
    }

    static PlutusData inline(PlutusData c) {
        return constr(0, constr(0, c));
    }

    static PlutusData pointer(PlutusData... fields) {
        return constr(0, constr(1, fields));
    }

    static PlutusData holder(PlutusData a, PlutusData c) {
        return constr(0, a, c, integer(7));
    }

    static final PlutusData HONEST = holder(address(key(), inline(cred(0, bytes(S)))), cred(1, bytes(K)));

    /** Shapes a typed decode refuses, each one field away from {@link #HONEST}. */
    static Map<String, PlutusData> malformed() {
        var m = new LinkedHashMap<String, PlutusData>();
        PlutusData c = cred(1, bytes(K));
        m.put("an address of constructor 1", holder(constr(1, key(), NONE), c));
        m.put("an address with one field", holder(constr(0, key()), c));
        m.put("an address with three fields", holder(constr(0, key(), NONE, integer(0)), c));
        m.put("a payment credential of constructor 2", holder(address(cred(2, bytes(K)), NONE), c));
        m.put("a payment credential with two fields", holder(address(cred(0, bytes(K), integer(1)), NONE), c));
        m.put("a payment credential whose hash is an integer", holder(address(cred(0, integer(7)), NONE), c));
        m.put("a staking option of constructor 2", holder(address(key(), constr(2)), c));
        m.put("a None with a field", holder(address(key(), constr(1, integer(1))), c));
        m.put("a staking credential of constructor 2", holder(address(key(), constr(0, constr(2, key()))), c));
        m.put("a staking hash whose credential is of constructor 2", holder(address(key(), inline(cred(2, bytes(S)))), c));
        m.put("a pointer of bytes", holder(address(key(), pointer(bytes(new byte[]{1}), bytes(new byte[]{2}), bytes(new byte[]{3}))), c));
        m.put("a pointer with one field", holder(address(key(), pointer(integer(1))), c));
        m.put("a pointer with four fields", holder(address(key(), pointer(integer(1), integer(2), integer(3), integer(4))), c));
        m.put("a credential of constructor 2", holder(address(key(), NONE), cred(2, bytes(K))));
        m.put("a credential of constructor 7 with two fields", holder(address(key(), NONE), cred(7, bytes(K), bytes(K))));
        m.put("the record of constructor 1", constr(1, address(key(), NONE), c, integer(7)));
        m.put("the record missing a field", constr(0, address(key(), NONE), c));
        m.put("the record with an extra field", constr(0, address(key(), NONE), c, integer(7), integer(8)));
        m.put("the integer a byte string", constr(0, address(key(), NONE), c, bytes(new byte[]{7})));
        // #245 r3 V512 (Fable's further shapes): empty and two-field staking parts, a credential with no field, and data of
        // another kind at each position.
        m.put("a staking option Some with no field", holder(address(key(), constr(0)), c));
        m.put("a staking option Some with two fields", holder(address(key(), constr(0, constr(0, key()), integer(1))), c));
        m.put("a staking hash with no field", holder(address(key(), constr(0, constr(0))), c));
        // #245 r3 (stake_data's fields == [] branch result): a staking option None that carries a field.
        m.put("a staking option None with a field", holder(address(key(), constr(1, integer(0))), c));
        m.put("a staking option None with a credential", holder(address(key(), constr(1, constr(0, key()))), c));
        m.put("a payment credential with no field", holder(address(cred(0), NONE), c));
        m.put("a credential with no field", holder(address(key(), NONE), cred(1)));
        m.put("the address an integer", holder(integer(1), c));
        m.put("the payment credential bytes", holder(address(bytes(K), NONE), c));
        m.put("the staking option a list", holder(address(key(), PlutusData.list()), c));
        m.put("the staking credential an integer", holder(address(key(), constr(0, integer(3))), c));
        m.put("the credential a map", holder(address(key(), NONE), new PlutusData.MapData(List.of())));
        m.put("the record an integer", integer(7));
        return m;
    }

    /** Shapes a typed decode accepts: lengths are not its business (a generated check decides them). */
    static Map<String, PlutusData> decodable() {
        var m = new LinkedHashMap<String, PlutusData>();
        m.put("honest", HONEST);
        m.put("a 1-byte payment hash", holder(address(cred(0, bytes(new byte[]{1})), NONE), cred(1, bytes(K))));
        m.put("a 1-byte credential hash", holder(address(key(), NONE), cred(0, bytes(new byte[]{1}))));
        m.put("a pointer", holder(address(key(), pointer(integer(1), integer(2), integer(3))), cred(1, bytes(K))));
        return m;
    }

    // ---- the validator ---------------------------------------------------------------------------------------------

    static boolean mintAccepted(TraceLevel level, PlutusData params, PlutusData redeemer) {
        return accepts(program(level, "decode"), params, ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer).buildPlutusData());
    }

    @Test
    void aHandlersTypedRedeemer_isDecodedInFull_beforeItsBodyRuns() {
        PlutusData params = cred(0, bytes(K));
        for (TraceLevel l : TraceLevel.values()) {
            for (var e : decodable().entrySet()) assertThat(mintAccepted(l, params, e.getValue())).as(l + ": " + e.getKey()).isTrue();
            for (var e : malformed().entrySet()) assertThat(mintAccepted(l, params, e.getValue())).as(l + ": " + e.getKey()).isFalse();
        }
    }

    @Test
    void anExpectedState_isDecodedInFull() {
        for (TraceLevel l : TraceLevel.values()) {
            Program state = fn(l, "state");
            for (var e : decodable().entrySet()) {
                assertThat(TestAiken.show(TestAiken.apply(state, e.getValue()).value())).as(l + ": " + e.getKey()).isEqualTo("C1[]");
            }
            for (var e : malformed().entrySet()) assertThat(TestAiken.apply(state, e.getValue()).failed()).as(l + ": " + e.getKey()).isTrue();
        }
    }

    @Test
    void validatorParams_areNotDecoded() {
        // The handler runs (and accepts) whatever the params hold: a credential of another constructor, of another arity,
        // not a constructor at all.
        for (TraceLevel l : TraceLevel.values()) {
            for (PlutusData p : List.of(cred(2, bytes(K)), cred(17, bytes(K)), cred(0, integer(5)), cred(1, bytes(K), bytes(K)), integer(9))) {
                assertThat(mintAccepted(l, p, HONEST)).as(l + ": " + TestAiken.show(p)).isTrue();
            }
        }
    }

    // ---- ledger data the support library reads ----------------------------------------------------------------------

    static PlutusData withField(PlutusData c, int i, PlutusData x) {
        var d = (PlutusData.ConstrData) c;
        var fs = new java.util.ArrayList<>(d.fields());
        fs.set(i, x);
        return new PlutusData.ConstrData(d.tag(), fs);
    }

    static PlutusData field(PlutusData c, int i) {
        return ((PlutusData.ConstrData) c).fields().get(i);
    }

    @Test
    void authorized_failsOnACredentialOfAnotherConstructor_whichNoWithdrawalHolds() {
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(integer(0))
                .withdrawal(new Credential.ScriptCredential(new ScriptHash(K)), BigInteger.ZERO).buildPlutusData();
        for (TraceLevel l : TraceLevel.values()) {
            // The check: a constructor-2 credential (a params field, undecoded) fails.
            assertThat(accepts(program(l, "authorized"), cred(2, bytes(K)), ctx)).as(l.name()).isFalse();
            // What its script branch would read without the check: the withdrawals, compared as data, hold the script's
            // credential (constructor 1) and never a constructor-2 one (the ledger writes constructors 0 and 1 only), so it
            // would answer False.
            Program withdrawn = program(l, "withdrawn");
            assertThat(accepts(withdrawn, cred(1, bytes(K)), ctx)).as(l.name()).isTrue();
            assertThat(accepts(withdrawn, cred(2, bytes(K)), ctx)).as(l.name()).isFalse();
        }
    }

    @Test
    void foreignState_failsOnAReferenceInputOfAnotherCredentialConstructor() {
        PlutusData datum = constr(0, integer(1), bytes(new byte[]{9}));
        TxOut holder = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(POLICY), new TokenName(INSTANCE), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
        var first = new TxInInfo(new TxOutRef(new TxId(fill(32, 0x61)), BigInteger.ZERO), holder);
        var second = new TxInInfo(new TxOutRef(new TxId(fill(32, 0x62)), BigInteger.ZERO), holder);
        PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(integer(0)).referenceInput(first).referenceInput(second)
                .buildPlutusData();
        for (TraceLevel l : TraceLevel.values()) {
            Program read = program(l, "read");
            assertThat(accepts(read, bytes(INSTANCE), ctx)).as(l.name()).isTrue();
            // The first reference input's payment credential of constructor 2 (no ledger writes one): the read fails, though a
            // well-formed holder follows.
            PlutusData tx = field(ctx, 0);
            var items = new java.util.ArrayList<>(((PlutusData.ListData) field(tx, 1)).items());
            PlutusData in = items.get(0), out = field(in, 1), addr = field(out, 0);
            items.set(0, withField(in, 1, withField(out, 0, withField(addr, 0, new PlutusData.ConstrData(BigInteger.TWO, ((PlutusData.ConstrData) field(addr, 0)).fields())))));
            PlutusData edited = withField(ctx, 0, withField(tx, 1, new PlutusData.ListData(items)));
            assertThat(accepts(read, bytes(INSTANCE), edited)).as(l.name()).isFalse();
        }
    }
}
