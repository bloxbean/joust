package org.julclang.state.toolchain;

import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payouts;
import org.julclang.state.examples.dsl.Jar;
import org.julclang.state.examples.dsl.JarClient;
import org.julclang.state.examples.dsl.JarValidator;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

/**
 * ADR-0026 M3c (#253 C125): Jar's validator contexts, which no four-way test builds: examples/dsl's DslTest scenario (the
 * create, a tip, a withdrawal, the two refused withdrawals and the close), each accepted transaction with the attack suite
 * ({@link Attacks}), on a harness with the M3 Aiken leg attached ({@link AikenLeg#of}). Without the leg it runs as a
 * plain JuLC harness test.
 */
class JscV2M3JarLegTest {
    static final byte[] OWNER = StateHarness.fill(28, 0x0A), ANN = StateHarness.fill(28, 0xA1);
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);

    static BigInteger ada(long n) {
        return ADA.multiply(BigInteger.valueOf(n));
    }

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    final StateHarness<Jar.State> jar = AikenLeg.of(JarClient.SPEC);

    @Test
    void jar_scenarioAndAttacks() {
        Ctx c0 = jar.ctx(OWNER, ada(5), BigInteger.ZERO);
        var create = jar.create(new JarValidator.CreateInstance(jar.seed(), ada(100), c0), Jar.init(ada(100), c0), c0);
        jar.assertAccepted(create);
        Attacks.assertAllRejected(jar, create);

        var s = new Jar.State(OWNER, ada(100), ada(8), BigInteger.ONE);
        var live = jar.live(s, ada(8));
        Ctx tip = jar.ctx(ANN, ada(2), ada(8));
        var tipTx = jar.act(live, new JarValidator.Tip(tip), Jar.tip(s, tip), ANN, tip);
        jar.assertAccepted(tipTx);
        Attacks.assertAllRejected(jar, tipTx);

        Ctx w = jar.ctx(OWNER, BigInteger.ZERO, ada(8));
        var r = Jar.withdraw(s, ada(4), w);
        var wTx = jar.act(live, new JarValidator.Withdraw(ada(4), w), r.state(), r.payouts(), OWNER, w);
        jar.assertAccepted(wTx);
        Attacks.assertAllRejected(jar, wTx);
        jar.assertRejected(jar.act(live, new JarValidator.Withdraw(ada(5), w), s, Payouts.of(OWNER, ada(5)), OWNER, w),
                "more than half before the goal");
        Ctx annW = jar.ctx(ANN, BigInteger.ZERO, ada(8));
        jar.assertRejected(jar.act(live, new JarValidator.Withdraw(ada(1), annW), s, Payouts.of(ANN, ada(1)), ANN, annW), "only owner");

        Ctx cl = jar.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        var close = jar.destroy(live, new JarValidator.Close(cl), new JarValidator.BurnInstance(), Jar.close(s, cl), OWNER, cl);
        jar.assertAccepted(close);
        Attacks.assertAllRejected(jar, close);
    }
}
