package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * ADR-0026 D10 rule 8's coverage gate (#234 final pass D44): the arms a contract has, read from its description
 * ({@code META-INF/joust/<package>.<Contract>.json}) and not from what a run evaluated, and the raw edits each arm and each
 * arm kind received. Every expected arm must have edits, no edited arm may be unknown to the inventory, and every list
 * rule 8 names must have edits under every arm kind the inventory holds.
 *
 * <p>An arm is {@code <purpose> #<redeemer constructor index>}: {@code MINT #i} for the lifecycle redeemer (CreateInstance
 * for each creation; BurnInstance when the contract has a destroy; ByAction when an action mints), {@code SPEND #i} for
 * each action and destroy.
 */
public final class RawCoverage {

    /** The lists and maps rule 8 must cover (ADR-0026 D10 rule 8, r6). */
    public static final List<String> REQUIRED = List.of("inputs", "reference inputs", "outputs", "signatories", "mint", "withdrawals",
            "certificates", "redeemers", "votes", "proposal procedures", "datums");

    private final Map<String, Set<String>> expected = new TreeMap<>();   // contract -> arms
    private final Map<String, int[]> arms = new ConcurrentHashMap<>();    // "<contract> <arm>" -> edits
    private final Map<String, int[]> kinds = new ConcurrentHashMap<>();   // "<kind>\t<list>" -> edits

    private final Map<String, String> excluded = new TreeMap<>();   // "<contract> <arm>" -> why no accepted context can exist

    /** Registers {@code contract}'s arms from its description (independently of any evaluation). */
    public synchronized void inventory(String contract, String descriptionJson) {
        expected.put(contract, expectedArms(descriptionJson));
    }

    /**
     * #253 r5 C197, V616: registers {@code contract}'s arms for rule 8 over M3 ({@link #allArms}): every redeemer
     * constructor of the description, the purpose handlers' included.
     */
    public synchronized void inventoryAll(String contract, String descriptionJson) {
        expected.put(contract, allArms(descriptionJson));
        purposes.put(contract, purposeHandlers(descriptionJson));
    }

    private final Map<String, Map<String, List<String>>> purposes = new TreeMap<>();   // contract -> purpose -> handler arms ("#i", or "#i unit")

    /** The purpose handlers of a description by the leg's purpose word: each handler's arm, marked when its redeemer is Unit. */
    static Map<String, List<String>> purposeHandlers(String descriptionJson) {
        JsonNode d;
        try {
            d = new ObjectMapper().readTree(descriptionJson);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var out = new TreeMap<String, List<String>>();
        for (JsonNode p : d.get("x-joust").path("purposes")) {
            String a = arm(p.get("redeemer"));
            boolean unit = "Unit".equals(p.get("redeemer").path("constructor").asText());
            out.computeIfAbsent(a.split(" ")[0], k -> new ArrayList<>()).add(a + (unit ? " unit" : ""));
        }
        return out;
    }

    /**
     * #253 r7 C335: the arm ({@code "<PURPOSE> #i"}) an observed arm of {@code purpose} whose redeemer is no constructor
     * stands for: the description's one handler of that purpose, its redeemer Unit; else null (as {@link #problems} reads it).
     */
    public static String unitHandler(String descriptionJson, String purpose) {
        List<String> hs = purposeHandlers(descriptionJson).getOrDefault(purpose, List.of());
        return hs.size() == 1 && hs.get(0).endsWith(" unit") ? hs.get(0).substring(0, hs.get(0).length() - " unit".length()) : null;
    }

    /**
     * #253 r5 (the coordinator's ruling): the edited arms, an arm whose redeemer is no constructor ({@code "<contract>
     * <PURPOSE> ?"}) counted as the purpose's handler when the description has exactly one handler for that purpose, its
     * redeemer Unit (never decoded); else it stays as observed, and {@code problems} names it.
     */
    private Map<String, int[]> effective(List<String> problems) {
        var out = new TreeMap<String, int[]>();
        for (var e : arms.entrySet()) {
            String a = e.getKey();
            String[] w = a.split(" ");
            String key = a;
            if (w.length == 3 && w[2].equals("?") && purposes.containsKey(w[0])) {
                List<String> hs = purposes.get(w[0]).getOrDefault(w[1], List.of());
                if (hs.size() == 1 && hs.get(0).endsWith(" unit")) {
                    key = w[0] + " " + hs.get(0).substring(0, hs.get(0).length() - " unit".length());
                } else if (problems != null) {
                    problems.add("rule 8: an edited purpose arm whose redeemer is no constructor (" + a + ") matches " + hs.size()
                            + " handler(s) of " + w[1] + ", not exactly one with a Unit redeemer: " + hs);
                }
            }
            int[] n = out.computeIfAbsent(key, k -> new int[1]);
            n[0] += e.getValue()[0];
        }
        return out;
    }

    /**
     * #253 r5 C197: an arm of the inventory no accepted context can exist for, with why (a pinned, reasoned exclusion).
     * {@link #problems} requires it in the inventory and without edits (an edited exclusion is stale), and requires every
     * other arm edited.
     */
    public synchronized void exclude(String arm, String why) {
        excluded.put(arm, why);
    }

    /** The pinned exclusions, {@code "<contract> <arm>"} to why. */
    public synchronized Map<String, String> excluded() {
        return Map.copyOf(excluded);
    }

    /**
     * #253 r5 C197, V616: every arm a contract's description names, read independently of any run: each creation's and
     * action's redeemer, each purpose handler's ({@code x-joust.purposes}: WITHDRAW, CERTIFY for publish, VOTE, PROPOSE),
     * and every constructor of the contract's {@code Lifecycle} (MINT) and {@code Calls} (SPEND) redeemers: the intents'
     * CreateIntent, Batch, InBatch and CancelIntent, keyed links and removals, BurnInstance and ByAction included.
     */
    public static Set<String> allArms(String descriptionJson) {
        JsonNode d;
        try {
            d = new ObjectMapper().readTree(descriptionJson);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JsonNode x = d.get("x-joust");
        var out = new TreeSet<String>();
        for (JsonNode c : x.path("creations")) out.add(arm(c.get("redeemer")));
        for (JsonNode a : x.path("actions")) out.add(arm(a.get("redeemer")));
        for (JsonNode p : x.path("purposes")) out.add(arm(p.get("redeemer")));
        String validator = x.get("validator").asText();
        if (x.hasNonNull("package") && !validator.contains(".")) validator = x.get("package").asText() + "." + validator;
        JsonNode life = d.get("definitions").get(validator + ".Lifecycle");
        if (life == null) throw new IllegalArgumentException("no Lifecycle definition for " + validator);
        for (JsonNode k : life.get("anyOf")) out.add("MINT #" + k.get("index").asInt());
        JsonNode calls = d.get("definitions").get(validator + ".Calls");
        if (calls != null) for (JsonNode k : calls.get("anyOf")) out.add("SPEND #" + k.get("index").asInt());
        return out;
    }

    /** The arms of a contract's description: {@code MINT #i} and {@code SPEND #i}. */
    public static Set<String> expectedArms(String descriptionJson) {
        JsonNode d;
        try {
            d = new ObjectMapper().readTree(descriptionJson);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        JsonNode x = d.get("x-joust");
        var out = new TreeSet<String>();
        boolean destroys = false, mints = false;
        for (JsonNode c : x.get("creations")) out.add(arm(c.get("redeemer")));
        for (JsonNode a : x.get("actions")) {
            out.add(arm(a.get("redeemer")));
            // An owned object's destroy burns its token through the instance policy's BurnInstance too (#262 C308).
            destroys |= "destroy".equals(a.get("kind").asText()) || "ownedDestroy".equals(a.get("kind").asText());
            JsonNode r = a.get("returns");
            mints |= r != null && r.path("mint").asBoolean(false);
        }
        // The purpose handlers (ADR-0010; #262 C308): one arm per purpose, labelled as the harness labels its evaluations
        // (its redeemer is the handler's own, not a constructor of the contract's).
        if (x.has("purposes")) {
            for (JsonNode p : x.get("purposes")) {
                String purpose = p.get("purpose").asText();
                out.add(switch (purpose) {
                    case "certify" -> "CERTIFY ?";
                    case "vote" -> "VOTE ?";
                    case "propose" -> "PROPOSE ?";
                    case "withdraw" -> "WITHDRAW ?";
                    default -> throw new IllegalArgumentException("a purpose handler of an unknown purpose: " + purpose);
                });
            }
        }
        // The lifecycle constructors other than the creations, at the index the description gives them.
        String validator = x.get("validator").asText();
        if (x.hasNonNull("package") && !validator.contains(".")) validator = x.get("package").asText() + "." + validator;
        JsonNode life = d.get("definitions").get(validator + ".Lifecycle");
        if (life == null) throw new IllegalArgumentException("no Lifecycle definition for " + validator);
        for (JsonNode k : life.get("anyOf")) {
            String t = k.get("title").asText();
            if (t.equals("BurnInstance") && destroys || t.equals("ByAction") && mints) out.add("MINT #" + k.get("index").asInt());
        }
        return out;
    }

    private static String arm(JsonNode redeemer) {
        String p = redeemer.get("purpose").asText();
        // The leg names an arm by its script info's purpose: a publish handler's is CERTIFY (#253 r5 C197).
        return (p.equals("publish") ? "CERTIFY" : p.toUpperCase(java.util.Locale.ROOT)) + " #" + redeemer.get("index").asInt();
    }

    /** One edit of {@code arm} ({@code "<contract> <PURPOSE> #<i>"}) on {@code list}. */
    public void edit(String arm, String list) {
        arms.computeIfAbsent(arm, k -> new int[1]);
        int[] a = arms.get(arm), k = kinds.computeIfAbsent(arm.split(" ")[1] + "\t" + list, x -> new int[1]);
        synchronized (a) {
            a[0]++;
        }
        synchronized (k) {
            k[0]++;
        }
    }

    public synchronized int expectedArms() {
        return expected.values().stream().mapToInt(Set::size).sum() - excluded.size();
    }

    public synchronized int contracts() {
        return expected.size();
    }

    /** The gate's problems: an expected arm without edits, an edited arm the inventory lacks, a list without edits per kind. */
    public synchronized List<String> problems() {
        var problems = new ArrayList<String>();
        if (expected.isEmpty()) problems.add("rule 8: no contract in the arm inventory");
        var known = new TreeSet<String>();
        expected.forEach((c, as) -> as.forEach(a -> known.add(c + " " + a)));
        var arms = effective(problems);
        for (String a : known) if (!arms.containsKey(a) && !excluded.containsKey(a)) problems.add("rule 8: no edited context for the arm " + a);
        for (var e : excluded.entrySet()) {
            if (!known.contains(e.getKey())) problems.add("rule 8: an excluded arm not in the inventory: " + e.getKey());
            else if (arms.containsKey(e.getKey())) problems.add("rule 8: an excluded arm was edited (a stale exclusion): " + e.getKey() + " (" + e.getValue() + ")");
        }
        for (String a : new TreeSet<>(arms.keySet())) if (!known.contains(a)) problems.add("rule 8: an edited arm not in the inventory: " + a);
        var armKinds = new TreeSet<String>();
        known.forEach(a -> armKinds.add(a.split(" ")[1]));
        for (String k : armKinds) {
            for (String l : REQUIRED) {
                int[] n = kinds.get(k + "\t" + l);
                if (n == null || n[0] == 0) problems.add("rule 8: no edited context for " + l + " under arm kind " + k);
            }
        }
        return problems;
    }

    // #245 r2 C97, r4 C120: the nested redeemer lists rule 8 edits (RawContexts' "redeemer values"), by the list the
    // evaluated arm reads: a governor's approvals; the output registry's send claims and deposit claims the own input makes
    // (outgoing, matched by the claim's by); its deposit claims into the continuing output (incoming, matched by the output).
    private final int[] approvals = new int[2], sends = new int[2], depositsOut = new int[2], depositsIn = new int[2];   // {edits, after the match}

    /**
     * One "redeemer values" edit of a nested list the evaluated arm reads: {@code approvals}, {@code sends},
     * {@code deposits out} or {@code deposits in}; {@code malformedAfter}: a malformed element inserted after the element the
     * arm matches.
     */
    public synchronized void nested(String category, boolean malformedAfter) {
        int[] n = switch (category) {
            case "approvals" -> approvals;
            case "sends" -> sends;
            case "deposits out" -> depositsOut;
            case "deposits in" -> depositsIn;
            default -> throw new IllegalArgumentException("no nested category " + category);
        };
        n[0]++;
        if (malformedAfter) n[1]++;
    }

    /**
     * The nested-list gate (where it applies: the M2 contracts' four-way leg, whose arms take approvals, make claims and
     * receive deposits): approval edits, outgoing claim edits (sends and deposits made), incoming deposit edits, and
     * malformed elements after the match of each, counted separately (#245 r4 C120: incoming apart from outgoing).
     */
    public synchronized List<String> nestedProblems() {
        var problems = new ArrayList<String>();
        if (approvals[0] == 0) problems.add("rule 8: no edited element of an Approvals redeemer's list");
        if (approvals[1] == 0) problems.add("rule 8: no malformed element after the first of an Approvals redeemer's list");
        if (sends[0] + depositsOut[0] == 0) problems.add("rule 8: no edited element of an output registry's outgoing claim lists");
        if (sends[1] + depositsOut[1] == 0) problems.add("rule 8: no malformed element after the match of an output registry's outgoing claim list");
        if (depositsIn[0] == 0) problems.add("rule 8: no edited element of an incoming deposit list (a receiving call's)");
        if (depositsIn[1] == 0) problems.add("rule 8: no malformed element after the match of an incoming deposit list");
        return problems;
    }

    /** The nested-list line: {@code <prefix> raw nested: approvals A edits (M malformed after the match), sends ...}. */
    public synchronized String nestedReport(String prefix) {
        return prefix + " raw nested: approvals " + approvals[0] + " edits (" + approvals[1] + " malformed after the match), sends "
                + sends[0] + " (" + sends[1] + "), deposits out " + depositsOut[0] + " (" + depositsOut[1] + "), deposits in "
                + depositsIn[0] + " (" + depositsIn[1] + ")";
    }

    /** The report lines ({@code prefix}, e.g. {@code [aiken parity]}): the coverage line, then edits per arm kind and list. */
    public synchronized void report(String prefix, Consumer<String> out) {
        var known = new TreeSet<String>();
        expected.forEach((c, as) -> as.forEach(a -> known.add(c + " " + a)));
        var arms = effective(null);
        long covered = known.stream().filter(arms::containsKey).count();
        long excl = known.stream().filter(excluded::containsKey).count();
        out.accept(prefix + " raw coverage: " + known.size() + " expected arms of " + expected.size() + " contracts (from their descriptions), "
                + covered + " covered, " + excl + " excluded, " + (known.size() - covered - excl) + " missing");
        excluded.forEach((a, why) -> out.accept(prefix + "   raw arm excluded: " + a + ": " + why));
        known.stream().filter(a -> !arms.containsKey(a) && !excluded.containsKey(a)).forEach(a -> out.accept(prefix + "   raw arm MISSING: " + a));
        arms.forEach((a, n) -> out.accept(prefix + "   raw arm " + a + ": " + n[0] + " edits"));
        new TreeMap<>(kinds).forEach((k, n) -> {
            String[] kl = k.split("\t");
            out.accept(prefix + "   raw arm kind " + kl[0] + " list " + kl[1] + ": " + n[0] + " edits");
        });
    }
}
