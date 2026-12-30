package org.julclang.state.aiken;

import org.julclang.state.api.BytesAdapter;
import org.julclang.state.api.CryptoAdapter;
import org.julclang.state.api.MathAdapter;
import org.julclang.state.api.RequireException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The support library's own Aiken tests ({@code aiken check -D}, D4: warnings denied), its formatting, and the failure
 * messages its adapters trace at run time, compared with the JVM adapters' messages (I8).
 */
class SupportLibraryCheckTest {

    @TempDir
    static Path tmp;
    static Map<String, Object> report;
    static Path dir;

    @BeforeAll
    static void check() {
        var compiler = TestAiken.compiler();
        dir = AikenProject.builder("joust/support").build().writeTo(tmp.resolve("support"));
        report = Json.object(compiler.check(dir));
    }

    @SuppressWarnings("unchecked")
    static Map<String, List<String>> tracesByTest() {
        var out = new LinkedHashMap<String, List<String>>();
        for (Object m : (List<Object>) report.get("modules")) {
            var module = (Map<String, Object>) m;
            for (Object t : (List<Object>) module.get("tests")) {
                var test = (Map<String, Object>) t;
                out.put(module.get("name") + "." + test.get("title"), (List<String>) test.getOrDefault("traces", List.of()));
            }
        }
        return out;
    }

    @Test
    @SuppressWarnings("unchecked")
    void everySupportLibraryTestPassesWithWarningsDenied() {
        var summary = (Map<String, Object>) report.get("summary");
        System.out.println("[aiken] support library: aiken check -D " + summary);
        assertThat(((BigInteger) summary.get("failed")).intValue()).isZero();
        assertThat(((BigInteger) summary.get("total")).intValue()).isGreaterThanOrEqualTo(85);
        var modules = ((List<Object>) report.get("modules")).stream().map(m -> ((Map<String, Object>) m).get("name")).toList();
        assertThat(modules).contains("joust/auth", "joust/bytes", "joust/context", "joust/crypto", "joust/debug", "joust/instance", "joust/list",
                "joust/math", "joust/payout", "joust/reads", "joust/time");
    }

    /**
     * r2 C18: Aiken's {@code test … fail} also passes when the body returns False, so a refusal test could pass for the
     * wrong reason. Every {@code fail} test of the support library is written {@code (…) || True}, or ends in the
     * expression {@code True} alone after its {@code expect}s (m2d's seq boundary tests): either way its body is True
     * unless evaluation fails, so only a real failure passes it.
     */
    @Test
    void everyFailTestPassesOnlyOnAnEvaluationFailure() {
        var failTest = java.util.regex.Pattern.compile("(?ms)^test ([a-z0-9_]+)\\(\\) fail \\{\\n(.*?)\\n\\}\\n");
        int n = 0;
        for (var e : AikenResources.supportLibrary().entrySet()) {
            var m = failTest.matcher(new String(e.getValue(), java.nio.charset.StandardCharsets.UTF_8));
            while (m.find()) {
                String body = m.group(2).strip();
                assertThat(body.endsWith("|| True") || body.matches("(?s).*\\n\\s*True")).as(e.getKey() + ": " + m.group(1) + "\n" + body)
                        .isTrue();
                n++;
            }
        }
        assertThat(n).isGreaterThanOrEqualTo(30);
    }

    @Test
    void theSupportLibraryIsFormatted() {
        var r = TestAiken.compiler().run(dir, List.of("fmt", "--check", "lib/joust"));
        assertThat(r.exitCode()).as(r.stdout() + r.stderr()).isZero();
    }

    /** Each adapter's failure, run on the Aiken side by its `fail` test, traces the JVM adapter's message (I8). */
    @Test
    void adapterFailuresTraceTheJvmMessages() {
        var traces = tracesByTest();
        var expected = new LinkedHashMap<String, String>();
        expected.put("joust/bytes.slice_with_a_negative_start_fails", jvm(() -> BytesAdapter.slice(new byte[]{1}, BigInteger.valueOf(-1), BigInteger.ONE)));
        expected.put("joust/bytes.slice_with_a_start_of_2_31_fails", jvm(() -> BytesAdapter.slice(new byte[]{1}, BigInteger.ONE.shiftLeft(31), BigInteger.ONE)));
        expected.put("joust/bytes.slice_with_a_negative_length_fails", jvm(() -> BytesAdapter.slice(new byte[]{1}, BigInteger.ZERO, BigInteger.valueOf(-1))));
        expected.put("joust/bytes.take_with_a_negative_count_fails", jvm(() -> BytesAdapter.take(new byte[]{1}, BigInteger.valueOf(-1))));
        expected.put("joust/bytes.drop_past_2_31_fails", jvm(() -> BytesAdapter.drop(new byte[]{1}, BigInteger.ONE.shiftLeft(31))));
        expected.put("joust/bytes.byte_at_past_the_end_fails", jvm(() -> BytesAdapter.at(new byte[]{0, (byte) 0xFF}, BigInteger.TWO)));
        expected.put("joust/bytes.byte_at_a_negative_index_fails", jvm(() -> BytesAdapter.at(new byte[]{0}, BigInteger.valueOf(-1))));
        expected.put("joust/math.div_by_zero_fails", jvm(() -> MathAdapter.div(BigInteger.ONE, BigInteger.ZERO)));
        expected.put("joust/math.mod_by_zero_fails", jvm(() -> MathAdapter.mod(BigInteger.ONE, BigInteger.ZERO)));
        expected.put("joust/math.pow_past_1024_fails", jvm(() -> MathAdapter.pow(BigInteger.ONE, BigInteger.valueOf(1025))));
        expected.put("joust/math.pow_with_a_negative_exponent_fails", jvm(() -> MathAdapter.pow(BigInteger.TWO, BigInteger.valueOf(-1))));
        expected.put("joust/crypto.a_31_byte_key_fails", jvm(() -> CryptoAdapter.verifyEd25519(new byte[31], new byte[0], new byte[64])));
        expected.put("joust/crypto.a_63_byte_signature_fails", jvm(() -> CryptoAdapter.verifyEd25519(new byte[32], new byte[0], new byte[63])));
        // Generated rows (the Java lowering's own Require messages: JavaEmitter's nth/take/drop/asKey helpers).
        expected.put("joust/list.nth_with_a_negative_index_fails", "nth: a negative index");
        expected.put("joust/list.take_with_a_negative_count_fails", "take: a negative count");
        expected.put("joust/list.drop_with_a_negative_count_fails", "drop: a negative count");
        // r3 C21: f is called in ascending order: f fails at 2 ("first") before it could at 5 ("second").
        expected.put("joust/list.range_map_calls_f_in_ascending_order", "first");
        expected.put("joust/list.range_filter_calls_f_in_ascending_order", "first");
        expected.put("joust/bytes.as_key_refuses_27_bytes", "asKey: not a 28-byte key hash");
        expected.put("joust/bytes.as_hash_refuses_29_bytes", "asHash: not a 28-byte script hash");
        expected.forEach((test, message) -> {
            assertThat(traces).as(test).containsKey(test);
            assertThat(traces.get(test)).as(test).last().isEqualTo(message);
        });
        System.out.println("[aiken] " + expected.size() + " adapter failures trace the JVM's messages");
    }

    /** The message of the RequireException the JVM adapter throws. */
    static String jvm(Runnable call) {
        try {
            call.run();
        } catch (RequireException e) {
            return e.getMessage();
        }
        throw new AssertionError("the JVM adapter did not refuse");
    }
}
