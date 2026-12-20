package org.julclang.state.aiken;

import org.julclang.compiler.CompilerOptions;
import org.julclang.compiler.CompilerTarget;
import org.julclang.compiler.JulcCompiler;
import org.julclang.compiler.LibrarySource;
import org.julclang.compiler.LibrarySourceResolver;
import org.julclang.compiler.OptimizationConfiguration;
import org.julclang.compiler.OptimizationLevel;
import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.stdlib.StdlibRegistry;
import org.julclang.vm.EvalResult;
import org.julclang.vm.LedgerEvaluationTarget;
import org.julclang.vm.PlutusLanguage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * {@code joust/address}'s reads against julc-state-api's {@code AddressAdapter} compiled by JuLC, on raw data (#236,
 * the author's address helpers; ADR-0026 I2 and D12, "equal on any data"). {@code paymentKey}, {@code paymentScript},
 * {@code hashOf}, {@code notOwnScript}, {@code sameCredential}, {@code sameAddress} and a match on a credential (the
 * Java lowering's switch) are compiled by JuLC (PV11, its default target) and run on JuLC's VM; the support library's
 * twins are exported ({@code aiken export}, typed parameters applied as raw data; silent, compact and verbose) and run beside
 * them.
 * Each case asserts the same result (or a failure on both sides) and the same traces.
 * <p>
 * JuLC's switch over a Credential (or a StakingCredential) dispatches on the constructor tag, binds and decodes the
 * taken constructor's fields whether the arm reads them or not, fails on any other tag, and never reads trailing fields;
 * an address's and an optional's own constructors are never checked ({@code isPresent} is tag 0, {@code isEmpty} tag 1).
 * Before, the support library matched with a two-way {@code when} (any tag but 0 a script, hashes decoded only where a
 * clause bound them) and compared credentials and addresses as data: {@code Constr 7 [h]} was a script and equal to
 * itself, {@code Constr 2 []} and {@code Constr 1 []} were different staking parts, and a key with an integer hash was
 * no script; JuLC fails, accepts, and fails on these.
 */
class AddressParityTest {

    @TempDir
    static Path tmp;
    static Path dir;
    static final Map<String, Program> AIKEN = new HashMap<>();
    static final Map<String, Program> JULC = new LinkedHashMap<>();
    static int cases, failing;

    static final String PROBE = """
            package addrprobe;

            import org.julclang.core.PlutusData;
            import org.julclang.ledger.Address;
            import org.julclang.ledger.Credential;
            import org.julclang.stdlib.Builtins;
            import org.julclang.state.api.AddressAdapter;

            public class AddrProbe {
                public static PlutusData paymentKey(PlutusData a) {
                    return (PlutusData) (Object) AddressAdapter.paymentKey((Address) (Object) a);
                }
                public static PlutusData paymentScript(PlutusData a) {
                    return (PlutusData) (Object) AddressAdapter.paymentScript((Address) (Object) a);
                }
                public static byte[] hashOf(PlutusData c) {
                    return AddressAdapter.hashOf((Credential) (Object) c);
                }
                public static boolean notOwnScript(PlutusData a, PlutusData p) {
                    return AddressAdapter.notOwnScript((Address) (Object) a, Builtins.unBData(p));
                }
                public static boolean sameCredential(PlutusData a, PlutusData b) {
                    return AddressAdapter.sameCredential((Credential) (Object) a, (Credential) (Object) b);
                }
                public static boolean sameAddress(PlutusData a, PlutusData b) {
                    return AddressAdapter.sameAddress((Address) (Object) a, (Address) (Object) b);
                }
                public static long credentialMatch(PlutusData c) {
                    Credential v = (Credential) (Object) c;
                    return switch (v) {
                        case Credential.PubKeyCredential x -> 0L;
                        case Credential.ScriptCredential x -> 1L;
                    };
                }
                public static long credentialAny(PlutusData c) {
                    Credential v = (Credential) (Object) c;
                    return switch (v) {
                        case Credential.PubKeyCredential x -> 0L;
                        case Credential.ScriptCredential x -> 0L;
                    };
                }
            }
            """;

    @BeforeAll
    static void build() {
        TestAiken.compiler();
        dir = AikenProject.builder("joust/probes").files(TestAiken.fixture("probes", "lib/probe/values.ak")).build()
                .writeTo(tmp.resolve("probes"));
        Map<String, LibrarySource> pool = LibrarySourceResolver.scanClasspathSources(AddressParityTest.class.getClassLoader(), problem -> { });
        var options = OptimizationConfiguration.apply(new CompilerOptions().setTarget(CompilerTarget.PLUTUS_V3_PV11),
                OptimizationLevel.DEFAULT_PROFILE_ID, null);
        options.setJarLibrarySources(LibrarySourceResolver.jarSourceTexts(pool, pool));
        var compiler = new JulcCompiler(StdlibRegistry.defaultRegistry(), options);
        var libs = LibrarySourceResolver.resolveLibrarySources(PROBE, pool).stream().map(LibrarySource::source).toList();
        for (String name : List.of("paymentKey", "paymentScript", "hashOf", "notOwnScript", "sameCredential", "sameAddress", "credentialMatch", "credentialAny")) {
            var r = compiler.compileMethod(PROBE, name, libs);
            assertFalse(r.hasErrors(), name + ": " + r.diagnostics());
            JULC.put(name, r.program());
        }
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] address parity: " + cases + " raw-data cases agree with AddressAdapter compiled by JuLC (" + failing
                + " fail on both sides), at silent, compact and verbose");
    }

    /** The support library's twin, exported at a trace level (the optimiser keeps or drops reads differently at each). */
    static Program aiken(String name, TraceLevel level) {
        return AIKEN.computeIfAbsent(name + "/" + level, k -> TestAiken.exported(TestAiken.compiler().export(dir, "probe/values", name, level)));
    }

    /** JuLC's program on the ledger's semantics (PV11: case on builtin constants, as its validators run). */
    static TestAiken.Outcome julc(String name, PlutusData... args) {
        Term t = JULC.get(name).term();
        for (PlutusData a : args) t = Term.apply(t, Term.const_(Constant.data(a)));
        EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t), LedgerEvaluationTarget.pv11(PlutusLanguage.PLUTUS_V3));
        if (r instanceof EvalResult.Success s && s.resultTerm() instanceof Term.Const c) return new TestAiken.Outcome(TestAiken.asData(c.value()), s.traces());
        if (r instanceof EvalResult.Success s) throw new IllegalStateException("not a constant: " + s.resultTerm());
        return new TestAiken.Outcome(null, r instanceof EvalResult.Failure f ? f.traces() : List.of());
    }

    /** The same result (or a failure on both sides) and the same traces; returns JuLC's result (null: it fails). */
    static PlutusData same(String julcName, String aikenName, PlutusData... args) {
        var j = julc(julcName, args);
        String what = aikenName + " " + Arrays.stream(args).map(TestAiken::show).toList();
        // Silent and compact, the levels a validator is built at (traces compared exactly); verbose too (review r7 on #238,
        // C23: the optimiser keeps or drops reads differently at each level), its result compared, and its traces only
        // as compiler-generated diagnostics (an `expect`'s source text) beside JuLC's, which are none here.
        for (TraceLevel level : List.of(TraceLevel.SILENT, TraceLevel.COMPACT, TraceLevel.VERBOSE)) {
            var a = TestAiken.apply(aiken(aikenName, level), args);
            assertThat(TestAiken.show(a.value())).as(what + " " + level).isEqualTo(TestAiken.show(j.value()));
            if (level == TraceLevel.VERBOSE) {
                assertThat(j.traces()).as(what + ": JuLC traces nothing here").isEmpty();
                if (!j.failed()) assertThat(a.traces()).as(what + " traces " + level).isEmpty();
            } else {
                assertThat(a.traces()).as(what + " traces " + level).isEqualTo(j.traces());
            }
        }
        cases++;
        if (j.failed()) failing++;
        return j.value();
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static final byte[] H = new byte[28];
    static final byte[] H2 = filled(28, 0x22);

    static byte[] filled(int n, int v) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) v);
        return b;
    }

    static PlutusData c(int tag, PlutusData... fs) {
        return PlutusData.constr(tag, fs);
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData h() {
        return b(H);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(BigInteger.valueOf(v));
    }

    static PlutusData address(PlutusData cred, PlutusData stake) {
        return c(0, cred, stake);
    }

    static final PlutusData NONE = c(1);

    /** Credentials: the ledger's, other or short hashes, an integer hash, none, another tag, trailing fields, not a constructor. */
    static List<PlutusData> credentials() {
        return List.of(c(0, h()), c(1, h()), c(0, b(H2)), c(1, b(H2)), c(0, b(new byte[]{1})), c(0, i(5)), c(1, i(5)), c(0), c(1),
                c(2, h()), c(7, h(), i(1)), c(0, h(), i(1)), c(1, h(), i(1)), i(1), c(2), b(H));
    }

    static PlutusData pointer(PlutusData... fs) {
        return c(0, c(1, fs));
    }

    static PlutusData staked(PlutusData cred) {
        return c(0, c(0, cred));
    }

    /** Staking parts: none (with a field too), a hash, a pointer (short, long, not integers), Some without a field, other tags. */
    static List<PlutusData> stakes() {
        return List.of(NONE, c(1, i(3)), staked(c(0, h())), staked(c(1, h())), staked(c(0, b(H2))), pointer(i(1), i(2), i(3)),
                pointer(i(1), i(2), i(4)), pointer(i(1), i(2), i(3), i(4)), pointer(i(1)), pointer(b(H), i(2), i(3)),
                pointer(i(9), i(2), b(H)), c(0), c(0, c(2, c(0, h()))), c(0, c(0)), c(2), i(1), c(0, c(0, c(0, h())), i(1)),
                staked(c(7, h())), staked(c(0, i(1))), c(0, c(0, c(0, h()), i(1))));
    }

    // ---- tests -----------------------------------------------------------------------------------------------------

    @Test
    void credentialReadsDispatchOnTheTag() {
        for (PlutusData cr : credentials()) {
            same("hashOf", "hash_of", cr);
            same("credentialMatch", "credential_match", cr);
            same("credentialAny", "credential_any", cr);
            for (PlutusData s : List.of(NONE, i(1))) {
                PlutusData a = address(cr, s);
                same("paymentKey", "payment_key", a);
                same("paymentScript", "payment_script", a);
                same("notOwnScript", "not_own_script", a, h());
                same("notOwnScript", "not_own_script", a, b(H2));
            }
            for (PlutusData other : credentials()) same("sameCredential", "same_credential", cr, other);
        }
    }

    @Test
    void theShapesTheTwoWayWhenGotWrong() {
        // A credential with tag 7 (or 2) is no script: JuLC fails (no branch); Aiken took it for a script.
        assertThat(same("paymentKey", "payment_key", address(c(7, h(), i(1)), NONE))).isNull();
        assertThat(same("notOwnScript", "not_own_script", address(c(2, h()), NONE), h())).isNull();
        // A key with an integer hash: JuLC decodes the hash in the key's branch too, and fails.
        assertThat(same("paymentScript", "payment_script", address(c(0, i(5)), NONE))).isNull();
        assertThat(same("notOwnScript", "not_own_script", address(c(0, i(5)), NONE), h())).isNull();
        // Equal as data, but no credential: JuLC fails; Aiken said equal.
        assertThat(same("sameCredential", "same_credential", c(7, h()), c(7, h()))).isNull();
        // A trailing field is never read: the same credential, the same address.
        assertThat(same("sameCredential", "same_credential", c(0, h(), i(1)), c(0, h()))).isEqualTo(PlutusData.constr(1));
        // isPresent is tag 0 and isEmpty tag 1: Constr 2 [] and None are the same staking part to JuLC.
        assertThat(same("sameAddress", "same_address", address(c(0, h()), c(2)), address(c(0, h()), NONE))).isEqualTo(PlutusData.constr(1));
        // An address's constructor is never checked.
        assertThat(same("paymentKey", "payment_key", c(5, c(0, h()), NONE))).isEqualTo(c(0, h()));
        assertThat(same("sameAddress", "same_address", c(5, c(0, h()), NONE), c(3, c(0, h()), NONE))).isEqualTo(PlutusData.constr(1));
        // A match on a credential with another tag fails, as the switch does.
        assertThat(same("credentialMatch", "credential_match", c(3, h()))).isNull();
        // Review r7 on #238 (C23), each also at verbose: a hash the arm ignores is still decoded (a script's by paymentKey,
        // a key's by a match whose arms read nothing); a malformed pointer against a staking hash; a malformed last pointer
        // component after an earlier unequal one (all three are decoded before they are compared).
        assertThat(same("paymentKey", "payment_key", address(c(1, i(5)), NONE))).isNull();
        assertThat(same("credentialAny", "credential_any", c(0, i(5)))).isNull();
        assertThat(same("credentialAny", "credential_any", c(1, b(new byte[]{1})))).isEqualTo(i(0));
        assertThat(same("sameAddress", "same_address", address(c(0, h()), pointer(b(H), i(2), i(3))), address(c(0, h()), staked(c(0, h())))))
                .isNull();
        assertThat(same("sameAddress", "same_address", address(c(0, h()), pointer(i(9), i(2), b(H))), address(c(0, h()), pointer(i(1), i(2), i(3)))))
                .isNull();
    }

    @Test
    void addressesCompareAsJulcReadsThem() {
        for (PlutusData s : stakes()) {
            for (PlutusData t : stakes()) {
                same("sameAddress", "same_address", address(c(0, h()), s), address(c(0, h()), t));
            }
            // Different payment credentials: the staking parts are never read.
            same("sameAddress", "same_address", address(c(0, h()), s), address(c(1, h()), NONE));
            same("sameAddress", "same_address", address(c(7, h()), s), address(c(0, h()), NONE));
        }
        // An address with fewer fields fails, whatever its credential.
        same("sameAddress", "same_address", c(0, c(0, h())), address(c(1, h()), NONE));
        same("sameAddress", "same_address", address(c(1, h()), NONE), c(0, c(0, h())));
        same("sameAddress", "same_address", c(0), c(0));
        same("sameAddress", "same_address", i(1), address(c(0, h()), NONE));
    }

    @Test
    void randomShapesAgree() {
        var r = new Random(236);
        List<PlutusData> creds = credentials(), stakes = stakes();
        int before = failing;
        for (int n = 0; n < 300; n++) {
            PlutusData a = r.nextInt(8) == 0 ? c(r.nextInt(4), creds.get(r.nextInt(creds.size())), stakes.get(r.nextInt(stakes.size())))
                    : address(creds.get(r.nextInt(creds.size())), stakes.get(r.nextInt(stakes.size())));
            PlutusData b = r.nextBoolean() ? a : address(creds.get(r.nextInt(4)), stakes.get(r.nextInt(stakes.size())));
            same("sameAddress", "same_address", a, b);
            same("paymentKey", "payment_key", a);
            same("notOwnScript", "not_own_script", a, r.nextBoolean() ? h() : b(H2));
        }
        assertThat(failing - before).isGreaterThan(100);
    }
}
