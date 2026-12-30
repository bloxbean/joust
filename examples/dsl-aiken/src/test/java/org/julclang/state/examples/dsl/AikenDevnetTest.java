package org.julclang.state.examples.dsl;

import com.bloxbean.cardano.client.account.Account;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.api.RequireException;
import org.julclang.state.examples.devkit.DevKit;
import org.julclang.state.runtime.InstanceNotFoundException;
import org.julclang.state.runtime.StateContractHandle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D10 "on a real ledger": the M1 contracts' Aiken validators on Yaci DevKit, through their generated clients
 * (the same clients as examples/dsl's). The DevKit node evaluates the Aiken scripts with its own evaluator. Each contract's
 * policy id is first checked to be the Aiken build's script hash (the build record), never the JuLC one. Vault and Escrow
 * run their examples' own DevKit tests (VaultDevnetAikenTest, EscrowDevnetAikenTest, copied); this class runs Counter2
 * and Oracle, and checks the policy ids of all four.
 */
@Tag("devnet")
class AikenDevnetTest {
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);

    @BeforeAll
    static void devkit() {
        assumeTrue(DevKit.isReachable(), "Yaci DevKit not reachable");
    }

    static String aikenHash(String contract) throws Exception {
        return BuildRecord.parse(Files.readString(AikenLegs.AIKEN_CLASSES.resolve(BuildRecord.resourcePath(AikenParityTest.PKG, contract))))
                .scriptHash();
    }

    static void tx(String what, String hash) {
        assertNotNull(hash, what);
        System.out.println("[aiken devnet] " + what + ": " + hash);
    }

    @Test
    void thePolicyIdsAreTheAikenScripts() throws Exception {
        for (var spec : java.util.List.of(Counter2Client.SPEC, OracleClient.SPEC, VaultClient.SPEC, EscrowClient.SPEC)) {
            String policy = StateContractHandle.policyIdFor(spec, null);
            assertEquals(aikenHash(spec.name()), policy, spec.name());
            assertNotEquals(com.bloxbean.cardano.client.util.HexUtil.encodeHexString(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                    .cborHex(AikenLegs.julcCborHex(spec.name())).build().getScriptHash()), policy, spec.name() + ": the JuLC script");
            System.out.println("[aiken devnet] " + spec.name() + " policy id (the Aiken script's hash): " + policy);
        }
    }

    @Test
    void counter2_lifecycle() throws Exception {
        var runtime = DevKit.runtime();
        Account owner = DevKit.fundedAccount(200);
        Account other = DevKit.fundedAccount(50);
        var counter = Counter2Client.deploy(runtime, owner);
        assertEquals(aikenHash("Counter2"), counter.instance().contract().policyId());
        System.out.println("[aiken devnet] Counter2 deployed: instance " + counter.instanceId());
        tx("Counter2 increment(5)", counter.increment(other, BigInteger.valueOf(5)).txHash());
        tx("Counter2 increment(2^200)", counter.increment(owner, BigInteger.TWO.pow(200)).txHash());
        assertEquals(BigInteger.TWO.pow(200).add(BigInteger.valueOf(5)), counter.current());
        assertThrows(RequireException.class, () -> counter.increment(owner, BigInteger.ZERO), "by = 0");
        assertThrows(Exception.class, () -> counter.reset(other), "reset by someone else");
        tx("Counter2 reset", counter.reset(owner).txHash());
        assertEquals(BigInteger.ZERO, counter.current());
        var closed = counter.close(owner);
        tx("Counter2 close", closed.txHash());
        assertEquals(BigInteger.valueOf(Counter2Client.SPEC.minAda()), closed.payouts().get(0).lovelace());
        assertThrows(InstanceNotFoundException.class, counter::state);
    }

    @Test
    void oracle_lifecycle() throws Exception {
        var runtime = DevKit.runtime();
        Account publisher = DevKit.fundedAccount(100);
        Account other = DevKit.fundedAccount(50);
        var oracle = OracleClient.deploy(runtime, publisher, BigInteger.valueOf(3_000_000));
        assertEquals(aikenHash("Oracle"), oracle.instance().contract().policyId());
        System.out.println("[aiken devnet] Oracle deployed: instance " + oracle.instanceId());
        long before = oracle.state().updatedAt().longValueExact();
        tx("Oracle post(5 ADA)", oracle.post(publisher, BigInteger.valueOf(5_000_000)).txHash());
        assertEquals(BigInteger.valueOf(5_000_000), oracle.state().price());
        assertTrue(oracle.state().updatedAt().longValueExact() >= before, "stamped with the later window's start");
        assertThrows(RequireException.class, () -> oracle.post(publisher, BigInteger.ZERO), "price 0");
        assertThrows(Exception.class, () -> oracle.post(other, BigInteger.valueOf(7)), "not the publisher");
        var closed = oracle.close(publisher);
        tx("Oracle close", closed.txHash());
        assertThrows(InstanceNotFoundException.class, oracle::state);
    }
}
