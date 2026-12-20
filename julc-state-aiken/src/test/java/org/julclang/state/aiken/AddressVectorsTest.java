package org.julclang.state.aiken;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.api.AddressAdapter;
import org.julclang.stdlib.Builtins;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code joust/address}'s checked inputs and memo decoders against julc-state-api's {@code AddressAdapter} on raw data
 * (review r1 on #236, M1): {@code credential_ok}/{@code address_ok} take a typed value, but a params value (the
 * validator's parameter, which Aiken does not validate) or a read state may hold any constructor, so they must decide
 * on the data as the JuLC twin does, every tag and field count. Each function is exported ({@code aiken export}, which
 * applies an argument as raw data) and run on JuLC's VM; the JuLC twin's data walk ({@code addressData},
 * {@code credentialData}, the same body on-chain and on the JVM) is the oracle: the same Bool, or both fail.
 */
class AddressVectorsTest {

    @TempDir
    static Path tmp;
    static Path dir;
    static final Map<String, Program> PROGRAMS = new HashMap<>();
    static int cases, refused;

    @BeforeAll
    static void project() {
        TestAiken.compiler();
        dir = AikenProject.builder("joust/probes").files(TestAiken.fixture("probes", "lib/probe/values.ak")).build()
                .writeTo(tmp.resolve("probes"));
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] address vectors: " + cases + " raw-data cases agree with AddressAdapter (" + refused + " refused)");
    }

    static Program fn(String name) {
        return PROGRAMS.computeIfAbsent(name, k -> TestAiken.exported(TestAiken.compiler().export(dir, "probe/values", name, TraceLevel.SILENT)));
    }

    // ---- the JuLC twin (its package-private data walks, by reflection) -----------------------------------------------

    static Boolean twin(String walk, PlutusData d) {
        try {
            Method m = AddressAdapter.class.getDeclaredMethod(walk, long.class, PlutusData.class);
            m.setAccessible(true);
            return (Boolean) m.invoke(null, Builtins.constrTag(d), Builtins.constrFields(d));
        } catch (InvocationTargetException e) {
            return null;   // the twin fails (unBData of a non-bytes field, unConstrData of a non-constructor)
        } catch (RuntimeException e) {
            return null;   // constrTag of a non-constructor
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void same(String fn, String walk, PlutusData d) {
        Boolean want = twin(walk, d);
        TestAiken.Outcome got = TestAiken.apply(fn(fn), d);
        String expected = want == null ? "FAILS" : TestAiken.show(PlutusData.constr(want ? 1 : 0));
        assertThat(TestAiken.show(got.value())).as(fn + " " + TestAiken.show(d)).isEqualTo(expected);
        cases++;
        if (!Boolean.TRUE.equals(want)) refused++;
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static final byte[] H = new byte[28];

    static PlutusData c(int tag, PlutusData... fs) {
        return PlutusData.constr(tag, fs);
    }

    static PlutusData h() {
        return PlutusData.bytes(H);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(BigInteger.valueOf(v));
    }

    static PlutusData credential(Random r) {
        return switch (r.nextInt(8)) {
            case 0, 1, 2 -> c(r.nextInt(2), h());
            case 3 -> c(r.nextInt(4), h());
            case 4 -> c(r.nextInt(2), PlutusData.bytes(new byte[r.nextInt(33)]));
            case 5 -> c(r.nextInt(2), h(), i(r.nextInt(9)));
            case 6 -> c(r.nextInt(2));
            default -> r.nextBoolean() ? i(1) : c(r.nextInt(2), i(5));
        };
    }

    static PlutusData stake(Random r) {
        return switch (r.nextInt(8)) {
            case 0, 1 -> c(1);
            case 2, 3 -> c(0, c(0, credential(r)));
            case 4 -> c(0, c(1, i(1), i(2), i(3)));   // a pointer
            case 5 -> c(1, i(3));
            case 6 -> c(0, c(0, credential(r)), i(1));
            default -> c(r.nextInt(3), c(r.nextInt(3), credential(r)));
        };
    }

    static PlutusData address(Random r) {
        return switch (r.nextInt(6)) {
            case 0, 1, 2 -> c(0, credential(r), stake(r));
            case 3 -> c(r.nextInt(6), credential(r), stake(r));
            case 4 -> c(0, credential(r), stake(r), i(9));
            default -> c(0, credential(r));
        };
    }

    // ---- tests -----------------------------------------------------------------------------------------------------

    @Test
    void theReviewsCounterexamplesAreRefused() {
        // Fable's table (M1): an address with constructor 5, a credential with tag 9 and two fields, a pointer's three
        // fields, a trailing field; and credential tags 2 and 7.
        List<PlutusData> addresses = List.of(
                c(0, c(0, h()), c(1)),
                c(5, c(0, h()), c(1)),
                c(0, c(9, h(), i(1)), c(1, i(3)), i(9)),
                c(0, c(0, PlutusData.bytes(new byte[]{1})), c(1)),
                c(0, c(0, h()), c(0, c(0, c(1, h())))),
                c(0, c(0, h()), c(0, c(0, c(0, h())), i(1))),
                c(0, c(0, h()), c(1, i(3))),
                c(0, c(0, h()), c(0, c(1, i(1), i(2), i(3)))));
        for (PlutusData a : addresses) same("address_ok", "addressData", a);
        for (PlutusData cr : List.of(c(0, h()), c(1, h()), c(2, h()), c(7, h(), i(5)), c(1, h(), i(5)), c(0)))
            same("credential_ok", "credentialData", cr);
        assertThat(twin("addressData", c(5, c(0, h()), c(1)))).isFalse();
        assertThat(TestAiken.apply(fn("address_ok"), c(5, c(0, h()), c(1))).value()).isEqualTo(PlutusData.constr(0));
    }

    @Test
    void randomShapesAgreeWithTheTwin() {
        var r = new Random(236);
        for (int n = 0; n < 400; n++) {
            same("address_ok", "addressData", address(r));
            same("credential_ok", "credentialData", credential(r));
        }
        assertThat(refused).isGreaterThan(100);
    }
}
