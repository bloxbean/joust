package org.julclang.state.aiken;

import org.julclang.core.Constant;
import org.julclang.core.DefaultFun;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.vm.EvalResult;
import org.julclang.vm.ExBudget;
import org.julclang.vm.LedgerEvaluationTarget;
import org.julclang.vm.PlutusLanguage;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.api.BytesAdapter;
import org.julclang.state.api.Clock;
import org.julclang.state.api.CryptoAdapter;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.MathAdapter;
import org.julclang.stdlib.lib.ByteStringLib;
import org.julclang.stdlib.lib.CryptoLib;
import org.julclang.stdlib.lib.MathLib;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The support library's adapters against the written semantics and the JVM adapters (ADR-0026 D10, "adapters against
 * the semantics"). Each function is exported on its own ({@code aiken export}) and run on JuLC's VM; for every input,
 * in and out of the domain, its outcome must equal the JVM adapter's (the same value, or both fail), and the
 * hand-written vectors of {@code docs/reference/jsc-2-semantics.md} (§3.2, §3.3, §3.6, §3.9–§3.11) must hold.
 */
class AdapterVectorsTest {

    @TempDir
    static Path tmp;
    static Path dir;
    static final Map<String, Program> PROGRAMS = new HashMap<>();
    static int cases, failures, handWritten;

