package org.julclang.state.dsl.v2;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** ADR-0025 D8. Replay the assignment on both sides of the output checks. */
final class Replay {
    private final Map<String, String> model;

    private Replay(Map<String, String> model) {
        this.model = model;
    }

    static Map<String, Object> run(Symbolic s, Map<String, String> model) {
        return run(s, model, null);
    }

    static Map<String, Object> run(Symbolic s, Map<String, String> model, String sourceSha256) {
        return confirm(s, model, sourceSha256, null, true);
    }

    static Map<String, Object> confirm(Symbolic s, Map<String, String> model, String digest,
                                       Obligations.Claim claim, boolean expected) {
        return new Replay(model).replay(s, digest, claim, expected);
    }

    /** Keep names and values readable without the solver's generated identifiers. */
    static Map<String,String> witness(Symbolic s, Map<String,String> model) {
        var replay = new Replay(model);
        var fields = new LinkedHashMap<String,String>();
        s.inputs.forEach((name,slot) -> replay.describe(fields,name,slot));
        replay.describe(fields,"next",s.next);
        s.signatures.forEach((id,flag) -> fields.put("signedBy(" + hex(replay.key(id)) + ")", replay.resolve(flag)));
        return fields;
    }

    private void describe(Map<String,String> fields, String name, Symbolic.Value slot) {
        if (slot.type() instanceof Ty.Rec) {
            slot.fields().forEach((field,child) -> describe(fields,name + "." + field,child));
        } else if (Ty.isBytes(slot.type())) {
            fields.put(name,hex((Interpreter.Bytes) value(slot)));
        } else if (slot.atom() != null) {
            fields.put(name, value(slot).toString());
        } else {
            fields.put(name,tagged(value(slot)).toString());
        }
    }

    private String resolve(String term) {
        if (!term.startsWith("v")) return term;
        String value = model.get(term);
        if (value == null) throw new IllegalStateException("Incomplete witness, missing " + term);
        return value;
    }

    private BigInteger number(String term) {
        String value = resolve(term);
        if (value.startsWith("(- ") && value.endsWith(")")) value = "-" + value.substring(3, value.length() - 1);
        try {
            return new BigInteger(value);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Invalid integer witness for " + term, e);
        }
    }

    private boolean bool(String term) {
        return switch (resolve(term)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("Invalid Boolean witness for " + term);
        };
    }

    private Interpreter.Bytes key(String term) {
        BigInteger n = number(term);
        if (n.signum() < 0 || n.bitLength() > 224) throw new IllegalStateException("Witness key out of range");
        return Interpreter.Bytes.hex("%056x".formatted(n));
    }

    // Only cardinality is observable. Sorted distinct keys also witness every satisfiable
    // quorum output check. This allocation limit is never added to a solver query.
    private int remainingItems = 4096;

    private List<Object> list(Symbolic.Value slot, Ty elem) {
        if (!slot.fields().containsKey("length")) return List.of();
        var n = number(slot.field("length").scalar());
        if (n.signum() < 0 || n.compareTo(BigInteger.valueOf(remainingItems)) > 0)
            throw new Symbolic.Unsupported("list replay size limit");
        int count = n.intValueExact();
        remainingItems -= count;
        var items = new ArrayList<Object>(count);
        for (int i = 0; i < count; i++) {
            if (elem.equals(Ty.BOOL)) items.add(false);
            else if (elem.equals(Ty.INT)) items.add(BigInteger.ZERO);
            // Covariant lists may widen Key or Hash to Bytes in either branch.
            else if (Ty.isBytes(elem)) items.add(key(Integer.toString(i)));
            else throw new IllegalStateException("Unexpected list type " + elem);
        }
        return items;
    }

