package org.julclang.state.processor;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The evidence the coordinator asked for (review R2 on #243): the generated transitions, with no entry decode of the
 * state, exported from the processor's own Aiken project, so that a script context can carry the continuing output the
 * Aiken transition computes for an ill-typed state. With that output, nothing but the composed validator's own checks
 * (its typed {@code expect}s of the datums first) can refuse the transaction. Then each vector is evaluated by both
 * composed validators, JuLC's and Aiken's, and their verdicts are compared.
 */
final class AikenStateEvidence {
    private AikenStateEvidence() {}

    static final JulcVm VM = JulcVm.create();
    static int DEBUG = 0;

    /** The processor's Aiken project (the directory with aiken.toml under {@code work}). */
    static Path project(Path work) throws Exception {
        try (var s = Files.walk(work, 2)) {
            return s.filter(p -> Files.exists(p.resolve("aiken.toml"))).findFirst().orElseThrow();
        }
    }

    /** A transition's Aiken signature: its parameter types (each a record, Int or ByteArray), in order. */
    record Signature(String module, String name, List<String> types) {}

    /** The public transitions of {@code module} (for example t/m3raw/p/transitions) in the project. */
    static Map<String, Signature> transitions(Path project, String module) throws Exception {
        String src = Files.readString(project.resolve("lib").resolve(module + ".ak"));
        var out = new LinkedHashMap<String, Signature>();
        var m = Pattern.compile("pub fn (\\w+)\\(([^)]*)\\)").matcher(src);
        while (m.find()) {
            var types = new ArrayList<String>();
            if (!m.group(2).isBlank()) for (String p : m.group(2).split(",")) types.add(p.substring(p.indexOf(':') + 1).strip());
            out.put(m.group(1), new Signature(module, m.group(1), types));
        }
        return out;
    }

    /** The probes: one per transition, its result as Data; exported and decoded, by transition name. */
    static Map<String, Program> probes(Path aiken, Path project, String module, String typesModule, Map<String, Signature> sigs) throws Exception {
        // The contract's types through an alias (ty.State), the Ctx imported only when a probe takes one (an unused import warns).
        String types = Files.readString(project.resolve("lib").resolve(typesModule + ".ak"));
        var own = new java.util.HashSet<String>();
        var tm = Pattern.compile("pub type (\\w+)").matcher(types);
        while (tm.find()) own.add(tm.group(1));
        // Only transitions whose parameters the probes can name (the contract's types, Ctx, Int, ByteArray); an init over an
        // Address, say, is not probed (the evidence runs actions and destroys).
        var known = new java.util.HashSet<>(own);
        known.addAll(List.of("Ctx", "Int", "ByteArray"));
        sigs = new LinkedHashMap<>(sigs);
        sigs.values().removeIf(s -> !known.containsAll(s.types()));
        boolean ctx = sigs.values().stream().anyMatch(s -> s.types().contains("Ctx"));
        boolean tyUsed = sigs.values().stream().anyMatch(s -> s.types().stream().anyMatch(own::contains));
        var src = new StringBuilder((ctx ? "use joust/context.{Ctx}\n" : "") + "use " + module + " as tr\n"
                + (tyUsed ? "use " + typesModule + " as ty\n" : "") + "\n");
        for (var s : sigs.values()) {
            var params = new ArrayList<String>();
            var args = new ArrayList<String>();
            for (int k = 0; k < s.types().size(); k++) {
                String t = s.types().get(k);
                params.add("a" + k + ": " + (own.contains(t) ? "ty." + t : t));
                args.add("a" + k);
            }
            src.append("pub fn ev_").append(s.name()).append("(").append(String.join(", ", params)).append(") -> Data {\n  let r = tr.")
                    .append(s.name()).append("(").append(String.join(", ", args)).append(")\n  let d: Data = r\n  d\n}\n\n");
        }
        Files.writeString(project.resolve("lib/evprobes.ak"), src.toString());
        var out = new TreeMap<String, Program>();
        for (var s : sigs.values()) {
            String json = run(aiken, project, "export", "--module", "evprobes", "--name", "ev_" + s.name(), "-t", "silent");
            var cm = Pattern.compile("\"compiledCode\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(json);
            if (!cm.find()) throw new AssertionError("no compiledCode for " + s.name() + ": " + json);
            out.put(s.name(), decode(cm.group(1)));
        }
        return out;
    }

    static Program decode(String hex) {
        byte[] cbor = HexFormat.of().parseHex(hex);
        int b0 = cbor[0] & 0xFF;
        int head = b0 >= 0x40 && b0 <= 0x57 ? 1 : switch (b0) {
            case 0x58 -> 2;
            case 0x59 -> 3;
            case 0x5A -> 5;
            default -> throw new IllegalStateException("not a CBOR byte string: " + hex.substring(0, 8));
        };
        byte[] flat = new byte[cbor.length - head];
        System.arraycopy(cbor, head, flat, 0, flat.length);
        return UplcFlatDecoder.decodeProgram(flat);
    }

    /**
     * The Aiken transition {@code name} on {@code args} (Data for a record, a BigInteger for an Int, byte[] for a
     * ByteArray): its result as Data, or null when it refuses.
     */
    static PlutusData call(Map<String, Program> probes, String name, Object... args) {
        Term t = probes.get(name).term();
        for (Object a : args) {
            Constant c = switch (a) {
                case PlutusData d -> Constant.data(d);
                // An exported function takes every argument as Data (aiken export wraps them).
                case BigInteger i -> Constant.data(PlutusData.integer(i));
                case byte[] b -> Constant.data(PlutusData.bytes(b));
                default -> throw new IllegalArgumentException(String.valueOf(a));
            };
            t = Term.apply(t, Term.const_(c));
        }
        var r = VM.evaluate(Program.plutusV3(t));
        if (DEBUG-- > 0) System.out.println("[ev] " + name + " " + java.util.Arrays.toString(args) + " -> " + r);
        if (!(r instanceof EvalResult.Success ok)) return null;
        return ((Constant.DataConst) ((Term.Const) ok.resultTerm()).value()).value();
    }

    static String run(Path aiken, Path dir, String... args) throws Exception {
        var cmd = new ArrayList<String>();
        cmd.add(aiken.toString());
        cmd.addAll(List.of(args));
        var pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(false);
        pb.environment().put("NO_COLOR", "1");
        Process p = pb.start();
        byte[] out = p.getInputStream().readAllBytes();
        byte[] err = p.getErrorStream().readAllBytes();
        if (!p.waitFor(300, TimeUnit.SECONDS) || p.exitValue() != 0) {
            // The compiler prints its diagnostics only to a terminal.
            var tty = new ArrayList<String>(List.of("script", "-q", "/dev/null"));
            tty.addAll(cmd);
            var pt = new ProcessBuilder(tty).directory(dir.toFile()).redirectErrorStream(true);
            pt.environment().put("NO_COLOR", "1");
            Process q = pt.start();
            q.getOutputStream().close();
            String diag = new String(q.getInputStream().readAllBytes());
            q.waitFor(300, TimeUnit.SECONDS);
            throw new AssertionError("aiken " + String.join(" ", args) + " failed: " + new String(err) + "\n" + diag);
        }
        return new String(out);
    }

    // ------------------------------------------------------------------ the vectors

    static PlutusData c(int tag, PlutusData... fs) {
        return PlutusData.constr(tag, fs);
    }

    static PlutusData with(PlutusData x, int at, PlutusData v) {
        var cd = (PlutusData.ConstrData) x;
        var fs = new ArrayList<>(cd.fields());
        fs.set(at, v);
        return new PlutusData.ConstrData(cd.tag(), fs);
    }

    /**
     * {@code d}'s ill-typed variants, those of JscV2AikenM3RawDataTest (the 195 vectors' generator): each field of the
     * other kind, a constructor or a list; a constructor field's tag out of range, a field more, its first field of
     * another kind; a list's last or first item of another kind; an extra field, tag 1, a field missing, no constructor.
     */
    static Map<String, PlutusData> illTyped(PlutusData d) {
        var out = new LinkedHashMap<String, PlutusData>();
        var fs = ((PlutusData.ConstrData) d).fields();
        PlutusData one = PlutusData.bytes(new byte[]{1});
        for (int k = 0; k < fs.size(); k++) {
            PlutusData other = fs.get(k) instanceof PlutusData.IntData ? one : PlutusData.integer(1);
            out.put("field " + k + " of the other kind", with(d, k, other));
            out.put("field " + k + " a constructor", with(d, k, c(0)));
            out.put("field " + k + " a list", with(d, k, PlutusData.list()));
            if (fs.get(k) instanceof PlutusData.ConstrData inner) {
                out.put("field " + k + " of tag " + (inner.tag() + 2), with(d, k, new PlutusData.ConstrData(inner.tag() + 2, inner.fields())));
                var more = new ArrayList<>(inner.fields());
                more.add(PlutusData.integer(9));
                out.put("field " + k + " with a field more", with(d, k, new PlutusData.ConstrData(inner.tag(), more)));
                if (!inner.fields().isEmpty()) out.put("field " + k + "'s field of another kind", with(d, k, with(inner, 0, one)));
            }
            if (fs.get(k) instanceof PlutusData.ListData l && !l.items().isEmpty()) {
                var items = new ArrayList<>(l.items());
                items.add(one);
                out.put("field " + k + " with a last item of another kind", with(d, k, new PlutusData.ListData(items)));
                items = new ArrayList<>(l.items());
                items.set(0, c(0));
                out.put("field " + k + " with a first item of another kind", with(d, k, new PlutusData.ListData(items)));
            }
        }
        var more = new ArrayList<>(fs);
        more.add(PlutusData.integer(9));
        out.put("an extra field", new PlutusData.ConstrData(0, more));
        out.put("tag 1", new PlutusData.ConstrData(1, fs));
        out.put("a field missing", new PlutusData.ConstrData(0, fs.subList(0, fs.size() - 1)));
        out.put("not a constructor", PlutusData.integer(0));
        return out;
    }

    /** One position's tally. */
    static final class Tally {
        int vectors, bothRefuse, aikenRefusesOnly, bothAccept, aikenAcceptsOnly, transitionAccepts, refusedAtEntry;
        final List<String> divergences = new ArrayList<>();

        String row(String position) {
            return String.format("| %s | %d | %d | %d | %d | %d | %d | %d |", position, vectors, transitionAccepts, refusedAtEntry, bothRefuse,
                    aikenRefusesOnly, bothAccept, aikenAcceptsOnly);
        }
    }

    static final String HEADER = "| Position | Vectors | Aiken transition alone accepts | of which Aiken's validator refuses | Both validators refuse | Aiken refuses, JuLC accepts"
            + " | Both accept | Aiken accepts, JuLC refuses |\n|---|---|---|---|---|---|---|---|";
}
