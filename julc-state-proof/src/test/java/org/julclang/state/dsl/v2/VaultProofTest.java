package org.julclang.state.dsl.v2;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Add requests to the real example in memory so transition changes always reach the verifier. */
@Tag("z3")
class VaultProofTest {
    private static String example() throws Exception {
        String vault = Files.readString(Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Vault.jsc"));
        return vault.substring(0,vault.lastIndexOf('}')) + """
                  verify invariant solvent = state.total >= 0
                  verify action deposit {
                    ensures credited = next.total == old.total + received
                    ensures positive = received > 0
                  }
                  verify action withdraw {
                    ensures unlocked = validFrom >= old.unlockAt
                    ensures authorized = signedBy(old.owner)
                    ensures debited = next.total == old.total - args.amount
                    ensures paid = paidTo(old.owner) == args.amount
                  }
                }
                """;
    }

    private static Map<String,Object> check(String src, String name, String route) {
        var p = JscV2.check(src,"Vault.jsc",null);
        var c = Obligations.claims(p).stream().filter(x -> x.id().endsWith("/" + name)).findFirst().orElseThrow();
        return new Obligations().check(p,c,p.method(route),IrJson.sourceHash(src));
    }

    @Test void allVaultRoutes() throws Exception {
        String src = example();
        var p = JscV2.check(src,"Vault.jsc",null);
        int n = 0;
        for (var c : Obligations.claims(p)) for (var route : Obligations.routes(p,c)) {
            var row = new Obligations().check(p,c,route,IrJson.sourceHash(src));
            assertEquals("MODEL-VALID",row.get("status"),row::toString);
            n++;
        }
        assertEquals(9,n);
    }

    @Test void negativeControls() throws Exception {
        String src = example();
        // Removing the last context use removes the validity window altogether.
        assertEquals("UNSUPPORTED", check(src.replace(" after unlockAt",""), "unlocked", "withdraw").get("status"));
        for (var edit : List.of(
                List.of("Int) only owner","Int) open","authorized","withdraw"),
                List.of("pay(owner, amount)","pay(owner, amount - 1)","paid","withdraw"),
                List.of("received > 0,","received >= 0,","positive","deposit"),
                List.of("total: received","total: received - 1","solvent","init"))) {
            String mutant = src.replace(edit.get(0),edit.get(1));
            var row = check(mutant,edit.get(2),edit.get(3));
            assertEquals("REFUTED",row.get("status"),row::toString);
            var replay = (Map<?,?>)row.get("replay");
            assertEquals("accepted",replay.get("call"));
            if (!System.getenv().getOrDefault("JOUST_JSC_RUN_VECTORS", "").isBlank()) assertEquals("matched",replay.get("javascript"));
        }
    }

    @Test void exactBoundariesAndDeclaredEffects() throws Exception {
        String src = example();
        assertEquals("REFUTED",check(src.replace("validFrom >=","validFrom >"),"unlocked","withdraw").get("status"));
        assertEquals("VACUOUS",check(src.replace("require(amount <= total", "require(before(unlockAt), \"before\")\n    require(amount <= total"),
                "unlocked","withdraw").get("status"));
        assertEquals("VACUOUS",check(src.replace("pay(owner, amount)","pay(owner, -amount)"),
                "paid","withdraw").get("status"));
        String split = "if amount > 1 { pay(owner, amount - 1) }\n    pay(owner, 1)";
        assertEquals("MODEL-VALID",check(src.replace("pay(owner, amount)",split),"paid","withdraw").get("status"));
    }

    @Test void deploymentParametersAreShared() {
        String src = """
                jsc 1
                package demo
                contract Vault {
                  params { floor: Int }
                  state { total: Int }
                  init() { return { total: params.floor } }
                  action deposit(by: Int) {
                    require(by >= 0, "negative")
                    return { total: total + by }
                  }
                  verify invariant solvent = state.total >= params.floor
                }
                """;
        for (String route : List.of("init","deposit"))
            assertEquals("MODEL-VALID",check(src,"solvent",route).get("status"));
        var r = check(src.replace("total + by","total - by"),"solvent","deposit");
        assertEquals("REFUTED",r.get("status"),r::toString);
        assertTrue(r.get("replay").toString().contains("params"));
    }
}
