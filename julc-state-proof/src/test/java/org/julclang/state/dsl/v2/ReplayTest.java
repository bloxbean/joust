package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReplayTest {
    private static final String SOURCE = """
            jsc 1
            package demo
            contract Example {
              state { owner: Key, count: Int }
              init() { return { owner: caller, count: 0 } }
              action subtract(by: Int) only owner {
                require(by > 0, "positive")
                return { ...state, count: count - by }
              }
              invariant nonNegative = count >= 0
            }
            """;

    private static Symbolic route(String name) {
        Ir.Program p = JscV2.check(SOURCE, "Example.jsc", null);
        var s = new Symbolic(p, p.method(name));
        s.execute();
        return s;
    }

    private static HashMap<String, String> signedModel(Symbolic s) {
        var model = new HashMap<String, String>();
        s.signatures.values().forEach(v -> model.put(v, "true"));
        if (s.inputs.containsKey("validFrom")) model.put(s.inputs.get("validFrom").scalar(), "10");
        if (s.inputs.containsKey("validTo")) model.put(s.inputs.get("validTo").scalar(), "20");
        if (s.method.usesCtx()) model.put(s.inputs.get("caller").scalar(), "0");
        return model;
    }

    @Test void onlyOwnerDoesNotInventACallerAndReplaysLargeNegativeRefusal() {
        var s = route("subtract");
        var model = signedModel(s);
        String by = BigInteger.ONE.shiftLeft(90).toString();
        model.put(s.inputs.get("old.owner").scalar(), BigInteger.ONE.shiftLeft(224).subtract(BigInteger.ONE).toString());
        model.put(s.inputs.get("old.count").scalar(), "0");
        model.put(s.inputs.get("args.by").scalar(), by);
        model.put(s.next.field("count").scalar(), "-" + by);
        var r = Replay.run(s, model, IrJson.sourceHash(SOURCE));
        assertEquals(List.of("ff".repeat(28)), r.get("signers"));
        assertEquals("invariant:nonNegative", r.get("call"));
        assertEquals(Map.of("rec", "State", "fields", List.of(Map.of("bytes", "ff".repeat(28)), Map.of("int", "-" + by))),
                r.get("transition"));
        if (!System.getenv().getOrDefault("JOUST_JSC_RUN_VECTORS", "").isBlank()) assertEquals("matched", r.get("javascript"));
        model.put(s.next.field("count").scalar(), by);
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
    }

    @Test void transitionAloneCannotConfirmAViolation() {
        var s = route("subtract");
        var model = signedModel(s);
        model.put(s.old.field("owner").scalar(), "0");
        model.put(s.old.field("count").scalar(), "-1");
        model.put(s.arguments.get("by").scalar(), "1");
        model.put(s.next.field("count").scalar(), "-2");
        var invariant = Obligations.claims(s.program).getFirst();
        var ex = assertThrows(IllegalStateException.class, () -> Replay.confirm(s, model, null, invariant, false));
        assertTrue(ex.getMessage().contains("premise"));
        model.put(s.old.field("count").scalar(), "1");
        model.put(s.next.field("count").scalar(), "0");
        ex = assertThrows(IllegalStateException.class, () -> Replay.confirm(s, model, null, invariant, false));
        assertTrue(ex.getMessage().contains("predicate outcome"));
    }

    @Test void contextFreeUnsignedWitnessUsesAnUnobservedCarrier() {
        String source = SOURCE.replace(" only owner", "").replace("invariant nonNegative = count >= 0",
                "verify action subtract { ensures authorized = signedBy(old.owner) }");
        var p = JscV2.check(source, "Example.jsc", null);
        var s = new Symbolic(p, p.method("subtract"));
        s.execute();
        var claim = Obligations.claims(p).getFirst();
        String authorized = claim.test(s, s.next);
        var model = new HashMap<String,String>();
        model.put(s.old.field("owner").scalar(), "0");
        model.put(s.old.field("count").scalar(), "2");
        model.put(s.arguments.get("by").scalar(), "1");
        model.put(s.next.field("count").scalar(), "1");
        model.put(authorized, "false");
        var replay = Replay.confirm(s, model, IrJson.sourceHash(source), claim, false);
        assertEquals("accepted", replay.get("call"));
        String carrier = "00".repeat(27) + "01";
        assertEquals(List.of(carrier), replay.get("signers"));
        var tx = (Map<?,?>) ((Map<?,?>) replay.get("vector")).get("tx");
        assertEquals(carrier, tx.get("caller"));
        assertEquals(List.of(carrier), tx.get("signers"));
        assertEquals(Map.of("old.owner", "00".repeat(28), "old.count", "2", "args.by", "1",
                "next.owner", "00".repeat(28), "next.count", "1", "signedBy(" + "00".repeat(28) + ")", "false"),
                Replay.witness(s, model));
        model.put(authorized, "invalid");
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
        model.put(authorized, "true");
        assertThrows(IllegalStateException.class, () -> Replay.confirm(s, model, null, claim, false));
        model.put(s.old.field("owner").scalar(), BigInteger.ONE.shiftLeft(224).toString());
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
        model.put(s.old.field("owner").scalar(), "-1");
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
    }

    @Test void listRepresentativesAndOutOfDomainModels() {
        String source = """
                jsc 1
                package demo
                contract Example {
                  state { ints: List<Int>, bits: List<Bool>, keys: List<Key>, payload: Bytes }
                  init(ints: List<Int>, bits: List<Bool>, keys: List<Key>, payload: Bytes) {
                    return { ints: ints, bits: bits, keys: keys, payload: payload }
                  }
                }
                """;
        var p = JscV2.check(source, "Example.jsc", null);
        var s = new Symbolic(p, p.method("init"));
        s.execute();
        var model = new HashMap<String,String>();
        for (String field : List.of("ints","bits","keys")) model.put(s.arguments.get(field).field("length").scalar(), "2");
        model.put(s.arguments.get("payload").scalar(), "1");
        var replay = Replay.run(s, model, IrJson.sourceHash(source));
        assertEquals("accepted", replay.get("call"));
        var vector = (Map<?,?>) replay.get("vector");
        assertNull(vector.get("tx"));
        assertEquals(List.of(List.of(Map.of("int","0"), Map.of("int","0")), List.of(false,false),
                List.of(Map.of("bytes","00".repeat(28)), Map.of("bytes","00".repeat(27)+"01")), Map.of("bytes","00")),
                vector.get("args"));
        var length = s.arguments.get("ints").field("length").scalar();
        for (String invalid : List.of("-1", "4097")) {
            model.put(length, invalid);
            assertThrows(Symbolic.Unsupported.class, () -> Replay.run(s, model));
        }
    }

    @Test void unmodeledFiltersDoNotDiscardTheTransition() {
        String source = SOURCE.replace("count >= 0", "count / 2 >= 0");
        var p = JscV2.check(source, "Example.jsc", null);
        var s = new Symbolic(p, p.method("init"));
        s.execute();
        var result = Replay.run(s, signedModel(s), IrJson.sourceHash(source));
        assertNotNull(result.get("transition"));
        assertTrue(result.get("call").toString().startsWith("skipped:"));
    }

    @Test void initHasNoOldStateAndChecksCaller() {
        var s = route("init");
        String caller = s.inputs.get("caller").scalar();
        String signed = s.signatures.get(caller);
        var model = signedModel(s);
        var result = Replay.run(s, model, IrJson.sourceHash(SOURCE));
        assertEquals("accepted", result.get("call"));
        assertNull(((Map<?, ?>) result.get("vector")).get("state"));
        model.put(signed, "false");
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
        model.remove(signed);
        assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
    }

    @Test void replayUsesDeploymentAndTransactionValuesAndChecksOrderedPayouts() {
        String source = """
                jsc 1
                package demo
                contract Example {
                  params { recipient: Key, cap: Int }
                  state { owner: Key, count: Int, deadline: Int }
                  init() { return { owner: caller, count: 0, deadline: 10 } }
                  action distribute() payable open after deadline {
                    require(balance > 0, "empty")
                    pay(params.recipient, received)
                    pay(owner, 0)
                    if (received > 0) { pay(owner, 2) } else { pay(caller, 3) }
                    return { ...state, count: received }
                  }
                  invariant bounded = count <= params.cap
                }
                """;
        var p = JscV2.check(source, "Example.jsc", null);
        var s = new Symbolic(p, p.method("distribute"));
        s.execute();
        var model = signedModel(s);
        model.put(s.params.field("recipient").scalar(), "2");
        model.put(s.params.field("cap").scalar(), "7");
        model.put(s.old.field("owner").scalar(), "1");
        model.put(s.old.field("count").scalar(), "0");
        model.put(s.old.field("deadline").scalar(), "9");
        model.put(s.inputs.get("received").scalar(), "8");
        model.put(s.inputs.get("balance").scalar(), "100");
        model.put(s.payouts.get(2).active(), "true");
        model.put(s.payouts.get(3).active(), "false");
        String recipient = "00".repeat(27) + "02";
        String owner = "00".repeat(27) + "01";
        var result = Replay.run(s, model, IrJson.sourceHash(source));
        assertEquals("invariant:bounded", result.get("call"));
        assertEquals(List.of(Map.of("to", recipient, "lovelace", "8"), Map.of("to", owner, "lovelace", "2")), result.get("payouts"));
        var vector = (Map<?, ?>) result.get("vector");
        assertEquals(Map.of("rec", "Config", "fields", List.of(Map.of("bytes", recipient), Map.of("int", "7"))), vector.get("params"));
        var tx = (Map<?, ?>) vector.get("tx");
        assertEquals("10", tx.get("validFrom"));
        assertEquals("20", tx.get("validTo"));
        assertEquals("8", tx.get("received"));
        assertEquals("100", tx.get("balance"));
        if (!System.getenv().getOrDefault("JOUST_JSC_RUN_VECTORS", "").isBlank()) assertEquals("matched", result.get("javascript"));

        model.put(s.params.field("cap").scalar(), "8");
        assertEquals("accepted", Replay.run(s, model, IrJson.sourceHash(source)).get("call"));
        model.put(s.payouts.get(2).active(), "false");
        var changed = assertThrows(IllegalStateException.class, () -> Replay.run(s, model));
        assertTrue(changed.getMessage().contains("payouts differ"));
    }
}