    private Object value(Symbolic.Value slot) {
        if (slot.type() instanceof Ty.EnumT)
            return value(slot.field(number(slot.field("tag").scalar()).toString()));
        if (slot.type() instanceof Ty.ListT l) return list(slot, l.elem());
        if (slot.type() instanceof Ty.OptT) return bool(slot.field("present").scalar())
                ? Interpreter.Opt.some(value(slot.field("payload"))) : Interpreter.Opt.NONE;
        if (slot.type() instanceof Ty.BigMapT) return Interpreter.BigMapV.of(Map.of());
        if (slot.type().equals(Ty.VALUE)) return Interpreter.ValueV.NONE;
        if (slot.type() instanceof Ty.MapT) return Interpreter.MapV.EMPTY;
        if (slot.type() instanceof Ty.Instance) return new Interpreter.InstV(key("0"), Interpreter.Bytes.of(new byte[32]));
        if (slot.type().equals(Ty.CREDENTIAL)) return new Interpreter.CredV(false, key("0"));
        if (slot.type().equals(Ty.ADDRESS)) return new Interpreter.AddrV(new Interpreter.CredV(false, key("0")), Interpreter.Opt.NONE);
        if (slot.type() instanceof Ty.Rec rec)
            return new Interpreter.Rec(rec.name(), slot.fields().values().stream().map(this::value).toList());
        if (slot.type().equals(Ty.BOOL)) return bool(slot.scalar());
        if (slot.type().equals(Ty.INT)) return number(slot.scalar());
        if (slot.type().equals(Ty.KEY) || slot.type().equals(Ty.HASH)) return key(slot.scalar());
        if (slot.type().equals(Ty.BYTES)) return Interpreter.Bytes.of(ByteRank.decode(number(slot.scalar())));
        throw new IllegalStateException("Unexpected witness type " + slot.type());
    }

    private static String hex(Interpreter.Bytes key) {
        return HexFormat.of().formatHex(key.bytes());
    }

    // The lossless, tagged format consumed by js/jsc-interpreter's runCall.
    private static Object tagged(Object value) {
        return switch (value) {
            case null -> null;
            case Boolean b -> b;
            case BigInteger i -> Map.of("int", i.toString());
            case Interpreter.Bytes k -> Map.of("bytes", hex(k));
            case List<?> items -> items.stream().map(Replay::tagged).toList();
            case Interpreter.Opt o -> o.present() ? Map.of("some", tagged(o.value())) : Map.of("none", true);
            case Interpreter.BigMapV b when b.now().isEmpty() -> Map.of("bigmap", List.of());
            case Interpreter.ValueV v when v.entries().isEmpty() -> Map.of("value", List.of());
            case Interpreter.MapV m when m.keys().isEmpty() -> Map.of("map", List.of());
            case Interpreter.InstV i -> Map.of("instance", List.of(hex(i.policy()), hex(i.id())));
            case Interpreter.CredV c -> Map.of(c.script() ? "scriptCred" : "keyCred", hex(c.hash()));
            case Interpreter.AddrV a when !a.stake().present() ->
                    Map.of("address", java.util.Arrays.asList(tagged(a.payment()), null));
            case Interpreter.Rec r -> Map.of("rec", r.type(), "fields", r.fields().stream().map(Replay::tagged).toList());
            default -> throw new IllegalStateException("Unrepresentable replay value");
        };
    }

    private BigInteger context(Symbolic s, String name, BigInteger fallback) {
        var slot = s.inputs.get(name);
        return slot == null ? fallback : number(slot.scalar());
    }

    private List<Interpreter.Payment> payments(Symbolic s) {
        var result = new ArrayList<Interpreter.Payment>();
        for (var payment : s.payouts) {
            if (!bool(payment.active())) continue;
            var amount = number(payment.amount().scalar());
            if (amount.signum() < 0) throw new IllegalStateException("Negative payout in witness");
            if (amount.signum() > 0) result.add(new Interpreter.Payment(key(payment.to().scalar()), amount));
        }
        return result;
    }

