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
 *   fungible tokens (a Lifecycle that mints by action: any name no reserved kind's rule matches).</li>
 *   <li>{@link #scriptInfo} (#253 r6, the processor gate's): the script info is at the ledger's arity, and a spend's datum
 *   argument is the spent input's datum.</li>
 * </ul>
 * A base that fails {@link #unmintable} keeps every edit's verdict comparison (an Aiken-only acceptance is an I2 problem);
 * its Aiken-only refusals are counted and pinned, never admitted, and its traces are not compared (the legs' rule).
 */
public final class LedgerShape {
    private LedgerShape() {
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

        /** Whether the policy can mint a token named {@code b}. */
        public boolean mints(byte[] b) {
            if (b.length == 32) return true;
            if (b.length == 29 && b[0] == 0x4F) return owned;
            if (b.length == 29 && b[0] == 0x49) return intents;
            if (b.length == 29 && b[0] == 0x4B) return keyed;
            return fungible && !RawArm.reservedName(b);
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
        var in = (ConstrData) ((ListData) info.fields().get(0)).items().get(at);
        return in.fields().get(1) instanceof ConstrData o && o.fields().size() == 4 ? RawArm.scriptHash(o) : null;
    }

    /**
     * #245 r7: why {@code context} is no base the ledger could hold (the first token of its own policy, at an input, a
     * reference input or an output, that the policy cannot mint, by {@code description}), or null.
     */
    public static String unmintable(JsonNode description, PlutusData context) {
        Mintable m = Mintable.of(description);
        byte[] own = ownPolicy(context);
        if (m == null || own == null) return null;
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        String[] lists = {"inputs", "reference inputs", "outputs"};
        int[] fields = {0, 1, 2};
        for (int l = 0; l < lists.length; l++) {
            List<PlutusData> xs = ((ListData) info.fields().get(fields[l])).items();
            for (int i = 0; i < xs.size(); i++) {
                PlutusData o = l == 2 ? xs.get(i) : ((ConstrData) xs.get(i)).fields().get(1);
                if (!(o instanceof ConstrData t) || t.fields().size() != 4 || !(t.fields().get(1) instanceof MapData value)) continue;
                for (var p : value.entries()) {
                    if (!(p.key() instanceof BytesData k) || !Arrays.equals(k.value(), own) || !(p.value() instanceof MapData ts)) continue;
                    for (var e : ts.entries()) {
                        if (e.key() instanceof BytesData n && !m.mints(n.value())) {
                            return lists[l] + " " + i + " holds the own policy's token " + java.util.HexFormat.of().formatHex(n.value())
                                    + ", which the policy cannot mint (" + m + ")";
                        }
                    }
                }
            }
        }
        return null;
    }

    /** The ledger's script info arities by constructor: Minting 1, Spending 2, Rewarding 1, Certifying 2, Voting 1, Proposing 2. */
    private static final int[] SCRIPT_INFO_ARITY = {1, 2, 1, 2, 1, 2};

    /**
     * #253 r6 (the coordinator's ruling, the processor gate's predicate): why {@code ctx} is no ledger-shaped base, or null:
     * its script info is not at the ledger's arity (a known constructor), or a spend's datum argument is not the spent
     * input's (the last input under the out-ref): Some(its inline datum) for an inline datum, None for no datum (a datum
     * hash: Some of any datum).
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
        var o = (ConstrData) in.fields().get(1);
        PlutusData datumArg = si.fields().get(1);
        if (!(o.fields().get(2) instanceof ConstrData od)) return "the spent input's datum is not an output datum";
        boolean ok = switch (od.constructorTag().intValue()) {
            case 0 -> datumArg instanceof ConstrData a && a.constructorTag().equals(BigInteger.ONE) && a.fields().isEmpty();
            case 1 -> datumArg instanceof ConstrData a && a.constructorTag().signum() == 0 && a.fields().size() == 1;
            case 2 -> datumArg instanceof ConstrData a && a.constructorTag().signum() == 0 && a.fields().size() == 1
                    && RawTranslation.same(a.fields().get(0), od.fields().get(0));
            default -> false;
        };
        return ok ? null : "a spend whose datum argument is not the spent input's datum";
    }
}
