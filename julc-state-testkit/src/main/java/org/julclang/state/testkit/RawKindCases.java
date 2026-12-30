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
        // #253 r7 C339 (the coordinator's reversal): Guild's moves (ownedAction with policies.into): 4 transfer (Hero), 6
        // carry (Item) spend the moved object's Holding (D12 class 2: both arms check it, JuLC's isObjectToken(id) with the
        // Holding_<Type> tag and cast, Aiken's `expect held: Holding`), under the moved type's tag; never an instance's token
        // or another type's Holding. The destination is resolved apart (C340, P9/N9).
        add(out, "P8a a Hero's Holding on the Hero move (transfer)", "Guild", spend(4, held, holding(0)), true);
        add(out, "P8b an Item's Holding on the Item move (carry)", "Guild", spend(6, held, holding(1)), true);
        add(out, "N8a an Item's Holding on the Hero move (transfer)", "Guild", spend(4, held, holding(1)), false);
        add(out, "N8b a Hero's Holding on the Item move (carry)", "Guild", spend(6, held, holding(0)), false);
        add(out, "N8c an instance token on the Hero move's spent input", "Guild", spend(4, instance, STATE), false);
        add(out, "N8d an instance token on the Item move's spent input", "Guild", spend(6, instance, STATE), false);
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
        // #253 r7 C340: Guild's Hero move (transfer, 4) to instance INTO: the destination is the input both validators select
        // (exactly one INTO token at the state address, spent with Admit (1, the Hero's @Admits) naming the moved object).
        Value dest = lovelace().merge(token(INTO, 1));
        PlutusData admit = PlutusData.constr(1, PlutusData.bytes(OBJECT)), setOpen = PlutusData.constr(0),
                admitItem = PlutusData.constr(2, PlutusData.bytes(OBJECT)), otherObject = PlutusData.constr(1, PlutusData.bytes(other()));
        addAt(out, "P9a the move's destination", "Guild", move(new Dest(dest, admit, true)), 1, true);
        addAt(out, "N9a a decoy before it (the INTO token, no admit)", "Guild", move(new Dest(dest, setOpen, true), new Dest(dest, admit, true)), 1, false);
        addAt(out, "P9b the destination after the decoy", "Guild", move(new Dest(dest, setOpen, true), new Dest(dest, admit, true)), 2, true);
        addAt(out, "N9b the INTO token at quantity 2", "Guild", move(new Dest(lovelace().merge(token(INTO, 2)), admit, true)), 1, false);
        addAt(out, "N9c an admit for the other type (AdmitItem)", "Guild", move(new Dest(dest, admitItem, true)), 1, false);
        addAt(out, "N9d an admit naming another object", "Guild", move(new Dest(dest, otherObject, true)), 1, false);
        addAt(out, "N9e the INTO token at another address", "Guild", move(new Dest(dest, admit, false)), 1, false);
        addAt(out, "P9c the first of two qualifying inputs", "Guild", move(new Dest(dest, admit, true), new Dest(dest, admit, true)), 1, true);
        addAt(out, "N9f the second of two qualifying inputs", "Guild", move(new Dest(dest, admit, true), new Dest(dest, admit, true)), 2, false);
        // #253 r8 C343 (Codex's duplicate destination): the first of two qualifying inputs with a field more that the
        // generated accessors do not read (the credential's after its hash, the address's after the stake credential, the
        // None's): both validators still select the first; the second is no position.
        for (var shape : List.<java.util.Map.Entry<String, java.util.function.UnaryOperator<PlutusData>>>of(
                java.util.Map.entry("its payment credential with a field more", RawKindCases::credentialFieldMore),
                java.util.Map.entry("its address with a field more", RawKindCases::addressFieldMore),
                java.util.Map.entry("its stake credential's None with a field", RawKindCases::noneFieldMore))) {
            PlutusData twice = move(new Dest(dest, admit, true, shape.getValue()), new Dest(dest, admit, true));
            addAt(out, "P9d the first of two qualifying inputs, " + shape.getKey(), "Guild", twice, 1, true);
            addAt(out, "N9g the second of two qualifying inputs, the first " + shape.getKey(), "Guild", twice, 2, false);
        }
        return out;
    }

    /** #253 r7 C340: the instance a move's redeemer names (field 0). */
    public static final byte[] INTO = StateHarness.fill(32, 0x12);

    private static byte[] other() {
        byte[] b = StateHarness.fill(29, 0x23);
        b[0] = 0x4F;
        return b;
    }

    /** An input after the spent one: its value, its spend redeemer, and whether it sits at the state address (else a key's). */
    record Dest(Value value, PlutusData redeemer, boolean stateAddress, java.util.function.UnaryOperator<PlutusData> address) {
        Dest(Value value, PlutusData redeemer, boolean stateAddress) {
            this(value, redeemer, stateAddress, null);
        }
    }

    /** #253 r8 C343: the address with a field more after the stake credential (unread by both validators' accessors). */
    static PlutusData addressFieldMore(PlutusData a) {
        var c = (PlutusData.ConstrData) a;
        var fs = new java.util.ArrayList<>(c.fields());
        fs.add(PlutusData.integer(7));
        return new PlutusData.ConstrData(c.constructorTag(), fs);
    }

    /** #253 r8 C343: the payment credential (a ScriptCredential) with a field more after its hash. */
    static PlutusData credentialFieldMore(PlutusData a) {
        var c = (PlutusData.ConstrData) a;
        var fs = new java.util.ArrayList<>(c.fields());
        fs.set(0, addressFieldMore(fs.get(0)));
        return new PlutusData.ConstrData(c.constructorTag(), fs);
    }

    /** #253 r8 C343: the stake credential's None (constructor 1) with a field (its fields unread). */
    static PlutusData noneFieldMore(PlutusData a) {
        var c = (PlutusData.ConstrData) a;
        var fs = new java.util.ArrayList<>(c.fields());
        fs.set(1, new PlutusData.ConstrData(1, List.of(PlutusData.integer(7))));
        return new PlutusData.ConstrData(c.constructorTag(), fs);
    }

    /**
     * #253 r7 C340: Guild's transfer (spend 4, a Hero move): input 0 the moved object (one OBJECT token, Holding_Hero), the
     * redeemer naming {@link #INTO}, then {@code dests} in order, each with its redeemer in the redeemer map.
     */
    public static PlutusData move(Dest... dests) {
        var at = new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.empty());
        var key = new Address(new Credential.PubKeyCredential(new org.julclang.ledger.PubKeyHash(StateHarness.fill(28, 0x0A))), Optional.empty());
        var ref = new TxOutRef(new TxId(StateHarness.fill(32, 0x05)), BigInteger.ZERO);
        PlutusData held = holding(0);
        var b = ScriptContextTestBuilder.spending(ref, held).redeemer(PlutusData.constr(4, PlutusData.bytes(INTO)))
                .input(new TxInInfo(ref, new TxOut(at, lovelace().merge(token(OBJECT, 1)), new OutputDatum.OutputDatumInline(held), Optional.empty())));
        for (int i = 0; i < dests.length; i++) {
            var r = new TxOutRef(new TxId(StateHarness.fill(32, 0x06 + i)), BigInteger.ZERO);
            b = b.input(new TxInInfo(r, new TxOut(dests[i].stateAddress() ? at : key, dests[i].value(), new OutputDatum.OutputDatumInline(STATE), Optional.empty())))
                    .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Spending(r), dests[i].redeemer());
        }
        PlutusData ctx = b.output(new TxOut(at, lovelace().merge(token(OBJECT, 1)), new OutputDatum.OutputDatumInline(held), Optional.empty())).buildPlutusData();
        for (int i = 0; i < dests.length; i++) if (dests[i].address() != null) ctx = withInputAddress(ctx, i + 1, dests[i].address());
        return ctx;
    }

    /** {@code ctx} with input {@code at}'s resolved address replaced by {@code f} of it. */
    static PlutusData withInputAddress(PlutusData ctx, int at, java.util.function.UnaryOperator<PlutusData> f) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var ins = new java.util.ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        var in = (PlutusData.ConstrData) ins.get(at);
        var o = (PlutusData.ConstrData) in.fields().get(1);
        var ofs = new java.util.ArrayList<>(o.fields());
        ofs.set(0, f.apply(ofs.get(0)));
        ins.set(at, new PlutusData.ConstrData(in.constructorTag(), List.of(in.fields().get(0), new PlutusData.ConstrData(o.constructorTag(), ofs))));
        var infs = new java.util.ArrayList<>(info.fields());
        infs.set(0, new PlutusData.ListData(ins));
        return new PlutusData.ConstrData(sc.constructorTag(), List.of(new PlutusData.ConstrData(info.constructorTag(), infs), sc.fields().get(1), sc.fields().get(2)));
    }

    /** A case of the payload-field family at input {@code at} only (the inner family edits the spent input alone). */
    private static void addAt(List<Case> out, String name, String contract, PlutusData ctx, int at, boolean position) {
        RawContexts.Variant field = RawContexts.variants(ctx).stream()
                .filter(v -> v.name().startsWith("inputs " + at + ": resolved datum field replaced by")).findFirst()
                .orElseThrow(() -> new AssertionError(name + ": no field variant at input " + at));
        out.add(new Case(name, contract, ctx, field, position));
    }

    private static void add(List<Case> out, String name, String contract, PlutusData ctx, boolean position) {
        RawContexts.Variant field = RawContexts.variants(ctx).stream()
                .filter(v -> v.name().startsWith("inputs 0: resolved datum field replaced by")).findFirst()
                .orElseThrow(() -> new AssertionError(name + ": no field variant"));
        RawContexts.Variant inner = RawContextsExtra.variants(ctx).stream()
                .filter(v -> v.name().equals("inputs 0: resolved datum inner constructor 2 (the spent input and its datum argument)")).findFirst()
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

    /**
     * #253 r7 C340: the cases whose edit is at the spent input (input 0): every case but the move-destination ones (P9, N9),
     * for an entry point that judges the spent datum alone (the ill-typed vectors' typed decode).
     */
    public static final java.util.function.Predicate<Case> SPENT_INPUT = c -> !c.variant().name().matches("^inputs [1-9]\\d*:.*");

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