    @BeforeAll
    static void project() {
        TestAiken.compiler();
        // The JVM adapters hash and verify through JuLC's crypto provider, as the runtime installs it.
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        dir = AikenProject.builder("joust/probes").files(TestAiken.fixture("probes", "lib/probe/lists.ak")).build()
                .writeTo(tmp.resolve("probes"));
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] adapter vectors: " + cases + " cases agree with the JVM adapters (" + failures
                + " fail on both sides), " + handWritten + " hand-written vectors hold");
    }

    static Program fn(String module, String name) {
        return PROGRAMS.computeIfAbsent(module + "." + name,
                k -> TestAiken.exported(TestAiken.compiler().export(dir, module, name, TraceLevel.SILENT)));
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static PlutusData i(BigInteger v) {
        return PlutusData.integer(v);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(BigInteger.valueOf(v));
    }

    static PlutusData b(byte[] v) {
        return PlutusData.bytes(v);
    }

    static PlutusData bool(boolean v) {
        return PlutusData.constr(v ? 1 : 0);
    }

    static PlutusData ints(List<BigInteger> xs) {
        return PlutusData.list(xs.stream().map(PlutusData::integer).toArray(PlutusData[]::new));
    }

    static PlutusData some(PlutusData v) {
        return PlutusData.constr(0, v);
    }

    static final PlutusData NONE = PlutusData.constr(1);

    static byte[] hex(String s) {
        return HexFormat.of().parseHex(s);
    }

    static BigInteger big(long v) {
        return BigInteger.valueOf(v);
    }

    /** A JVM result as the data the Aiken export returns; null when the JVM side fails (any exception). */
    static PlutusData jvm(Supplier<Object> call) {
        Object r;
        try {
            r = call.get();
        } catch (RuntimeException e) {
            return null;
        }
        return switch (r) {
            case BigInteger v -> PlutusData.integer(v);
            case byte[] v -> PlutusData.bytes(v);
            case Boolean v -> bool(v);
            case Optional<?> o -> o.isPresent() ? some(jvmData(o.get())) : NONE;
            case List<?> l -> PlutusData.list(l.stream().map(AdapterVectorsTest::jvmData).toArray(PlutusData[]::new));
            default -> throw new IllegalStateException("unexpected JVM result " + r);
        };
    }

    static PlutusData jvmData(Object o) {
        return jvm(() -> o);
    }

    static void same(String what, Supplier<Object> jvmCall, Program aiken, PlutusData... args) {
        PlutusData expected = jvm(jvmCall);
        TestAiken.Outcome actual = TestAiken.apply(aiken, args);
        assertThat(TestAiken.show(actual.value())).as(what).isEqualTo(TestAiken.show(expected));
        cases++;
        if (expected == null) failures++;
    }

    /** A hand-written vector: the expected value (null: a failure). */
    static void vector(String what, PlutusData expected, Program aiken, PlutusData... args) {
        TestAiken.Outcome actual = TestAiken.apply(aiken, args);
        assertThat(TestAiken.show(actual.value())).as(what).isEqualTo(TestAiken.show(expected));
        handWritten++;
    }

    static final BigInteger TWO_31 = BigInteger.ONE.shiftLeft(31);
    static final List<BigInteger> INTS = List.of(big(0), big(1), big(-1), big(2), big(3), big(5), big(7), big(-7), big(255),
            big(256), TWO_31.subtract(BigInteger.ONE), TWO_31, TWO_31.negate(), BigInteger.ONE.shiftLeft(64),
            BigInteger.ONE.shiftLeft(64).negate(), BigInteger.ONE.shiftLeft(200));
    static final List<byte[]> BYTES = List.of(new byte[0], hex("00"), hex("ff"), hex("0102030405"), hex("7f80"), new byte[28],
            filled(32, 0xAB));

    static byte[] filled(int n, int v) {
        byte[] b = new byte[n];
        java.util.Arrays.fill(b, (byte) v);
        return b;
    }

    // ---- std/bytes --------------------------------------------------------------------------------------------------

    @Test
    void bytesAgreeWithBytesAdapterAndByteStringLib() {
        Program slice = fn("joust/bytes", "slice"), take = fn("joust/bytes", "take"), drop = fn("joust/bytes", "drop"),
                at = fn("joust/bytes", "byte_at"), length = fn("joust/bytes", "length"), concat = fn("joust/bytes", "concat"),
                toInt = fn("joust/bytes", "to_int"), toHex = fn("joust/bytes", "to_hex"), lt = fn("joust/bytes", "less_than"),
                le = fn("joust/bytes", "less_or_equal"), asKey = fn("joust/bytes", "as_key"), asHash = fn("joust/bytes", "as_hash");
        for (byte[] bs : BYTES) {
            same("length " + hexOf(bs), () -> BigInteger.valueOf(ByteStringLib.length(bs)), length, b(bs));
            same("toInt " + hexOf(bs), () -> ByteStringLib.byteStringToInteger(true, bs), toInt, b(bs));
            same("toHex " + hexOf(bs), () -> ByteStringLib.toHex(bs), toHex, b(bs));
            same("asKey " + hexOf(bs), () -> asKeyJvm(bs, "asKey: not a 28-byte key hash"), asKey, b(bs));
            same("asHash " + hexOf(bs), () -> asKeyJvm(bs, "asHash: not a 28-byte script hash"), asHash, b(bs));
            for (byte[] other : BYTES) {
                same("concat", () -> ByteStringLib.append(bs, other), concat, b(bs), b(other));
                same("lessThan", () -> ByteStringLib.lessThan(bs, other), lt, b(bs), b(other));
                same("lessThanEquals", () -> ByteStringLib.lessThanEquals(bs, other), le, b(bs), b(other));
            }
            for (BigInteger n : INTS) {
                same("take " + hexOf(bs) + " " + n, () -> BytesAdapter.take(bs, n), take, b(bs), i(n));
                same("drop " + hexOf(bs) + " " + n, () -> BytesAdapter.drop(bs, n), drop, b(bs), i(n));
                same("byteAt " + hexOf(bs) + " " + n, () -> BytesAdapter.at(bs, n), at, b(bs), i(n));
                for (BigInteger m : INTS) {
                    same("slice " + hexOf(bs) + " " + n + " " + m, () -> BytesAdapter.slice(bs, n, m), slice, b(bs), i(n), i(m));
                }
            }
        }
        // §3.10, §3.3 by hand.
        vector("slice clamps", b(hex("0405")), slice, b(hex("0102030405")), i(3), i(10));
        vector("slice past the end", b(new byte[0]), slice, b(hex("0102030405")), i(7), i(2));
        vector("slice start 2^31", null, slice, b(hex("01")), i(TWO_31), i(1));
        vector("take more", b(hex("010203")), take, b(hex("010203")), i(9));
        vector("drop more", b(new byte[0]), drop, b(hex("010203")), i(9));
        vector("byteAt unsigned", i(255), at, b(hex("00ff")), i(1));
        vector("byteAt past the end", null, at, b(hex("00ff")), i(2));
        vector("toInt empty", i(0), toInt, b(new byte[0]));
        vector("toInt 0f4240", i(1_000_000), toInt, b(hex("0f4240")));
        vector("toHex lower case", b("00abff".getBytes(StandardCharsets.US_ASCII)), toHex, b(hex("00abff")));
        vector("#01 < #0100", bool(true), lt, b(hex("01")), b(hex("0100")));
        vector("#0100 < #02", bool(true), lt, b(hex("0100")), b(hex("02")));
        vector("#7f < #80", bool(true), lt, b(hex("7f")), b(hex("80")));
        vector("asKey of 27 bytes", null, asKey, b(new byte[27]));
    }

    static byte[] asKeyJvm(byte[] bs, String message) {
        org.julclang.state.api.Require.that(ByteStringLib.length(bs) == 28, message);
        return bs;
    }

    // ---- std/math and the operators --------------------------------------------------------------------------------

    @Test
    void mathAgreesWithMathAdapterAndBigInteger() {
        Program quot = fn("joust/math", "quot"), rem = fn("joust/math", "rem"), div = fn("joust/math", "div"),
                mod = fn("joust/math", "mod"), pow = fn("joust/math", "pow"), sign = fn("joust/math", "sign"),
                min = fn("joust/math", "min"), max = fn("joust/math", "max"), abs = fn("joust/math", "abs");
        for (BigInteger a : INTS) {
            same("sign " + a, () -> MathLib.sign(a), sign, i(a));
            same("abs " + a, () -> a.abs(), abs, i(a));
            for (BigInteger c : INTS) {
                same(a + " / " + c, () -> a.divide(c), quot, i(a), i(c));
                same(a + " % " + c, () -> a.remainder(c), rem, i(a), i(c));
                same("div " + a + " " + c, () -> MathAdapter.div(a, c), div, i(a), i(c));
                same("mod " + a + " " + c, () -> MathAdapter.mod(a, c), mod, i(a), i(c));
                same("min " + a + " " + c, () -> a.min(c), min, i(a), i(c));
                same("max " + a + " " + c, () -> a.max(c), max, i(a), i(c));
            }
            for (long e : new long[]{-1, 0, 1, 2, 3, 10, 64, 1023, 1024, 1025}) {
                if (a.bitLength() > 64 && e > 64) continue;   // keep the numbers small enough to compare quickly
                same("pow " + a + " " + e, () -> MathAdapter.pow(a, big(e)), pow, i(a), i(e));
            }
        }
        // §3.2 by hand: (a, b) -> a / b, a % b.
        long[][] truncation = {{7, 3, 2, 1}, {-7, 3, -2, -1}, {7, -3, -2, 1}, {-7, -3, 2, -1}, {0, 5, 0, 0}, {-1, 2, 0, -1}};
        for (long[] v : truncation) {
            vector(v[0] + " / " + v[1], i(v[2]), quot, i(v[0]), i(v[1]));
            vector(v[0] + " % " + v[1], i(v[3]), rem, i(v[0]), i(v[1]));
        }
        vector("7 / 0", null, quot, i(7), i(0));
        vector("7 % 0", null, rem, i(7), i(0));
        // §3.10: div and mod floor.
        long[][] floor = {{7, 3, 2, 1}, {-7, 3, -3, 2}, {7, -3, -3, -2}, {-7, -3, 2, -1}};
        for (long[] v : floor) {
            vector("div " + v[0] + " " + v[1], i(v[2]), div, i(v[0]), i(v[1]));
            vector("mod " + v[0] + " " + v[1], i(v[3]), mod, i(v[0]), i(v[1]));
        }
        vector("div by 0", null, div, i(1), i(0));
        vector("pow(0, 0)", i(1), pow, i(0), i(0));
        vector("pow 1025", null, pow, i(1), i(1025));
        vector("sign -9", i(-1), sign, i(-9));
    }

    /**
     * What the JuLC validator runs on-chain for {@code expMod}: {@code MathAdapter.expMod}'s two {@code require}s, then
     * {@code MathLib.expMod}, which is the PV11 {@code ExpModInteger} builtin, evaluated here on JuLC's VM under the PV11
     * target. Null when it fails.
     */
    static PlutusData expModOnChain(BigInteger base, BigInteger e, BigInteger m) {
        if (e.signum() < 0 || m.signum() <= 0) return null;
        Term t = Term.apply(Term.apply(Term.apply(Term.builtin(DefaultFun.ExpModInteger),
                Term.const_(Constant.integer(base))), Term.const_(Constant.integer(e))), Term.const_(Constant.integer(m)));
        EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t), LedgerEvaluationTarget.pv11(PlutusLanguage.PLUTUS_V3));
        if (r instanceof EvalResult.Success s && s.resultTerm() instanceof Term.Const c) return TestAiken.asData(c.value());
        if (r instanceof EvalResult.Success s) throw new IllegalStateException("not a constant: " + s.resultTerm());
        return null;
    }

    static final BigInteger B8191 = BigInteger.ONE.shiftLeft(8191);

    /**
     * The support library has no {@code exp_mod} (r2 C13: without the builtin a loop's cost differs from the builtin's,
     * so verdicts could differ within the budget; {@code std/math.expMod} is refused under the Aiken backend, JSC1400).
     * What stays pinned here is the JVM adapter's known divergence from the chain, issue #228: {@code MathAdapter.expMod}
     * ({@code BigInteger.modPow}) answers where the PV11 builtin refuses. When #228 is fixed these assertions fail, on
     * purpose: then the JVM refuses as the chain does.
     */
    @Test
    void theJvmExpModDivergesFromTheChainIssue228() {
        assertThat(expModOnChain(B8191, BigInteger.ONE, big(3))).as("on-chain: base out of bounds").isNull();
        assertThat(expModOnChain(BigInteger.ONE, BigInteger.ONE, B8191)).as("on-chain: invalid modulus").isNull();
        assertThat(jvm(() -> MathAdapter.expMod(B8191, BigInteger.ONE, big(3)))).as("JVM, #228").isEqualTo(i(2));
        assertThat(jvm(() -> MathAdapter.expMod(BigInteger.ONE, BigInteger.ONE, B8191))).as("JVM, #228").isEqualTo(i(1));
    }

    /**
     * {@code pow} at its largest exponent (1024): JuLC's {@code MathLib.pow} multiplies 1024 times, the accumulator
     * growing each time; Aiken's {@code pow} squares and multiplies. A lower bound of JuLC's cost is those 1024
     * {@code multiplyInteger} calls alone (the loop's own steps cost more). For every base, Aiken's {@code pow} costs no
     * more than that bound in CPU and memory, so whatever JuLC's {@code pow} computes within the ledger budget, Aiken's
     * does too. Bases up to 256 bits fit the budget; a 1024-bit base exceeds it on both backends.
     */
    @Test
    void powAtItsLargestExponentCostsNoMoreThanJulcsAndFitsTheLedgerBudget() {
        Program pow = fn("joust/math", "pow");
        for (BigInteger base : List.of(big(2), big(-3), BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE),
                BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE), BigInteger.ONE.shiftLeft(1024).negate())) {
            String what = "pow(" + (base.bitLength() > 16 ? "a " + base.bitLength() + "-bit base" : base) + ", 1024)";
            Term linear = Term.const_(Constant.integer(BigInteger.ONE));
            for (int k = 0; k < 1024; k++) {
                linear = Term.apply(Term.apply(Term.builtin(DefaultFun.MultiplyInteger), linear), Term.const_(Constant.integer(base)));
            }
            ExBudget julcBound = TestAiken.VM.evaluate(Program.plutusV3(linear)) instanceof EvalResult.Success s ? s.consumed() : null;
            assertThat(julcBound).as(what + ": the multiplications alone").isNotNull();
            Term t = Term.apply(Term.apply(pow.term(), Term.const_(Constant.data(i(base)))), Term.const_(Constant.data(i(1024))));
            EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t));
            assertThat(r).as(what).isInstanceOf(EvalResult.Success.class);
            var ok = (EvalResult.Success) r;
            assertThat(TestAiken.asData(((Term.Const) ok.resultTerm()).value())).as(what).isEqualTo(i(base.pow(1024)));
            ExBudget aiken = ok.consumed();
            System.out.println("[aiken] " + what + ": Aiken " + aiken.cpuSteps() + " CPU, " + aiken.memoryUnits()
                    + " memory; JuLC's multiplications alone " + julcBound.cpuSteps() + " CPU, " + julcBound.memoryUnits() + " memory");
            assertThat(aiken.cpuSteps()).as(what + " CPU").isLessThanOrEqualTo(julcBound.cpuSteps());
            assertThat(aiken.memoryUnits()).as(what + " memory").isLessThanOrEqualTo(julcBound.memoryUnits());
            boolean fits = aiken.cpuSteps() <= LEDGER.cpuSteps() && aiken.memoryUnits() <= LEDGER.memoryUnits();
            assertThat(fits).as(what + " within the ledger budget").isEqualTo(base.bitLength() <= 256);
            handWritten++;
        }
    }

    // ---- std/crypto -------------------------------------------------------------------------------------------------

    static final byte[] RFC_KEY = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
    static final byte[] RFC_SIG = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
    static final byte[] RFC2_KEY = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c");
    static final byte[] RFC2_SIG = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00");

    @Test
    void cryptoAgreesWithCryptoAdapterAndCryptoLib() {
        Program verify = fn("joust/crypto", "verify_ed25519");
        Program sha2 = fn("joust/crypto", "sha2_256"), sha3 = fn("joust/crypto", "sha3_256"), b256 = fn("joust/crypto", "blake2b_256"),
                b224 = fn("joust/crypto", "blake2b_224");
        for (byte[] bs : BYTES) {
            same("sha2_256", () -> CryptoLib.sha2_256(bs), sha2, b(bs));
            same("sha3_256", () -> CryptoLib.sha3_256(bs), sha3, b(bs));
            same("blake2b_256", () -> CryptoLib.blake2b_256(bs), b256, b(bs));
            same("blake2b_224", () -> CryptoLib.blake2b_224(bs), b224, b(bs));
        }
        byte[] flipped = RFC_SIG.clone();
        flipped[63] ^= 1;
        List<byte[][]> calls = List.of(
                new byte[][]{RFC_KEY, new byte[0], RFC_SIG}, new byte[][]{RFC_KEY, hex("00"), RFC_SIG},
                new byte[][]{RFC_KEY, new byte[0], flipped}, new byte[][]{RFC2_KEY, hex("72"), RFC2_SIG},
                new byte[][]{RFC2_KEY, hex("73"), RFC2_SIG}, new byte[][]{RFC_KEY, hex("72"), RFC2_SIG},
                new byte[][]{java.util.Arrays.copyOf(RFC_KEY, 31), new byte[0], RFC_SIG},
                new byte[][]{java.util.Arrays.copyOf(RFC_KEY, 33), new byte[0], RFC_SIG},
                new byte[][]{RFC_KEY, new byte[0], java.util.Arrays.copyOf(RFC_SIG, 63)},
                new byte[][]{RFC_KEY, new byte[0], java.util.Arrays.copyOf(RFC_SIG, 65)},
                new byte[][]{new byte[0], new byte[0], new byte[0]});
        for (byte[][] c : calls) {
            same("verifyEd25519 " + c[0].length + "/" + c[2].length, () -> CryptoAdapter.verifyEd25519(c[0], c[1], c[2]), verify,
                    b(c[0]), b(c[1]), b(c[2]));
        }
        // §3.11 by hand: RFC 8032 test 1 is true; its signature with the last byte changed, or the message #00, false; a
        // 31-byte key fails.
        vector("RFC 8032 test 1", bool(true), verify, b(RFC_KEY), b(new byte[0]), b(RFC_SIG));
        vector("last byte changed", bool(false), verify, b(RFC_KEY), b(new byte[0]), b(flipped));
        vector("message #00", bool(false), verify, b(RFC_KEY), b(hex("00")), b(RFC_SIG));
        vector("31-byte key", null, verify, b(java.util.Arrays.copyOf(RFC_KEY, 31)), b(new byte[0]), b(RFC_SIG));
        vector("sha2_256 of nothing", b(hex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")), sha2, b(new byte[0]));
    }

    // ---- std/list, take/drop, range ----------------------------------------------------------------------------------

    static final List<List<BigInteger>> LISTS = List.of(List.of(), List.of(big(5)), List.of(big(5), big(6), big(5)),
            List.of(big(1), big(2), big(3), big(4)));

    @Test
    void listsAgreeWithJavaModelsOfTheLoweringsHelpers() {
        Program last = fn("probe/lists", "last_int"), nth = fn("probe/lists", "nth_int"), indexOf = fn("probe/lists", "index_of_int"),
                take = fn("probe/lists", "take_int"), drop = fn("probe/lists", "drop_int"), indexOfBytes = fn("probe/lists", "index_of_bytes"),
                range = fn("joust/list", "range");
        List<BigInteger> counts = List.of(big(-1), big(0), big(1), big(2), big(3), big(9));
        for (List<BigInteger> xs : LISTS) {
            same("last " + xs, () -> xs.isEmpty() ? Optional.empty() : Optional.of(xs.getLast()), last, ints(xs));
            for (BigInteger n : counts) {
                same("nth " + xs + " " + n, () -> nthJvm(xs, n), nth, ints(xs), i(n));
                same("indexOf " + xs + " " + n, () -> {
                    int k = xs.indexOf(n);
                    return k < 0 ? Optional.empty() : Optional.of(big(k));
                }, indexOf, ints(xs), i(n));
                same("take " + xs + " " + n, () -> takeDropJvm(xs, n, true), take, ints(xs), i(n));
                same("drop " + xs + " " + n, () -> takeDropJvm(xs, n, false), drop, ints(xs), i(n));
            }
        }
        for (BigInteger a : List.of(big(-2), big(0), big(3))) {
            for (BigInteger c : List.of(big(-2), big(0), big(1), big(4))) {
                same("range " + a + " " + c, () -> {
                    var out = new ArrayList<BigInteger>();
                    for (BigInteger k = a; k.compareTo(c) < 0; k = k.add(BigInteger.ONE)) out.add(k);
                    return out;
                }, range, i(a), i(c));
            }
        }
        // §3.6, §3.10 by hand.
        vector("last []", NONE, last, ints(List.of()));
        vector("nth past the end", NONE, nth, ints(List.of(big(10), big(20))), i(2));
        vector("nth -1", null, nth, ints(List.of(big(10))), i(-1));
        vector("indexOf finds the first", some(i(0)), indexOf, ints(List.of(big(5), big(6), big(5))), i(5));
        vector("indexOf bytes by content", some(i(1)), indexOfBytes,
                PlutusData.list(b(hex("01")), b(hex("0100"))), b(hex("0100")));
        vector("take -1", null, take, ints(List.of(big(1))), i(-1));
        vector("range(0, 4)", ints(List.of(big(0), big(1), big(2), big(3))), range, i(0), i(4));
        vector("range(3, 1)", ints(List.of()), range, i(3), i(1));
    }

    /** The ledger's per-transaction budget (Conway mainnet: 14M memory units, 10G CPU steps). */
    static final ExBudget LEDGER = new ExBudget(10_000_000_000L, 14_000_000L);

    /**
     * The range consumers walk the bounds without building the list: they agree with a JVM loop, and {@code range_any}
     * and {@code range_all} stop at the deciding element, so a huge range fits the ledger budget (C2).
     */
    @Test
    void rangeConsumersWalkTheBoundsAndStopEarly() {
        Program any = fn("probe/lists", "range_any_equal"), all = fn("probe/lists", "range_all_below"),
                fold = fn("probe/lists", "range_sum_of_squares"), filter = fn("probe/lists", "range_multiples"),
                map = fn("probe/lists", "range_times");
        for (BigInteger a : List.of(big(-2), big(0), big(3))) {
            for (BigInteger c : List.of(big(-2), big(0), big(1), big(6))) {
                List<BigInteger> r = new ArrayList<>();
                for (BigInteger k = a; k.compareTo(c) < 0; k = k.add(BigInteger.ONE)) r.add(k);
                for (BigInteger k : List.of(big(-1), big(0), big(2), big(5))) {
                    same("range_any " + a + " " + c + " " + k, () -> r.contains(k), any, i(a), i(c), i(k));
                    same("range_all " + a + " " + c + " " + k, () -> r.stream().allMatch(x -> x.compareTo(k) < 0), all, i(a), i(c), i(k));
                }
                same("range_fold " + a + " " + c, () -> r.stream().map(x -> x.multiply(x)).reduce(BigInteger.ZERO, BigInteger::add),
                        fold, i(a), i(c));
                same("range_filter " + a + " " + c, () -> r.stream().filter(x -> x.mod(big(2)).signum() == 0).toList(),
                        filter, i(a), i(c), i(2));
                same("range_map " + a + " " + c, () -> r.stream().map(x -> x.multiply(big(10))).toList(), map, i(a), i(c), i(10));
            }
        }
        BigInteger hugeEnd = BigInteger.TEN.pow(15);
        for (var call : List.of(
                Map.entry("range_any(0, 10^15, i == 3)", new Object[]{any, i(0), i(hugeEnd), i(3), bool(true)}),
                Map.entry("range_all(0, 10^15, i < 3)", new Object[]{all, i(0), i(hugeEnd), i(3), bool(false)}))) {
            Object[] v = call.getValue();
            Term t = ((Program) v[0]).term();
            for (int k = 1; k <= 3; k++) t = Term.apply(t, Term.const_(Constant.data((PlutusData) v[k])));
            EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t), LEDGER);
            assertThat(r).as(call.getKey() + " within the ledger budget").isInstanceOf(EvalResult.Success.class);
            var ok = (EvalResult.Success) r;
            assertThat(TestAiken.show(TestAiken.asData(((Term.Const) ok.resultTerm()).value()))).as(call.getKey())
                    .isEqualTo(TestAiken.show((PlutusData) v[4]));
            assertThat(ok.consumed().memoryUnits()).as(call.getKey() + " memory").isLessThan(100_000);
            handWritten++;
        }
    }

    /**
     * r3 C22: {@code range_map} and {@code range_filter} build the list by direct recursion, the shape with the lower
     * memory peak (accumulate-then-reverse measured 17.4M and 16.1M memory units for 3,000 elements, past the ledger's
     * 14M). 3,000 elements fit the ledger budget; the numbers are recorded.
     */
    @Test
    void rangeMapAndFilterOf3000ElementsFitTheLedgerBudget() {
        for (var probe : List.of(Map.entry("range_times", 3000), Map.entry("range_multiples", 1500))) {
            Program p = fn("probe/lists", probe.getKey());
            Term t = p.term();
            for (PlutusData a : List.of(i(0), i(3000), i(probe.getKey().equals("range_times") ? 10 : 2))) {
                t = Term.apply(t, Term.const_(Constant.data(a)));
            }
            EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t), LEDGER);
            assertThat(r).as(probe.getKey() + "(0, 3000) within the ledger budget: " + r).isInstanceOf(EvalResult.Success.class);
            var ok = (EvalResult.Success) r;
            var list = (PlutusData.ListData) TestAiken.asData(((Term.Const) ok.resultTerm()).value());
            assertThat(list.items()).hasSize(probe.getValue());
            System.out.println("[aiken] " + probe.getKey() + "(0, 3000): " + ok.consumed().cpuSteps() + " CPU, "
                    + ok.consumed().memoryUnits() + " memory");
            handWritten++;
        }
    }

    static Optional<BigInteger> nthJvm(List<BigInteger> xs, BigInteger n) {
        org.julclang.state.api.Require.that(n.signum() >= 0, "nth: a negative index");
        return n.compareTo(big(xs.size())) < 0 ? Optional.of(xs.get(n.intValue())) : Optional.empty();
    }

    static List<BigInteger> takeDropJvm(List<BigInteger> xs, BigInteger n, boolean take) {
        org.julclang.state.api.Require.that(n.signum() >= 0, (take ? "take" : "drop") + ": a negative count");
        int k = n.min(big(xs.size())).intValue();
        return take ? xs.subList(0, k) : xs.subList(k, xs.size());
    }

    // ---- time and the validity window -----------------------------------------------------------------------------

    static PlutusData ctx(long from, long to) {
        return PlutusData.constr(0, b(new byte[28]), i(0), i(0), i(from), i(to));
    }

    static PlutusData bound(PlutusData type, boolean inclusive) {
        return PlutusData.constr(0, type, bool(inclusive));
    }

    static PlutusData finite(long t) {
        return PlutusData.constr(1, i(t));
    }

    static final PlutusData NEG_INF = PlutusData.constr(0), POS_INF = PlutusData.constr(2);

    @Test
    void timeAgreesWithClockAndTheWindowChecksWithValidatorGenerator() {
        Program after = fn("joust/time", "after"), before = fn("joust/time", "before"), since = fn("joust/time", "elapsed_since"),
                sinceAtMost = fn("joust/time", "elapsed_since_at_most"), startsAfter = fn("joust/context", "starts_at_or_after"),
                endsBefore = fn("joust/context", "ends_at_or_before");
        long[] ts = {0, 99, 100, 101, 150, 199, 200, 201, 1_000};
        for (long t : ts) {
            Ctx c = new Ctx(new byte[28], BigInteger.ZERO, BigInteger.ZERO, big(100), big(200));
            same("after " + t, () -> Clock.after(c, big(t)), after, ctx(100, 200), i(t));
            same("before " + t, () -> Clock.before(c, big(t)), before, ctx(100, 200), i(t));
            same("elapsedSince " + t, () -> big(100 - t).max(BigInteger.ZERO), since, ctx(100, 200), i(t));
            same("elapsedSinceAtMost " + t, () -> big(200 - t).max(BigInteger.ZERO), sinceAtMost, ctx(100, 200), i(t));
            for (boolean inclusive : new boolean[]{true, false}) {
                PlutusData window = PlutusData.constr(0, bound(finite(100), inclusive), bound(finite(200), inclusive));
                // ValidatorGenerator: Finite f -> f.time() >= t (start), <= t (end); an infinite bound never passes.
                vector("startsAtOrAfter " + t, bool(100 >= t), startsAfter, window, i(t));
                vector("endsAtOrBefore " + t, bool(200 <= t), endsBefore, window, i(t));
            }
            PlutusData open = PlutusData.constr(0, bound(NEG_INF, true), bound(POS_INF, true));
            vector("startsAtOrAfter -inf " + t, bool(false), startsAfter, open, i(t));
            vector("endsAtOrBefore +inf " + t, bool(false), endsBefore, open, i(t));
        }
    }

    static String hexOf(byte[] b) {
        return "#" + HexFormat.of().formatHex(b);
    }
}
