package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Whether a context is one the ledger could hold, for ADR-0026 D10 rule 8's bases (the legs' one place for it):
 * <ul>
 *   <li>{@link #quantities}: every input's and output's quantity is non-negative (#234 V208: a harness-only vector's burn
 *   is no base);</li>
 *   <li>{@link #unmintable} (#245 r7): no input, reference input or output holds a token of the contract's own policy that
 *   the policy cannot mint, by the contract's description: its instance token (32 bytes), and where the contract has them
 *   its owned objects ({@code 0x4F}), intents ({@code 0x49}) and keyed objects ({@code 0x4B}) (29 bytes each), and its
 *   fungible tokens (a Lifecycle that mints by action: any name {@code ValueAdapter.mintable} admits, 0x4B included).</li>
 *   <li>{@link #scriptInfo} (#253 r6, the processor gate's): the script info is at the ledger's arity, and a spend's datum
 *   argument is the spent input's datum.</li>
 * </ul>
 * A base that fails {@link #unmintable} keeps every edit's verdict comparison (an Aiken-only acceptance is an I2 problem);
 * its Aiken-only refusals are counted and pinned, never admitted, and its traces are not compared (the legs' rule).
 */
public final class LedgerShape {
    private LedgerShape() {
    }

    /**
     * #245 r7 (the coordinator's ruling, option a): the attack the calling thread is evaluating, or null. A test sets it
     * around a hostile transaction ({@link #underAttack}) so that an off-ledger base it yields is attributed in its pin row.
     */
    public static final ThreadLocal<String> ATTACK = new ThreadLocal<>();

    /** {@code run} with {@link #ATTACK} set to {@code name}, restored after it. */
    public static <T> T underAttack(String name, java.util.function.Supplier<T> run) {
        String before = ATTACK.get();
        ATTACK.set(name);
        try {
            return run.get();
        } finally {
            ATTACK.set(before);
        }
    }

    /**
     * {@link #unmintable}, attributed to the attack being evaluated: {@code otherKind} (the instance token renamed to an
     * object token, 0x4F, which a contract with no owned type cannot mint) as "attack otherKind on a contract with no owned
     * type: ..."; another attack as "attack NAME: ..." (#245 r8: FourWay's ledger-impossible vectors as
     * "attack ledgerImpossible (VECTOR): ...").
     */
    public static String offLedger(JsonNode description, PlutusData context) {
        // #253 r8 (ADR-0026 r36/r37 D10 rule 8, F61): the closed list, decided on every evaluated context: (b) and (c), the
        // script info's arity and a spend's datum argument (scriptInfo), then (a), an unmintable own-policy name.
        String off = scriptInfo(context);
        if (off == null) off = unmintable(description, context);
        String attack = ATTACK.get();
        if (off == null || attack == null) return off;
        return "attack " + attack + (attack.equals("otherKind") ? " on a contract with no owned type" : "") + ": " + off;
    }

    /** Whether every quantity of every input's and output's value in {@code context} is non-negative (as the ledger requires). */
    public static boolean quantities(PlutusData context) {
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        var outs = new ArrayList<PlutusData>();
        for (PlutusData in : ((ListData) info.fields().get(0)).items()) outs.add(((ConstrData) in).fields().get(1));
        outs.addAll(((ListData) info.fields().get(2)).items());
        for (PlutusData o : outs) {
            var value = (MapData) ((ConstrData) o).fields().get(1);
            for (var policy : value.entries()) {
                for (var q : ((MapData) policy.value()).entries()) {
                    if (((IntData) q.value()).value().signum() < 0) return false;
                }
            }
        }
        return true;
    }

    /** What a contract's own policy can mint, from its description (null: unknown, so nothing is judged unmintable). */
    public record Mintable(boolean owned, boolean intents, boolean keyed, boolean fungible) {
        public static Mintable of(JsonNode description) {
            if (description == null || !description.path("x-joust").isObject()) return null;
            JsonNode x = description.path("x-joust");
            String validator = x.path("package").asText() + "." + x.path("validator").asText();
            boolean fungible = false;
            for (var k : description.path("definitions").path(validator + ".Lifecycle").path("anyOf")) {
                if (k.path("title").asText().equals("ByAction")) fungible = true;
            }
            return new Mintable(nonEmpty(x.path("owned")), x.path("intents").isObject() && !x.path("intents").isEmpty(),
                    nonEmpty(x.path("keyed")), fungible);
        }

        private static boolean nonEmpty(JsonNode n) {
            return (n.isArray() || n.isObject()) && !n.isEmpty();
        }

        /** Whether the policy can mint a token named {@code b} ({@link TokenNames#mintable}, the one place for it). */
        public boolean mints(byte[] b) {
            return TokenNames.mintable(b, this);
        }

        /** A contract that mints its instance token alone (no owned, intent, keyed or fungible kind). */
        public static final Mintable NONE = new Mintable(false, false, false, false);

        /** A fungible kind (a Lifecycle that mints by action) or none, without an owned, intent or keyed type. */
        public static Mintable fungibleOnly(boolean fungible) {
            return new Mintable(false, false, false, fungible);
        }
    }

    /**
     * The context's own policy: a spend's, the spent input's script hash ({@link RawArm#spentAt}); a mint's, its policy;
     * null for any other purpose (no own policy is judged).
     */
    public static byte[] ownPolicy(PlutusData context) {
        if (!(context instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(2) instanceof ConstrData si)) return null;
        if (si.constructorTag().signum() == 0) return si.fields().size() == 1 && si.fields().get(0) instanceof BytesData p ? p.value() : null;
        if (!si.constructorTag().equals(BigInteger.ONE)) return null;
        int at = RawArm.spentAt(context);
        if (at < 0) return null;
        var info = (ConstrData) sc.fields().get(0);
        // #253 r7 (2c): a malformed input (no resolved output) holds no own policy; never a crash.
        return ((ListData) info.fields().get(0)).items().get(at) instanceof ConstrData in && in.fields().size() >= 2
                && in.fields().get(1) instanceof ConstrData o && o.fields().size() == 4 ? RawArm.scriptHash(o) : null;
    }

    /**
     * #245 r7: why {@code context} is no base the ledger could hold (the first token of its own policy, at an input, a
     * reference input or an output, that the policy cannot mint, by {@code description}), or null. #245 r8 C234: every such
     * name is {@link #unmintableNames}; the reason names the first, and how many more there are.
     */
    public static String unmintable(JsonNode description, PlutusData context) {
        var all = excluded(description, context);
        if (all.isEmpty()) return null;
        String[] first = all.get(0);
        long more = all.stream().map(x -> x[2]).distinct().count() - 1;
        return first[0] + " holds the own policy's token " + first[2] + ", which the policy cannot mint (" + Mintable.of(description) + ")"
                + (more > 0 ? "; and " + more + " more such name" + (more > 1 ? "s" : "") : "");
    }

    /**
     * #245 r8 C234: every distinct own-policy token name (hex) of {@code context} that the policy cannot mint, by
     * {@code description}, in the order first held (inputs, reference inputs, outputs); empty when none or unknown.
     */
    public static List<String> unmintableNames(JsonNode description, PlutusData context) {
        var out = new java.util.LinkedHashSet<String>();
        for (String[] x : excluded(description, context)) out.add(x[2]);
        return List.copyOf(out);
    }

    /** Each own-policy token of {@code context} the policy cannot mint: {where, list, hex name}. */
    private static List<String[]> excluded(JsonNode description, PlutusData context) {
        var out = new ArrayList<String[]>();
        Mintable m = Mintable.of(description);
        byte[] own = ownPolicy(context);
        if (m == null || own == null) return out;
        // #253 r8: decided on every evaluated context, an edited one included: a tx info or list that is no such data holds
        // no token to judge (never a crash).
        if (!(((ConstrData) context).fields().get(0) instanceof ConstrData info)) return out;
        String[] lists = {"inputs", "reference inputs", "outputs"};
        for (int l = 0; l < lists.length; l++) {
            if (info.fields().size() <= l || !(info.fields().get(l) instanceof ListData list)) continue;
            List<PlutusData> xs = list.items();
            for (int i = 0; i < xs.size(); i++) {
                // #253 r7 (2c, the coordinator's approval): a malformed entry (an input or reference input that is no
                // TxInInfo of two fields, as a one-field TxInInfo) holds no token to judge: skipped, never a crash.
                PlutusData o = l == 2 ? xs.get(i) : xs.get(i) instanceof ConstrData in && in.fields().size() >= 2 ? in.fields().get(1) : null;
                if (!(o instanceof ConstrData t) || t.fields().size() != 4 || !(t.fields().get(1) instanceof MapData value)) continue;
                for (var p : value.entries()) {
                    if (!(p.key() instanceof BytesData k) || !Arrays.equals(k.value(), own) || !(p.value() instanceof MapData ts)) continue;
                    for (var e : ts.entries()) {
                        if (e.key() instanceof BytesData n && !m.mints(n.value())) {
                            out.add(new String[]{lists[l] + " " + i, lists[l], java.util.HexFormat.of().formatHex(n.value())});
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * #245 r8 C236: the slot a mutation run's rule-8 base takes on {@code arm}: a ledger-shaped context the arm's own
     * ({@code arm}), an off-ledger one ({@code off}: why) a slot of its own, so an off-ledger context arriving first never
     * takes the ledger base's place, whatever the order.
     */
    public static String mutationSlot(String arm, String off) {
        return off == null ? arm : arm + " (off-ledger)";
    }

    /** The ledger's script info arities by constructor: Minting 1, Spending 2, Rewarding 1, Certifying 2, Voting 1, Proposing 2. */
    private static final int[] SCRIPT_INFO_ARITY = {1, 2, 1, 2, 1, 2};

    /**
     * #253 r6 (the coordinator's ruling, the processor gate's predicate): why {@code ctx} is no ledger-shaped base, or null:
     * its script info is not at the ledger's arity (a known constructor), or a spend's datum argument is not the spent
     * input's (the last input under the out-ref): Some(its inline datum) for an inline datum, None for no datum, and for a
     * datum hash (32 bytes) Some of the datum it hashes (#253 r9 C365).
     */
    public static String scriptInfo(PlutusData ctx) {
        if (!(ctx instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(2) instanceof ConstrData si)) {
            return "not a script context";
        }
        int tag = si.constructorTag().signum() < 0 || si.constructorTag().bitLength() > 31 ? -1 : si.constructorTag().intValue();
        if (tag < 0 || tag >= SCRIPT_INFO_ARITY.length || si.fields().size() != SCRIPT_INFO_ARITY[tag]) {
            return "script info constructor " + si.constructorTag() + " with " + si.fields().size() + " fields (not the ledger's arity)";
        }
        if (tag != 1) return null;
        int at = RawArm.spentAt(ctx);
        if (at < 0) return "a spend of no input";
        var info = (ConstrData) sc.fields().get(0);
        var in = (ConstrData) ((ListData) info.fields().get(0)).items().get(at);
        // #253 r8: an edited context may hold anything there (decided on every evaluated context): a resolved output that is
        // no TxOut has no output datum.
        if (!(in.fields().get(1) instanceof ConstrData o) || o.fields().size() < 3) return "the spent input's datum is not an output datum";
        PlutusData datumArg = si.fields().get(1);
        if (!(o.fields().get(2) instanceof ConstrData od)) return "the spent input's datum is not an output datum";
        if (od.constructorTag().signum() < 0 || od.constructorTag().compareTo(BigInteger.TWO) > 0) return "the spent input's datum is not an output datum";
        boolean ok = switch (od.constructorTag().intValue()) {
            case 0 -> od.fields().isEmpty() && datumArg instanceof ConstrData a && a.constructorTag().equals(BigInteger.ONE) && a.fields().isEmpty();
            // #253 r9 C365 (ADR-0026 r37 (c): Some of the hashed datum): the hash field a real 32-byte datum hash, the argument
            // Some of a datum whose hash it is (blake2b-256 of its CBOR, as PlutusDataCborEncoder writes it). A hash this
            // encoding does not match is not proved to be the ledger's: off-ledger (fail closed, never a position).
            case 1 -> od.fields().size() == 1 && od.fields().get(0) instanceof PlutusData.BytesData h && h.value().length == 32
                    && datumArg instanceof ConstrData a && a.constructorTag().signum() == 0 && a.fields().size() == 1
                    && java.util.Arrays.equals(h.value(), com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(
                            org.julclang.core.cbor.PlutusDataCborEncoder.encode(a.fields().get(0))));
            case 2 -> od.fields().size() == 1 && datumArg instanceof ConstrData a && a.constructorTag().signum() == 0 && a.fields().size() == 1
                    && RawTranslation.same(a.fields().get(0), od.fields().get(0));
            default -> false;
        };
        return ok ? null : "a spend whose datum argument is not the spent input's datum";
    }

    /** The number of the description's Lifecycle constructors (its MINT arms {@code #0..#n-1}); 0 when unknown. */
    public static int lifecycleArms(JsonNode description) {
        if (description == null) return 0;
        JsonNode x = description.path("x-joust");
        String validator = x.path("package").asText() + "." + x.path("validator").asText();
        return description.path("definitions").path(validator + ".Lifecycle").path("anyOf").size();
    }

    /**
     * #245 r7 (the coordinator's proof of unmintability): {@code ctx} (a mint's context) minting one more {@code name} under
     * {@code policy}, the token paid to a new key output (2 ADA beside it), so the transaction still balances. The mint's
     * and the output value's token maps keep their canonical order.
     */
    public static PlutusData minting(PlutusData ctx, byte[] policy, byte[] name) {
        return paying(ctx, policy, name);
    }

    /**
     * {@code ctx} with a new key output of 2 ADA only: the control of {@link #minting} (the same transaction without the
     * mint), so a refusal of the mint is the mint's.
     */
    public static PlutusData paying(PlutusData ctx) {
        return paying(ctx, null, null);
    }

    private static PlutusData paying(PlutusData ctx, byte[] policy, byte[] name) {
        var sc = (ConstrData) ctx;
        var info = (ConstrData) sc.fields().get(0);
        var fs = new ArrayList<>(info.fields());
        if (name != null) fs.set(4, plus((MapData) fs.get(4), policy, name, BigInteger.ONE));
        var outs = new ArrayList<>(((ListData) fs.get(2)).items());
        var address = new ConstrData(BigInteger.ZERO, List.of(new ConstrData(BigInteger.ZERO, List.of(new BytesData(new byte[28]))),
                new ConstrData(BigInteger.ONE, List.of())));
        var ada = new MapData(List.of(new PlutusData.Pair(new BytesData(new byte[0]), new MapData(List.of(
                new PlutusData.Pair(new BytesData(new byte[0]), new IntData(BigInteger.valueOf(2_000_000))))))));
        outs.add(new ConstrData(BigInteger.ZERO, List.of(address, name == null ? ada : plus(ada, policy, name, BigInteger.ONE),
                new ConstrData(BigInteger.ZERO, List.of()), new ConstrData(BigInteger.ONE, List.of()))));
        fs.set(2, new ListData(outs));
        return new ConstrData(sc.constructorTag(), List.of(new ConstrData(info.constructorTag(), fs), sc.fields().get(1), sc.fields().get(2)));
    }

    /** {@code value} (a ledger Value's map) with {@code q} more of {@code (policy, name)}, keys in canonical order. */
    static MapData plus(MapData value, byte[] policy, byte[] name, BigInteger q) {
        var entries = new ArrayList<>(value.entries());
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key() instanceof BytesData p && Arrays.equals(p.value(), policy)) {
                var ts = new ArrayList<>(((MapData) entries.get(i).value()).entries());
                boolean found = false;
                for (int k = 0; k < ts.size(); k++) {
                    if (ts.get(k).key() instanceof BytesData n && Arrays.equals(n.value(), name)) {
                        ts.set(k, new PlutusData.Pair(n, new IntData(((IntData) ts.get(k).value()).value().add(q))));
                        found = true;
                    }
                }
                if (!found) ts.add(new PlutusData.Pair(new BytesData(name), new IntData(q)));
                ts.sort((x, y) -> Arrays.compareUnsigned(((BytesData) x.key()).value(), ((BytesData) y.key()).value()));
                entries.set(i, new PlutusData.Pair(p, new MapData(ts)));
                return new MapData(entries);
            }
        }
        entries.add(new PlutusData.Pair(new BytesData(policy), new MapData(List.of(new PlutusData.Pair(new BytesData(name), new IntData(q))))));
        entries.sort((x, y) -> Arrays.compareUnsigned(((BytesData) x.key()).value(), ((BytesData) y.key()).value()));
        return new MapData(entries);
    }
}
