package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.core.Program;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * #245 r7 (the coordinator's ruling on the off-ledger bases): the proof, on both builds, that every token name an
 * off-ledger base excludes ({@link LedgerShape#unmintable}) is one its policy cannot mint. The description says what
 * the policy mints; this checks the validators themselves, so a description that misses a mint fails here.
 * <p>For each (contract, excluded name) and every MINT arm of the contract (its Lifecycle constructors), the arm's
 * ledger-shaped base is evaluated twice on both validators:
 * <ul>
 *   <li>the control: the base with a new 2-ADA key output and no mint. Both must accept it, or there is no proof;</li>
 *   <li>the probe: the same transaction minting one more of the name, paid to that output ({@link LedgerShape#minting}).
 *   Both must refuse it.</li>
 * </ul>
 * A ByAction arm leaves the mint to its action: its MINT script checks only the {@code by} input's spend redeemer. On
 * that arm the probe and the control are the spend of {@code by} in the same transaction, where the action's declared
 * mint (each name {@code mintable}) must be the transaction's own-policy mint.
 */
public final class MintProof {
    private MintProof() {
    }

    /** A MINT arm's ledger-shaped base: both builds' programs, contexts and policies. */
    public record Probe(Program julc, Program aiken, PlutusData julcContext, PlutusData aikenContext, byte[] julcPolicy, byte[] aikenPolicy) {
    }

    private static final Pattern NAME = Pattern.compile("holds the own policy's token ([0-9a-f]*),");

    /**
     * The problems of the proof over a leg's off-ledger bases ({@code arm -> why}, the arm named
     * {@code "<Contract> <PURPOSE> #<k>"}), its MINT probes ({@code "<Contract> MINT #<k>" -> Probe}) and its contracts'
     * descriptions. Each probe that holds is passed to {@code print}, with both complete trace lists.
     */
    public static List<String> problems(String leg, Map<String, String> offLedgerBases, Map<String, Probe> probes,
                                        Function<String, JsonNode> descriptions, Consumer<String> print) {
        return problems(leg, "", offLedgerBases, probes, descriptions, print, new ArrayList<>());
    }

    /**
     * The same, gated (the coordinator's ruling): every proof that holds is a pin row in {@code proved}
     * ({@code mint-proof, leg, build, arm, constructor, name}), to be compared with the pins ({@link #pinProblems}).
     */
    public static List<String> problems(String leg, String build, Map<String, String> offLedgerBases, Map<String, Probe> probes,
                                        Function<String, JsonNode> descriptions, Consumer<String> print, java.util.Collection<String> proved) {
        var names = new TreeMap<String, TreeSet<String>>();
        offLedgerBases.forEach((arm, why) -> {
            var m = NAME.matcher(why);
            if (m.find()) names.computeIfAbsent(arm.substring(0, arm.indexOf(' ')), k -> new TreeSet<>()).add(m.group(1));
        });
        var problems = new ArrayList<String>();
        names.forEach((contract, hexes) -> {
            JsonNode d = descriptions.apply(contract);
            int n = LedgerShape.lifecycleArms(d);
            if (n == 0) {
                problems.add(leg + " " + contract + ": no Lifecycle in its description, so no proof of unmintability");
                return;
            }
            JsonNode x = d.path("x-joust");
            JsonNode lifecycle = d.path("definitions").path(x.path("package").asText() + "." + x.path("validator").asText() + ".Lifecycle").path("anyOf");
            for (String hex : hexes) {
                byte[] name = HexFormat.of().parseHex(hex);
                for (int k = 0; k < n; k++) {
                    String arm = contract + " MINT #" + k, title = lifecycle.get(k).path("title").asText();
                    String what = leg + " " + arm + " (" + title + ") minting " + hex;
                    Probe probe = probes.get(arm);
                    if (probe == null) {
                        problems.add(what + ": the arm has no ledger-shaped base, so no proof");
                        continue;
                    }
                    boolean byAction = title.equals("ByAction");
                    PlutusData jp = LedgerShape.paying(probe.julcContext()), ap = LedgerShape.paying(probe.aikenContext());
                    PlutusData jm = LedgerShape.minting(probe.julcContext(), probe.julcPolicy(), name);
                    PlutusData am = LedgerShape.minting(probe.aikenContext(), probe.aikenPolicy(), name);
                    if (byAction) {
                        jp = spendOfBy(jp);
                        ap = spendOfBy(ap);
                        jm = spendOfBy(jm);
                        am = spendOfBy(am);
                        if (jp == null || ap == null || jm == null || am == null) {
                            problems.add(what + ": no spend of the ByAction input in its base, so no proof");
                            continue;
                        }
                    }
                    EvalResult jc = ValidatorTest.evaluate(probe.julc(), jp), ac = ValidatorTest.evaluate(probe.aiken(), ap);
                    if (!jc.isSuccess() || !ac.isSuccess()) {
                        problems.add(what + ": its control (a 2-ADA key output, no mint" + (byAction ? ", the spend of by" : "")
                                + ") is not accepted by both (JuLC " + verdict(jc) + ", Aiken " + verdict(ac) + "), so no proof");
                        continue;
                    }
                    EvalResult j = ValidatorTest.evaluate(probe.julc(), jm), a = ValidatorTest.evaluate(probe.aiken(), am);
                    if (j.isSuccess() || a.isSuccess()) {
                        problems.add(what + ": MINTABLE" + (byAction ? " by its action (the spend of by)" : "") + ": JuLC " + verdict(j)
                                + ", Aiken " + verdict(a));
                    } else {
                        proved.add("mint-proof\t" + leg + "\t" + build + "\t" + arm + "\t" + title + "\t" + hex);
                        print.accept("MINT PROOF " + what + ": the control accepted by both; the mint refused by both"
                                + (byAction ? " (the spend of by)" : "") + " (JuLC traces " + j.traces() + ", Aiken traces " + a.traces() + ")");
                    }
                }
            }
        });
        return problems;
    }

    private static String verdict(EvalResult r) {
        return (r.isSuccess() ? "accepts" : "refuses") + " " + r.traces();
    }

    /** A ByAction mint's context made the spend of its {@code by} input in the same transaction, or null. */
    static PlutusData spendOfBy(PlutusData mintContext) {
        var sc = (ConstrData) mintContext;
        if (!(sc.fields().get(1) instanceof ConstrData r) || r.fields().size() != 1) return null;
        PlutusData by = r.fields().get(0);
        var info = (ConstrData) sc.fields().get(0);
        PlutusData datum = null;
        for (PlutusData in : ((ListData) info.fields().get(0)).items()) {
            var i = (ConstrData) in;
            if (RawArm.same(i.fields().get(0), by)) {
                PlutusData d = RawArm.inline((ConstrData) i.fields().get(1));
                datum = d == null ? new ConstrData(BigInteger.ONE, List.of()) : new ConstrData(BigInteger.ZERO, List.of(d));
            }
        }
        if (datum == null) return null;
        PlutusData redeemer = null;
        for (var e : ((MapData) info.fields().get(9)).entries()) {
            if (e.key() instanceof ConstrData k && k.constructorTag().equals(BigInteger.ONE) && k.fields().size() == 1
                    && RawArm.same(k.fields().get(0), by)) redeemer = e.value();
        }
        if (redeemer == null) return null;
        return new ConstrData(sc.constructorTag(), List.of(info, redeemer, new ConstrData(BigInteger.ONE, List.of(by, datum))));
    }

    /**
     * The proofs of a leg and build against the pins ({@code mint-proof} rows of {@code pins}, a TSV): exactly the pinned
     * rows, so a proof that stops being made (a name no longer excluded, an arm gone) fails as a new one does.
     */
    public static List<String> pinProblems(String pins, String leg, String build, java.util.Collection<String> proved) {
        var pinned = new TreeSet<String>();
        for (String line : pins.split("\n")) {
            if (line.startsWith("mint-proof\t" + leg + "\t" + build + "\t")) pinned.add(line);
        }
        var actual = new TreeSet<>(proved);
        var out = new ArrayList<String>();
        for (String r : actual) if (!pinned.contains(r)) out.add("a mint proof not pinned: " + r.replace('\t', ' '));
        for (String r : pinned) if (!actual.contains(r)) out.add("a pinned mint proof not made: " + r.replace('\t', ' '));
        return out;
    }
}
