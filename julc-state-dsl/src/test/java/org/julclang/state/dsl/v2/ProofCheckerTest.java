package org.julclang.state.dsl.v2;

import java.util.List;
import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProofCheckerTest {
    private static final String SOURCE = """
            jsc 1
            package demo
            contract Counter {
              state { count: Int, owner: Key, items: List<Int> }
              init() { return { count: 0, owner: caller, items: [] } }
              action inc(by: Int) only owner { return { ...state, count: count + by } }
              invariant positive = count >= 0
              verify invariant positive
              verify invariant bounded = state.count >= -1
              verify action inc {
                ensures delta = next.count - old.count == args.by
                ensures authorized = signedBy(old.owner) && paidTo(old.owner) == 0
                ensures empty = old.items.isEmpty ? next.items.length == 0 : true
              }
            }
            """;

    @Test void typedWithSeparateScopes() {
        var p = JscV2.check(SOURCE, "Counter.jsc", null);
        assertEquals(5, p.proofs().size());
        for (String predicate : List.of("args.missing == 0", "old.missing == 0", "next.count", "state.count == 0",
                "signedBy(old.count)", "paidTo()", "signedBy(old.owner, old.owner)", "unknown(old.owner)",
                "old.count / 2 == 0", "params.limit == 0", "reads.oracle.count == 0", "old.owner == args.by",
                "args.by + true == 0", "old.items.length", "true ? false : 1", "1 && true", "!1"))
            invalid(SOURCE.replace("next.count - old.count == args.by", predicate));
        invalid(SOURCE.replace("verify invariant positive", "verify invariant missing"));
        invalid(SOURCE.replace("verify invariant bounded", "verify invariant positive"));
        invalid(SOURCE.replace("action inc {", "action missing {"));
        invalid(SOURCE.replace("ensures delta", "ensures empty"));
        invalid(SOURCE.replace("ensures empty", "} verify action inc { ensures empty"));
        invalid(SOURCE.replace("state.count >= -1", "old.count >= 0"));
    }

    private static void invalid(String source) {
        assertThrows(JscException.class, () -> JscV2.check(source, "Counter.jsc", null), source);
    }
}