    private Map<String, Object> replay(Symbolic s, String sourceSha256, Obligations.Claim claim, boolean expected) {
        String name = s.method.name();
        Interpreter.Rec old = s.old == null ? null : (Interpreter.Rec) value(s.old);
        var args = s.arguments.values().stream().map(this::value).toList();
        var signed = new LinkedHashMap<Interpreter.Bytes, Boolean>();
        s.signatures.forEach((term, flag) -> {
            boolean present = bool(flag);
            Boolean previous = signed.put(key(term), present);
            if (previous != null && previous != present) throw new IllegalStateException("Inconsistent signer witness");
        });
        // Both interpreters require the carrier caller to sign. If no key is
        // positive, extend the finite assignment with one *unobserved* key.
        if (!s.method.usesCtx() && (!signed.isEmpty() || !s.reads.isEmpty()) && !signed.containsValue(true)) {
            int n = 0;
            while (signed.containsKey(key(Integer.toString(n)))) n++;
            signed.put(key(Integer.toString(n)), true);
        }
        var signers = signed.keySet().stream().filter(signed::get).toList();
        var keys = signers.stream().map(Replay::hex).toList();
        var vector = new LinkedHashMap<String, Object>();
        vector.put("method", name);
        vector.put("state", tagged(old));
        vector.put("args", args.stream().map(Replay::tagged).toList());
        // Tx also transports reads and signers on routes without Ctx. Its unused
        // fields are replay placeholders only. They must never become solver inputs.
        Interpreter.Tx tx = null;
        if (s.method.usesCtx() || !s.signatures.isEmpty() || !s.reads.isEmpty()) {
            var caller = s.method.usesCtx() ? key(s.inputs.get("caller").scalar()) : signers.getFirst();
            if (s.method.usesCtx() && !signers.contains(caller)) throw new IllegalStateException("Witness caller did not sign");
            tx = new Interpreter.Tx(caller, context(s, "received", BigInteger.ZERO), context(s, "balance", BigInteger.ZERO),
                    context(s, "validFrom", BigInteger.ZERO), context(s, "validTo", BigInteger.ONE), signers);
            var reads = new LinkedHashMap<String, Object>();
            var taggedReads = new LinkedHashMap<String, Object>();
            s.reads.forEach((field, slot) -> {
                Object snapshot = value(slot);
                reads.put(field, snapshot);
                taggedReads.put(field, tagged(snapshot));
            });
            if (!reads.isEmpty()) tx = tx.withReads(reads);
            var context = new LinkedHashMap<String, Object>(Map.of("caller", hex(caller), "signers", keys, "received", tx.received().toString(),
                    "balance", tx.balance().toString(), "validFrom", tx.validFrom().toString(), "validTo", tx.validTo().toString()));
            if (!reads.isEmpty()) context.put("reads", taggedReads);
            vector.put("tx", context);
        } else {
            vector.put("tx", null);
        }

        var interpreter = new Interpreter(s.program, Interpreter.JDK_HASHES);
        if (s.params != null) {
            var params = (Interpreter.Rec) value(s.params);
            interpreter = interpreter.withParams(params);
            vector.put("params", tagged(params));
        }
        Interpreter.Outcome transition;
        try {
            transition = interpreter.transition(name, old, args, tx);
        } catch (Interpreter.Refused refused) {
            throw new IllegalStateException("Witness transition refused: " + refused.refusal(), refused);
        }
        if (!transition.value().equals(value(s.next))) throw new IllegalStateException("Solver and transition states differ");
        if (!transition.payouts().equals(payments(s))) throw new IllegalStateException("Solver and transition payouts differ");
        if (claim != null) {
            if (claim.action() == null && old != null
                    && !holds(interpreter, claim, s.method, old, old, args, tx, transition))
                throw new IllegalStateException("Replay does not satisfy the induction premise");
            if (holds(interpreter, claim, s.method, (Interpreter.Rec) transition.value(), old, args, tx, transition) != expected)
                throw new IllegalStateException("Replay disagrees with the claimed predicate outcome");
        }
        // A violation can be found before the feasibility pass sees an unrelated, possibly
        // recursive runtime filter. Do not run an unmodeled body just to qualify a witness.
        Object result = tagged(transition.value());
        var payouts = transition.payouts().stream()
                .map(p -> Map.of("to", hex(p.to()), "lovelace", p.lovelace().toString())).toList();
        try {
            var check = new Symbolic(s.program, s.method);
            check.params = s.params;
            for (var inv : s.program.invariants()) {
                if (inv.on() == null) check.invariant(inv, s.next);
            }
        } catch (Symbolic.Unsupported unsupported) {
            return Map.of("vector", vector, "signers", keys, "transition", result, "payouts", payouts,
                    "call", "skipped: " + unsupported.getMessage(), "javascript", "skipped: unsupported output filter");
        }
        String call = "accepted";
        try {
            var full = interpreter.call(name, old, args, tx);
            if (!transition.equals(full)) throw new IllegalStateException("Transition and full call disagree");
        } catch (Interpreter.Refused refused) {
            if (!refused.refusal().startsWith("invariant:"))
                throw new IllegalStateException("Witness violates a call precondition: " + refused.refusal(), refused);
            call = refused.refusal();
        }
        return Map.of("vector", vector, "signers", keys, "transition", result, "payouts", payouts, "call", call,
                "javascript", javascript(s, sourceSha256, vector, Map.of("value", result, "payouts", payouts), call));
    }

