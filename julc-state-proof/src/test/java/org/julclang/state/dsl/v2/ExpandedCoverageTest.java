package org.julclang.state.dsl.v2;

import java.math.BigInteger;
import java.nio.file.*;
import java.util.*;
import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("z3")
class ExpandedCoverageTest {
    private static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");

    private static String example(String name, String property) throws Exception {
        String text = Files.readString(EXAMPLES.resolve(name + ".jsc"));
        return text.substring(0, text.lastIndexOf('}')) + "  " + property + "\n}\n";
    }

    private static Map<String,Object> check(String name, String text, String method, String status) throws Exception {
        String file = name + ".jsc";
        var modules = JscModules.of(Map.of(file, text, "Oracle.jsc", Files.readString(EXAMPLES.resolve("Oracle.jsc"))));
        var p = JscV2.check(text, file, file, modules, JavaLibraries.NONE, null);
        var claim = Obligations.claims(p).stream().filter(Obligations.Claim::explicit).findFirst().orElseThrow();
        var row = new Obligations().check(p, claim, p.method(method), IrJson.sourceHash(text));
        assertEquals(status, row.get("status"), row::toString);
        if (!System.getenv().getOrDefault("JOUST_JSC_RUN_VECTORS", "").isBlank() && Set.of("MODEL-VALID", "REFUTED").contains(status)) {
            var replay = (Map<?,?>) row.get(status.equals("REFUTED") ? "replay" : "successReplay");
            assertEquals("matched", replay.get("javascript"));
        }
        return row;
    }

    @Test void signerAndReadOnlyRoutesCannotAssumeAWindow() throws Exception {
        for (String predicate : List.of("validFrom < validTo", "validTo - validFrom <= 3600000", "balance >= 0")) {
            for (String name : List.of("Counter2", "Desk")) {
                String route = name.equals("Desk") ? "quote" : "reset";
                String src = example(name, "verify action " + route + " { ensures narrow = " + predicate + " }");
                var row = check(name, src, route, "UNSUPPORTED");
                assertTrue(row.get("reason").toString().contains("no context"));
                assertFalse(row.get("assumptions").toString().contains("validTo"));
            }
        }
        var row = check("Counter2", example("Counter2", "verify action reset { ensures unsigned = !signedBy(old.owner) }"),
                "reset", "REFUTED");
        assertEquals("reproduced", row.get("violation"));
        var witness = (Map<?,?>) row.get("witness");
        for (String key : List.of("caller", "validFrom", "validTo")) assertFalse(witness.containsKey(key));
    }

    @Test void snapshotsAreTypedButNoForeignInvariantIsAssumed() throws Exception {
        String src = example("Desk", "verify action quote { ensures fresh = next.price == reads.feed.price }");
        check("Desk", src, "quote", "MODEL-VALID");
        check("Desk", src.replace("price: p.price", "price: price"), "quote", "REFUTED");
        check("Desk", src.replace("== reads.feed.price", "> 0"), "quote", "REFUTED");
        assertThrows(JscException.class, () -> check("Desk", src.replace("reads.feed", "reads.unknown"), "quote", ""));
    }

    @Test void ordinaryStateIsIndependentOfOwnedObjects() throws Exception {
        String src = example("Armory", "verify action setOpen { ensures ownerSigned = signedBy(old.keeper) }");
        check("Armory", src, "setOpen", "MODEL-VALID");
        check("Armory", src.replace(") only keeper", ") open"), "setOpen", "REFUTED");
        check("Desk", example("Desk", "verify action shelve { ensures grows = next.filed > old.filed }"),
                "shelve", "UNSUPPORTED");
    }

    @Test void backerCanBeSetOrCleared() throws Exception {
        String src = example("Pledges", "verify action setBacker { ensures assigned = next.lastBacker == args.who }");
        check("Pledges", src, "setBacker", "MODEL-VALID");
        check("Pledges", src.replace("lastBacker: who", "lastBacker: None"), "setBacker", "REFUTED");
        check("Pledges", src.replace("next.lastBacker == args.who", "next.shares == old.shares"),
                "setBacker", "UNSUPPORTED");
    }

    @Test void enumPayloadAndTagBothMatter() throws Exception {
        String src = example("Inbox", "verify action set { ensures exact = next.kind == args.newKind }");
        check("Inbox", src, "set", "MODEL-VALID");
        check("Inbox", src.replace("kind: newKind", "kind: Plain"), "set", "REFUTED");
        String constant = src.replace("kind: newKind", "kind: Bonus { factor: 5 }")
                .replace("verify action set { ensures exact = next.kind == args.newKind }",
                        "invariant five = kind != Bonus { factor: 4 }\n  verify invariant five");
        check("Inbox", constant, "set", "MODEL-VALID");
        check("Inbox", constant.replace("factor: 5", "factor: 4"), "set", "REFUTED");
    }

