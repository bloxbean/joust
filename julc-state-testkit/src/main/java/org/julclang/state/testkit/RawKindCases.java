package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * #253 r7 C-kind (the coordinator's condition on the own state's position): the cases both legs and the processor gate
 * are tested on, over real descriptions (Bank: one owned type; Guild: two, {@code Holding_<Type>} by tag; Keys: keyed
 * types; Pool: batched intents; Counter2: no fungible kind; Coins: a fungible kind). Each is a spend of input 0, holding the own policy's
 * tokens {@code held} and the inline datum {@code datum}, under the redeemer constructor {@code index}, with the two
 * datum-edit families at that input: a field of the payload replaced ({@code RawContexts}) and the payload's inner
 * constructor ({@link RawInner#INNER}). {@code position}: whether the own state's class-2 position is expected there.
 * The token kind must be the arm's own kind: an instance-kind arm ({@code action}, {@code destroy}) the instance's, a
 * {@code Holding} arm ({@code ownedAction}, {@code ownedDestroy}) one object token and its type's tag; a keyed arm or a
 * redeemer no call resolves: none.
 */
public final class RawKindCases {
    private RawKindCases() {
    }

    public static final byte[] OWN = StateHarness.fill(28, 0x3C), ID = StateHarness.fill(32, 0x11);
    public static final byte[] OBJECT = object();

    private static byte[] object() {
        byte[] b = StateHarness.fill(29, 0x22);
        b[0] = 0x4F;
        return b;
    }

    /** One case: {@code contract}'s arm {@code index} on {@code context}, an edit {@code variant} of the spent payload. */
    public record Case(String name, String contract, PlutusData context, RawContexts.Variant variant, boolean position) {
        @Override
        public String toString() {
            return name + " [" + variant.name() + "]";
        }
    }

    static Value lovelace() {
        return Value.lovelace(BigInteger.valueOf(2_000_000));
    }

    static Value token(byte[] name, long q) {
        return Value.singleton(new PolicyId(OWN), new TokenName(name), BigInteger.valueOf(q));
    }

    /** A spend of the own input 0 holding {@code v} and {@code datum} inline, under redeemer constructor {@code index}. */
    public static PlutusData spend(int index, Value v, PlutusData datum) {
        var at = new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        return ScriptContextTestBuilder.spending(ref, datum).redeemer(PlutusData.constr(index))
                .input(new TxInInfo(ref, new TxOut(at, v, new OutputDatum.OutputDatumInline(datum), Optional.empty())))
                .output(new TxOut(at, v, new OutputDatum.OutputDatumInline(datum), Optional.empty())).buildPlutusData();
    }

    static final PlutusData STATE = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(7));

    /** A Holding payload under {@code tag} (a contract's one {@code Holding}: 0): the instance and the object's value. */
    public static PlutusData holding(int tag) {
        return PlutusData.constr(tag, PlutusData.bytes(ID), PlutusData.constr(0, PlutusData.integer(7)));
    }

    /** The cases over {@code descriptions} (a contract's simple name to its description). */
    public static List<Case> cases() {
        Value instance = lovelace().merge(token(ID, 1)), held = lovelace().merge(token(OBJECT, 1)),
                fungible = instance.merge(token("GOLD".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 10));
        var out = new ArrayList<Case>();
        // Bank (one owned type, Account): 0 setPaused (action), 2 deposit (ownedAction), 4 close (ownedDestroy).
        add(out, "N1 a Holding token on an instance-kind arm", "Bank", spend(0, held, holding(0)), false);
        add(out, "P1 a Holding token on a Holding arm", "Bank", spend(2, held, holding(0)), true);
        add(out, "P1' a Holding token on an ownedDestroy arm", "Bank", spend(4, held, holding(0)), true);
        add(out, "N2 an instance-only input on a Holding arm", "Bank", spend(2, instance, STATE), false);
        add(out, "N2' an instance-only input on an ownedDestroy arm", "Bank", spend(4, instance, STATE), false);
        add(out, "P2 an instance-only input on an instance-kind arm", "Bank", spend(0, instance, STATE), true);
        // Fungible tokens beside the instance (ruling A): only on a contract with a fungible kind.
        add(out, "N3 fungible beside the instance, no fungible kind", "Counter2", spend(0, fungible, STATE), false);
        add(out, "P3 fungible beside the instance, a fungible kind", "Coins", spend(0, fungible, STATE), true);
        add(out, "P3' the instance alone on a destroy arm", "Counter2", spend(2, instance, STATE), true);
        // Guild (two owned types, Holding_Hero tag 0 and Holding_Item tag 1): 3 levelUp (Hero), 5 enchant (Item).
        add(out, "N4 a Hero arm on an Item's Holding (tag 1)", "Guild", spend(3, held, holding(1)), false);
        add(out, "N4' an Item arm on a Hero's Holding (tag 0)", "Guild", spend(5, held, holding(0)), false);
        add(out, "P4 a Hero arm on a Hero's Holding", "Guild", spend(3, held, holding(0)), true);
        add(out, "P4' an Item arm on an Item's Holding", "Guild", spend(5, held, holding(1)), true);
        add(out, "N4'' an instance-kind arm on a Hero's Holding", "Guild", spend(0, held, holding(0)), false);
        // Keys (keyed types): 2 use (keyedAction), 5 leave (keyedRetire), 4 free (keyedRemove): no own-state position.
        add(out, "N5 an instance-only input on a keyedAction arm", "Keys", spend(2, instance, STATE), false);
        add(out, "N5' an instance-only input on a keyedRetire arm", "Keys", spend(5, instance, STATE), false);
        add(out, "N5'' a Holding token on a keyedRemove arm", "Keys", spend(4, held, holding(0)), false);
        // Pool (batched intents): 3 Batch (x-joust.intents.batch, the instance), 4 InBatch and 5 CancelIntent (an intent's).
        byte[] intent = StateHarness.fill(29, 0x33);
        intent[0] = 0x49;
        add(out, "P5 the instance on the batch arm", "Pool", spend(3, instance, STATE), true);
        add(out, "N7a a Holding token on the batch arm", "Pool", spend(3, held, holding(0)), false);
        add(out, "N7b an intent token on the batch arm", "Pool", spend(3, lovelace().merge(token(intent, 1)), STATE), false);
        add(out, "N7c the instance on the InBatch arm", "Pool", spend(4, instance, STATE), false);
        add(out, "N7d the instance on the CancelIntent arm", "Pool", spend(5, instance, STATE), false);
        // A redeemer constructor no call resolves to: no kind.
        add(out, "N6 an instance-only input under an unresolved redeemer", "Bank", spend(9, instance, STATE), false);
        return out;
    }

    private static void add(List<Case> out, String name, String contract, PlutusData ctx, boolean position) {
        RawContexts.Variant field = RawContexts.variants(ctx).stream()
                .filter(v -> v.name().startsWith("inputs 0: resolved datum field replaced by")).findFirst()
                .orElseThrow(() -> new AssertionError(name + ": no field variant"));
        RawContexts.Variant inner = RawContextsExtra.variants(ctx).stream()
                .filter(v -> v.name().equals("inputs 0: resolved datum inner constructor 2 (the spent input only)")).findFirst()
                .orElseThrow(() -> new AssertionError(name + ": no inner variant"));
        out.add(new Case(name, contract, ctx, field, position));
        out.add(new Case(name, contract, ctx, inner, position));
    }

    /**
     * Each case judged by {@code judge} (a position's description, or null), the mismatches listed (empty: all as
     * expected). {@code descriptions}: a contract's description by its simple name.
     */
    public static List<String> mismatches(Function<String, JsonNode> descriptions, Judge judge) {
        return mismatches(descriptions, judge, c -> true);
    }

    /** The same over the cases {@code which} keeps (an entry point judging one family only: {@link #FIELD}). */
    public static List<String> mismatches(Function<String, JsonNode> descriptions, Judge judge, java.util.function.Predicate<Case> which) {
        var bad = new ArrayList<String>();
        for (Case c : cases()) {
            if (!which.test(c)) continue;
            String p;
            try {
                p = judge.position(c, descriptions.apply(c.contract()));
            } catch (RuntimeException e) {
                bad.add(c + ": threw " + e);
                continue;
            }
            if ((p != null) != c.position()) bad.add(c + ": " + (p == null ? "no position, a position expected" : "position \"" + p + "\", none expected"));
        }
        return bad;
    }

    /** The payload-field family's cases. */
    public static final java.util.function.Predicate<Case> FIELD = c -> c.variant().name().startsWith("inputs 0: resolved datum field replaced by");

    /** An entry point under test: the position it gives {@code c}'s edit on {@code description}, or null. */
    public interface Judge {
        String position(Case c, JsonNode description);
    }

    /** The real descriptions copied for these cases (julc-state-testkit/src/test/resources/raw-kind), from {@code dir}. */
    public static Function<String, JsonNode> descriptions(java.nio.file.Path dir) {
        var cache = new java.util.HashMap<String, JsonNode>();
        return c -> cache.computeIfAbsent(c, k -> {
            try {
                return new com.fasterxml.jackson.databind.ObjectMapper().readTree(dir.resolve(k + ".json").toFile());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }
}
