package org.julclang.state.dsl.v2;

import java.util.*;

/** Independent induction steps and local postconditions. Output filters belong only in feasibility. */
final class Obligations {
    record Claim(String id, String action, Syntax.Pos pos, boolean explicit, Ir.Invariant invariant, Ir.Proof proof) {
        String test(Symbolic execution, Symbolic.Value state) {
            return invariant != null ? execution.invariant(invariant, state) : execution.proof(proof, state);
        }
    }

    static List<Claim> claims(Ir.Program p) {
        var claims = new ArrayList<Claim>();
        String prefix = p.pkg() + "." + p.name();
        for (var inv : p.invariants()) {
            if (inv.on() != null) continue; // Only direct state declarations are selectable.
            boolean requested = p.proofs().stream().anyMatch(q -> q.action() == null && q.predicate() == null && q.name().equals(inv.name()));
            claims.add(new Claim(prefix + "/invariant/" + inv.name(), null, inv.pos(), requested, inv, null));
        }
        for (var proof : p.proofs()) {
            if (proof.predicate() == null) continue;
            String id = prefix + (proof.action() == null ? "/invariant/" : "/action/" + proof.action() + "/") + proof.name();
            claims.add(new Claim(id, proof.action(), proof.pos(), true, null, proof));
        }
        return claims;
    }

    static List<Ir.Method> routes(Ir.Program p, Claim claim) {
        if (claim.action != null) return List.of(Objects.requireNonNull(p.method(claim.action)));
        var routes = p.methods().stream()
                .filter(m -> m.kind().createsInstance() || m.kind() == Ir.Kind.ACTION).toList();
        if (routes.stream().noneMatch(m -> m.kind().createsInstance()))
            throw new IllegalStateException("missing creation route");
        return routes;
    }

    private static void symbols(Symbolic.Value value, Set<String> ids) {
        if (value.atom() != null && value.atom().startsWith("v")) ids.add(value.atom());
        value.fields().values().forEach(v -> symbols(v, ids));
    }

    private final String solverVersion;
    Obligations() { this(null); }
    Obligations(String solverVersion) { this.solverVersion = solverVersion; }

    private final Map<String, Object> row = new LinkedHashMap<>();
    private final Map<String, String> queries = new LinkedHashMap<>();

    Map<String, Object> check(Ir.Program p, Claim claim, Ir.Method route, String digest) {
        row.put("id", claim.id());
        row.put("file", p.fileName());
        row.put("line", claim.pos.line());
        row.put("column", claim.pos.col());
        row.put("route", route.name());
        row.put("routeLine", route.pos().line());
        row.put("subject", "source");
        row.put("backend", "z3");
        row.put("goal", claim.action != null ? "postcondition" : route.kind().createsInstance() ? "base" : "preservation");
        row.put("queries", queries);
        long start = System.nanoTime();
        try {
            row.put("status", evaluate(p, claim, route, digest));
        } catch (Symbolic.Unsupported e) {
            row.put("status", "UNSUPPORTED");
            row.put("reason", e.getMessage());
        } catch (RuntimeException e) {
            row.put("status", "ERROR");
            row.put("reason", e.toString());
        }
        row.put("elapsedMs", (System.nanoTime() - start) / 1000000);
        return row;
    }

    private String evaluate(Ir.Program p, Claim claim, Ir.Method route, String digest) {
        var s = new Symbolic(p, route);
        var assumptions = s.assumptions();
        if (claim.action() == null && !route.kind().createsInstance()) assumptions.add("old state satisfies " + claim.id());
        row.put("assumptions", assumptions);
        s.execute();
        String premise = claim.action == null && s.old != null ? claim.test(s, s.old) : "true";
        String goal = claim.test(s, s.next);
        String base = s.prelude() + "(assert " + premise + ")\n";
        var ids = new LinkedHashSet<String>();
        s.inputs.values().forEach(v -> symbols(v, ids));
        symbols(s.next, ids);
        for (var pay : s.payouts) {
            if (pay.active().startsWith("v")) ids.add(pay.active());
            symbols(pay.to(),ids);
            symbols(pay.amount(),ids);
        }
        s.signatures.forEach((key, flag) -> {
            if (key.startsWith("v")) ids.add(key);
            ids.add(flag);
        });
        var names = new LinkedHashMap<String,String>();
        s.inputs.forEach((name, value) -> names.put(name, value.scalar()));
        row.put("symbols", names);
        var bad = query("violation", base + "(assert (not " + goal + "))\n", List.copyOf(ids));
        switch (bad.status()) {
            case "sat" -> {
                row.put("model", bad.values());
                row.put("witness", Replay.witness(s,bad.values()));
                row.put("violation", "solver only");
                row.put("replay", Replay.confirm(s, bad.values(), digest, claim, false));
                row.put("violation", "reproduced");
                return "REFUTED";
            }
            case "unsat" -> {}
            default -> { return inconclusive(bad.status()); }
        }
        // Existence of a full call implies existence of a body-success premise. Never use this
        // conjunction to look for violations: that would assume the invariant being proved.
        var filters = s.outputFilters();
        var feasible = query("fullCall", s.prelude() + "(assert " + premise + ")\n(assert "
                + Symbolic.and(filters) + ")\n", List.copyOf(ids));
        return switch (feasible.status()) {
            case "sat" -> {
                row.put("successWitness", feasible.values());
                var replay = Replay.confirm(s, feasible.values(), digest, claim, true);
                if (!"accepted".equals(replay.get("call"))) throw new IllegalStateException("full call feasibility mismatch");
                row.put("successReplay", replay);
                yield "MODEL-VALID";
            }
            case "unsat" -> "VACUOUS";
            default -> inconclusive(feasible.status());
        };
    }

    private Z3.Answer query(String name, String prelude, List<String> ids) {
        queries.put(name, prelude + "(check-sat)\n");
        return Z3.solve(prelude, ids, solverVersion);
    }

    private static String inconclusive(String status) {
        return status.equals("timeout") ? "TIMEOUT" : "UNKNOWN";
    }
}