    @Test void quorumFiltersOnlyConstrainSuccess() throws Exception {
        String src = example("TallyV1", "verify invariant attainable = state.needed <= state.voters.length");
        var row = check("TallyV1", src, "init", "REFUTED");
        assertTrue(((Map<?,?>) row.get("replay")).get("call").toString().startsWith("invariant:quorum"));
        check("TallyV1", src, "weigh", "MODEL-VALID");
        String guarded = src.replace("return { admin: caller", "require(!voters.isEmpty && needed == 1, \"need one\") return { admin: caller");
        check("TallyV1", guarded, "init", "MODEL-VALID");
        check("TallyV1", guarded.replace("needed == 1", "needed == 0"), "init", "VACUOUS");
        check("TallyV1", src.replace("state.needed <= state.voters.length", "state.voters == state.voters"), "init", "UNSUPPORTED");
    }

    @Test void inductionCoversEveryDirectWriterWithUnrelatedQuorumHandlers() throws Exception {
        String src = example("StakedCounterV1", "verify invariant nonNegative = state.count >= 0");
        for (String writer : List.of("init", "increment", "setSuccessor"))
            check("StakedCounterV1", src, writer, "MODEL-VALID");
        check("StakedCounterV1", src.replace("count + 1", "count - 1"), "increment", "REFUTED");
    }

    @Test void passiveBigMapCannotHideAnUnsupportedWrite() throws Exception {
        String src = example("Points", "verify invariant nonNegative = state.supply >= 0");
        check("Points", src, "init", "MODEL-VALID");
        check("Points", src, "award", "UNSUPPORTED");
    }

    @Test void listWitnessLimitNeverBoundsTheProof() throws Exception {
        String src = example("TallyV1", "verify invariant small = state.voters.length <= 10000");
        var row = check("TallyV1", src, "init", "UNSUPPORTED");
        assertEquals("list replay size limit", row.get("reason"));
    }

    @Test void bytesPreserveLengthAndLeadingZeroes() throws Exception {
        var random = new Random(55);
        for (int width : List.of(0, 1, 2, 27, 28, 29, 32, 64, 256)) {
            var bytes = new byte[width];
            for (int i = 0; i < 20; i++) {
                assertArrayEquals(bytes, ByteRank.decode(ByteRank.encode(bytes)));
                random.nextBytes(bytes);
            }
            Arrays.fill(bytes, (byte) -1);
            assertEquals(ByteRank.encode(new byte[width + 1]), ByteRank.encode(bytes).add(BigInteger.ONE));
        }
        String src = example("StakedCounterV1",
                "verify action setSuccessor { ensures once = old.successor == # && next.successor == args.next }");
        check("StakedCounterV1", src, "setSuccessor", "MODEL-VALID");
        check("StakedCounterV1", src.replace("old.successor == # ", "old.successor == #00 "), "setSuccessor", "REFUTED");
        check("StakedCounterV1", src.replace("successor == #,", "successor == #0001,"), "setSuccessor", "REFUTED");
    }

    @Test void helperAndWideningThroughAConditional() throws Exception {
        String src = """
                jsc 1
                package demo
                fn magnitude(n: Int): Int = max(abs(n), 1)
                contract Choice {
                  state { owner: Key, payload: Bytes, amount: Int }
                  init() { return { owner: caller, payload: #, amount: 1 } }
                  action choose(useKey: Bool, b: Bytes, n: Int) only owner {
                    return { ...state, payload: useKey ? owner : b, amount: magnitude(n) }
                  }
                  verify action choose { ensures exact = next.amount > 0 && (args.useKey || next.payload == args.b) }
                }
                """;
        check("Choice", src, "choose", "MODEL-VALID");
        check("Choice", src.replace("max(abs(n), 1)", "abs(n)"), "choose", "REFUTED");
        check("Choice", src.replace("useKey ? owner : b", "useKey ? b : owner"), "choose", "REFUTED");
    }

    @Test void conversionRequiresExactly28Bytes() throws Exception {
        String src = example("Vectors", "verify action give { ensures valid = args.b != # }");
        check("Vectors", src, "give", "MODEL-VALID");
        var row = check("Vectors", src.replace("!= #", "== #"), "give", "REFUTED");
        assertEquals(56, ((Map<?,?>) row.get("witness")).get("args.b").toString().length());
        check("Vectors", src.replace("asKey(b)", "asKey(b == # ? b : #)"), "give", "VACUOUS");
    }
}