    private static boolean holds(Interpreter interpreter, Obligations.Claim claim, Ir.Method method,
                                 Interpreter.Rec subject, Interpreter.Rec old, List<Object> args,
                                 Interpreter.Tx tx, Interpreter.Outcome transition) {
        return claim.invariant() != null ? interpreter.invariantHolds(claim.invariant(), subject)
                : interpreter.proofHolds(claim.proof(), method, subject, old, args, tx, transition);
    }

    // Never discover executables in an arbitrary contract's working directory.
    private static String javascript(Symbolic s, String digest, Map<String, Object> vector, Map<String, Object> outcome,
                                     String call) {
        if (s.program.fileName().endsWith(".java")) return "skipped: Java projection";
        String tool = System.getenv("JOUST_JSC_RUN_VECTORS");
        if (tool == null || tool.isBlank()) return "skipped: JOUST_JSC_RUN_VECTORS unset";
        if (digest == null) return "skipped: no source digest";
        if (!Path.of(tool).isAbsolute()) throw new IllegalStateException("JOUST_JSC_RUN_VECTORS must be absolute");
        try {
            Path dir = Files.createTempDirectory("joust-replay-");
            Path ir = dir.resolve("program.json"), calls = dir.resolve("calls.json"), answers = dir.resolve("answers.json");
            try {
                var json = new ObjectMapper();
                Files.writeString(ir, IrJson.write(s.program, digest));
                var body = new LinkedHashMap<>(vector);
                body.put("transition", true);
                json.writeValue(calls.toFile(), List.of(body, vector));
                Process process = new ProcessBuilder("node", tool, ir.toString(), calls.toString(), answers.toString())
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try {
                    if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IllegalStateException("JS replay timed out");
                    if (process.exitValue() != 0) throw new IllegalStateException("JS replay failed");
                } finally {
                    process.destroyForcibly();
                }
                if (Files.size(answers) > 1 << 20) throw new IllegalStateException("Oversized JS replay answer");
                var actual = json.readTree(answers.toFile());
                var expected = json.valueToTree(Map.of("ok", outcome));
                if (!actual.isArray() || actual.size() != 2 || !actual.get(0).equals(expected)
                        || !(call.equals("accepted") ? actual.get(1).equals(expected)
                        : call.equals(actual.get(1).path("class").asText()) && actual.get(1).has("refused")))
                    throw new IllegalStateException("JS and JVM interpreter results differ");
                return "matched";
            } finally {
                for (Path p : List.of(answers, calls, ir, dir)) Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot replay witness in JS", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted JS replay", e);
        }
    }
}
