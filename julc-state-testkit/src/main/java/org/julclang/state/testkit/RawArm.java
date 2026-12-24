package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * #245 r4 C118-C120: what the evaluated arm of a raw edit's base context reads, from the contract's description, its params
 * and the context, so the D12/I8 classifier and the nested coverage decide by actual positions, never by shape:
 * <ul>
 *   <li>{@code word}: the arm's message-key word ({@code spend0}: the purpose and the redeemer's constructor index), as the
 *   keys {@code #read:spend0.1} and {@code #params:mint0.0} name it;</li>
 *   <li>{@code reads}: the out-ref of the reference input each read state of the arm resolves to (read n at n - 1: the
 *   reference input at the read instance's script address holding its instance token), null where none does;</li>
 *   <li>{@code governors}: the credentials of the arm's {@code authorizedBy} (a params field, or a field of the own state);</li>
 *   <li>{@code outputVerifier}: the output registry's credential (Script of its hash), or null; {@code sends},
 *   {@code depositsOut}, {@code receives}: whether the arm reads the registry's send claims, the deposits its own input makes,
 *   the deposits into its continuing output;</li>
 *   <li>{@code ownRef} (a spend's out-ref) and {@code continuing} (effects.index_with's: the unique output holding the
 *   spent input's own instance token, by its exact name, at the own address; -1 when none, #245 r5 C124);</li>
 *   <li>{@code shared}, {@code into}: the description's policies (an owned call reading the instance's shared state; a
 *   move, its destination at the redeemer's field 0), for D12 class 2's M3 positions;</li>
 *   <li>{@code creation}: an owned or keyed creation ({@code ownedInit}, {@code keyedInit}) that reads the instance
 *   ({@code recipe.shared}), {@code instanceField} the redeemer's field naming that instance ({@code recipe.redeemerFields},
 *   -1 when none: no position); {@code batch}: the batch arm ({@code x-joust.intents.batch}), whose inputs hold intents.</li>
 * </ul>
 * {@link #NONE}: an arm with no read, governor or registry (nothing classifies on it).
 */
public record RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                     boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                     boolean creation, boolean batch, int instanceField) {

    public static final RawArm NONE = new RawArm(null, List.of(), List.of(), null, false, false, false, null, -1, false, false, false, false, -1);

    /** An arm with no creation's instance field. */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                  boolean creation, boolean batch) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, creation, batch, -1);
    }

    /** An arm with no M3 policy (shared, into). */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, false, false, false, false, -1);
    }

    /** An arm with the M3 policies {@code shared} and {@code into}, neither a creation nor the batch. */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, false, false, -1);
    }

    public RawArm {
        reads = java.util.Collections.unmodifiableList(new ArrayList<>(reads));
        governors = List.copyOf(governors);
    }

    /** Whether the arm reads the output registry at all (its claims are decoded whole where it does). */
    public boolean readsRegistry() {
        return outputVerifier != null && (sends || depositsOut || receives);
    }

    /** The purpose words of the message keys, by the script info's constructor (V3: minting, spending, rewarding, ...). */
    static final List<String> WORDS = List.of("mint", "spend", "withdraw", "certify", "vote", "propose");

    /**
     * The arm of {@code context} in the description {@code description} (the whole JSON), its params as data
     * ({@code params}, null without), and the output verifier's hash ({@code outputVerifier}, null without). An arm the
     * description does not list is {@link #NONE} with its word.
     */
    public static RawArm of(JsonNode description, PlutusData params, PlutusData context, byte[] outputVerifier) {
        var sc = (ConstrData) context;
        var info = (ConstrData) sc.fields().get(0);
        var si = (ConstrData) sc.fields().get(2);
        int purpose = si.constructorTag().intValueExact();
        String pw = purpose < WORDS.size() ? WORDS.get(purpose) : "purpose" + purpose;
        BigInteger index = sc.fields().get(1) instanceof ConstrData r ? r.constructorTag() : null;
        String word = index == null ? null : pw + index;
        PlutusData ownRef = purpose == 1 ? si.fields().get(0) : null;
        JsonNode x = description == null ? null : description.path("x-joust");
        JsonNode call = null;
        if (x != null && index != null) {
            for (String group : List.of("creations", "actions", "views")) {
                for (JsonNode a : x.path(group)) {
                    JsonNode rd = a.path("redeemer");
                    if (rd.path("purpose").asText().equals(pw) && rd.path("index").asText().equals(index.toString())) call = a;
                }
            }
        }
        PlutusData ov = outputVerifier == null ? null : PlutusData.constr(1, PlutusData.bytes(outputVerifier));
        if (call == null) {
            JsonNode b = x == null ? null : x.path("intents").path("batch");
            boolean batch = b != null && !b.isMissingNode() && purpose == 1 && b.path("index").asText().equals(String.valueOf(index));
            return new RawArm(word, List.of(), List.of(), ov, false, false, false, ownRef, -1, false, false, false, batch, -1);
        }
        List<PlutusData> ins = ((ListData) info.fields().get(0)).items(), refs = ((ListData) info.fields().get(1)).items();
        // The own state: the own input's inline datum (a spend), for an authorizedBy naming a state field.
        PlutusData own = null;
        byte[] ownHash = null, ownName = null;
        for (PlutusData in : ins) {
            var c = (ConstrData) in;
            if (c.fields().get(0).equals(ownRef)) {
                var o = (ConstrData) c.fields().get(1);
                own = inline(o);
                ownHash = scriptHash(o);
                ownName = ownHash == null ? null : instanceName(o, ownHash);
            }
        }
        var reads = new ArrayList<PlutusData>();
        for (JsonNode r : call.path("recipe").path("reads")) {
            PlutusData inst = field(params, fieldIndex(description, x.path("params"), r.path("params").asText()));
            reads.add(inst == null ? null : readInput(refs, inst));
        }
        var governors = new ArrayList<PlutusData>();
        for (JsonNode g : call.path("policies").path("authorizedBy")) {
            String name = g.asText();
            PlutusData cred = name.startsWith("params.") ? field(params, fieldIndex(description, x.path("params"), name.substring(7)))
                    : field(own, fieldIndex(description, x.path("state"), name));
            if (cred != null) governors.add(cred);
        }
        // #245 r5 C124: the continuing output as effects.index_with resolves it: the unique output holding the spent input's
        // own instance token (its exact name under the own policy), at that script's address (one held elsewhere counts as
        // two); -1 when there is none or more than one.
        List<PlutusData> outs = ((ListData) info.fields().get(2)).items();
        int continuing = ownHash == null || ownName == null ? -1 : indexWith(outs, ownHash, ownName);
        JsonNode ret = call.path("returns");
        JsonNode pol = call.path("policies");
        // Review F48: a creation's instance position only when it reads the instance (recipe.shared), by the redeemer's field.
        int instanceField = -1, k = 0;
        for (JsonNode f : call.path("recipe").path("redeemerFields")) {
            if (f.asText().equals("instance")) instanceField = k;
            k++;
        }
        boolean creation = purpose == 0 && List.of("ownedInit", "keyedInit").contains(call.path("kind").asText())
                && call.path("recipe").path("shared").asBoolean() && instanceField >= 0;
        return new RawArm(word, reads, governors, ov, ret.path("sends").asBoolean(), ret.path("deposits").asBoolean(),
                pol.path("receives").asBoolean(), ownRef, continuing, pol.path("shared").asBoolean(), pol.path("into").asBoolean(),
                creation, false, creation ? instanceField : -1);
    }

    /**
     * #245 r5 C124: effects.index_with (ValidatorGenerator's indexWith): the index of the unique output holding a positive
     * quantity of {@code token} under {@code policy} at that script's address, an output holding it elsewhere counting as
     * two; -1 otherwise (where both validators fail).
     */
    static int indexWith(List<PlutusData> outs, byte[] policy, byte[] token) {
        int at = -1, count = 0;
        for (int i = 0; i < outs.size(); i++) {
            var o = (ConstrData) outs.get(i);
            if (quantity(o, policy, token).signum() > 0) {
                at = i;
                count += Arrays.equals(scriptHash(o), policy) ? 1 : 2;
            }
        }
        return count == 1 ? at : -1;
    }

    /** The quantity of {@code token} under {@code policy} a TxOut holds (the first entry of each key), zero for none. */
    static BigInteger quantity(ConstrData txOut, byte[] policy, byte[] token) {
        if (txOut.fields().size() < 2 || !(txOut.fields().get(1) instanceof MapData v)) return BigInteger.ZERO;
        for (var p : v.entries()) {
            if (p.key() instanceof BytesData k && Arrays.equals(k.value(), policy)) {
                if (!(p.value() instanceof MapData ts)) return BigInteger.ZERO;
                for (var t : ts.entries()) {
                    if (t.key() instanceof BytesData n && Arrays.equals(n.value(), token)) {
                        return t.value() instanceof PlutusData.IntData q ? q.value() : BigInteger.ZERO;
                    }
                }
                return BigInteger.ZERO;
            }
        }
        return BigInteger.ZERO;
    }

    /** The index of the field titled {@code name} in the record a schema ({@code {"$ref": ...}}) names, or -1. */
    static int fieldIndex(JsonNode description, JsonNode schema, String name) {
        String ref = schema.path("$ref").asText();
        if (!ref.startsWith("#/definitions/")) return -1;
        JsonNode def = description.path("definitions").path(ref.substring("#/definitions/".length()));
        JsonNode fields = def.path("anyOf").path(0).path("fields");
        for (int i = 0; i < fields.size(); i++) if (fields.get(i).path("title").asText().equals(name)) return i;
        return -1;
    }

    static PlutusData field(PlutusData d, int i) {
        return i >= 0 && d instanceof ConstrData c && i < c.fields().size() ? c.fields().get(i) : null;
    }

    public static PlutusData inline(ConstrData txOut) {
        return txOut.fields().size() > 2 && txOut.fields().get(2) instanceof ConstrData d && d.constructorTag().equals(BigInteger.TWO)
                && d.fields().size() == 1 ? d.fields().get(0) : null;
    }

    /** The script hash of a TxOut's payment credential, or null (a key, or malformed). */
    public static byte[] scriptHash(ConstrData txOut) {
        if (!(txOut.fields().get(0) instanceof ConstrData a) || a.fields().isEmpty() || !(a.fields().get(0) instanceof ConstrData pc)
                || !pc.constructorTag().equals(BigInteger.ONE) || pc.fields().size() != 1 || !(pc.fields().get(0) instanceof BytesData h)) return null;
        return h.value();
    }

    /** Whether two data are the same bytes (DataKey: exact and stack-safe). */
    static boolean same(PlutusData a, PlutusData b) {
        return DataKey.of(a).equals(DataKey.of(b));
    }

    /**
     * #253 r6 C215: the spent input's index as both validators resolve it: on a spend, the last input under the script
     * info's out-ref (JuLC's {@code spentOutput} loop and Aiken's {@code purposes.spent_output} keep the last match); -1 on
     * another purpose or with none.
     */
    public static int spentAt(PlutusData context) {
        if (!(context instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(2) instanceof ConstrData si)
                || !si.constructorTag().equals(BigInteger.ONE) || si.fields().isEmpty() || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().isEmpty() || !(info.fields().get(0) instanceof ListData ins)) return -1;
        int at = -1;
        for (int i = 0; i < ins.items().size(); i++) {
            if (ins.items().get(i) instanceof ConstrData in && in.fields().size() == 2 && same(in.fields().get(0), si.fields().get(0))) at = i;
        }
        return at;
    }


    /**
     * #253 r6 C215 (shared by both legs): "own state" or "Holding": the own-policy tokens of {@code o} are exactly one
     * instance token (32 bytes) or one object token (0x4F, 29 bytes), quantity 1. Ruling A (#253 r5): beside an instance
     * token (and no 0x4F, 0x49 or 0x4B token), further own-policy tokens are allowed when the contract has a fungible kind
     * ({@code kinds.fungible()}: its Lifecycle mints by action), each of a name no reserved kind's rule of the contract
     * matches ({@link TokenNames#reserved}: #245 r8 C237, a 0x4B name is reserved only in a keyed contract), of a positive
     * quantity. Else null.
     */
    public static String ownTokenKind(ConstrData o, byte[] own, LedgerShape.Mintable kinds) {
        boolean fungibleKind = kinds != null && kinds.fungible(), keyed = kinds != null && kinds.keyed();
        if (own == null || o.fields().size() != 4 || !(o.fields().get(1) instanceof MapData value)) return null;
        int instances = 0, objects = 0, fungible = 0, other = 0;
        for (var e : value.entries()) {
            if (!(e.key() instanceof BytesData p) || !Arrays.equals(p.value(), own)) continue;
            if (!(e.value() instanceof MapData ts)) return null;
            for (var t : ts.entries()) {
                if (!(t.key() instanceof BytesData n) || !(t.value() instanceof PlutusData.IntData q)) return null;
                byte[] b = n.value();
                boolean one = q.value().equals(BigInteger.ONE);
                if (TokenNames.instance(b) && one) instances++;
                else if (TokenNames.object(b) && one) objects++;
                else if (!TokenNames.reserved(b, keyed) && q.value().signum() > 0) fungible++;
                else other++;
            }
        }
        if (other > 0) return null;
        if (instances == 1 && objects == 0 && fungible == 0) return "own state";
        if (instances == 0 && objects == 1 && fungible == 0) return "Holding";
        if (instances == 1 && objects == 0 && fungibleKind) return "own state";
        return null;
    }

    /**
     * #253 r6 C215: the own state's datum position of a spend's context: input {@code at} is the spent input as resolved
     * ({@link #spentAt}), its output at a script, holding the own state's token by its own script's policy
     * ({@link #ownTokenKind}); the kind, or null.
     */
    public static String ownStateAt(PlutusData context, int at, LedgerShape.Mintable kinds) {
        if (at < 0 || at != spentAt(context)) return null;
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        var in = (ConstrData) ((ListData) info.fields().get(0)).items().get(at);
        if (!(in.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) return null;
        return ownTokenKind(o, scriptHash(o), kinds);
    }

    /**
     * #245 r7 C231: whether {@code edited} is {@code base} with only the inline state payload of entry {@code at} of the
     * tx info's list {@code list} (0: the inputs, 1: the reference inputs) changed. That entry's resolved datum is an
     * {@code InlineDatum} (constructor 2, one field) in both, the payloads differ, and nothing else in the context differs,
     * save a spend's script info datum argument where the base's is that payload: unchanged, or {@code Some} of the edited
     * payload. An edit of the {@code OutputDatum} wrapper (its constructor, a datum hash, its field count) is never one:
     * D12 admits typed decodes of a state, not malformed ledger wrappers.
     */
    public static boolean onlyInlinePayload(PlutusData base, PlutusData edited, int list, int at) {
        if (list != 0 && list != 1 || at < 0) return false;
        if (!(base instanceof ConstrData sc) || !(edited instanceof ConstrData ec) || sc.fields().size() != 3 || ec.fields().size() != 3) return false;
        if (!(sc.fields().get(0) instanceof ConstrData info) || info.fields().size() <= list || !(info.fields().get(list) instanceof ListData xs)
                || at >= xs.items().size() || !(xs.items().get(at) instanceof ConstrData in) || in.fields().size() != 2
                || !(in.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) return false;
        if (!(ec.fields().get(0) instanceof ConstrData ei) || ei.fields().size() <= list || !(ei.fields().get(list) instanceof ListData exs)
                || at >= exs.items().size() || !(exs.items().get(at) instanceof ConstrData ein) || ein.fields().size() != 2
                || !(ein.fields().get(1) instanceof ConstrData eo) || eo.fields().size() != 4) return false;
        PlutusData payload = inline(o), edit = inline(eo);
        if (payload == null || edit == null || same(payload, edit)) return false;
        var items = new ArrayList<>(xs.items());
        var ofs = new ArrayList<>(o.fields());
        ofs.set(2, eo.fields().get(2));
        items.set(at, new ConstrData(in.constructorTag(), List.of(in.fields().get(0), new ConstrData(o.constructorTag(), ofs))));
        var fs = new ArrayList<>(info.fields());
        fs.set(list, new ListData(items));
        var rebuilt = new ConstrData(info.constructorTag(), fs);
        if (same(new ConstrData(sc.constructorTag(), List.of(rebuilt, sc.fields().get(1), sc.fields().get(2))), edited)) return true;
        // A spend whose script info datum argument (field 1: Some(datum)) is the edited input's payload: the argument edited alike.
        if (list == 0 && sc.fields().get(2) instanceof ConstrData p && p.constructorTag().equals(BigInteger.ONE) && p.fields().size() == 2
                && p.fields().get(1) instanceof ConstrData sd && sd.constructorTag().signum() == 0 && sd.fields().size() == 1
                && same(sd.fields().get(0), payload)) {
            var purpose = new ConstrData(p.constructorTag(), List.of(p.fields().get(0), new ConstrData(sd.constructorTag(), List.of(edit))));
            return same(new ConstrData(sc.constructorTag(), List.of(rebuilt, sc.fields().get(1), purpose)), edited);
        }
        return false;
    }

    /**
     * #245 r7 C231: the read number (from 1) of reference input {@code at} on {@code arm}, or 0: its out-ref is the one a
     * read of the arm resolves to ({@link #reads}), it is the only reference input under that out-ref, and its output is at
     * a script whose token map under that script's policy is exactly one instance token, quantity 1 (the read state's
     * identity: #245 r8 C233, {@link TokenNames#exactInstance}, as {@code foreignState} and {@code reads.ak} match it).
     */
    public static int readAt(PlutusData context, int at, RawArm arm) {
        if (arm == null || at < 0 || !(context instanceof ConstrData sc) || sc.fields().size() != 3 || !(sc.fields().get(0) instanceof ConstrData info)
                || info.fields().size() < 2 || !(info.fields().get(1) instanceof ListData refs) || at >= refs.items().size()
                || !(refs.items().get(at) instanceof ConstrData ri) || ri.fields().size() != 2 || !(ri.fields().get(1) instanceof ConstrData o)
                || o.fields().size() != 4) return 0;
        int n = 0;
        for (int i = 0; i < arm.reads().size() && n == 0; i++) if (arm.reads().get(i) != null && same(arm.reads().get(i), ri.fields().get(0))) n = i + 1;
        if (n == 0) return 0;
        for (int i = 0; i < refs.items().size(); i++) {
            if (i != at && refs.items().get(i) instanceof ConstrData r && r.fields().size() == 2 && same(r.fields().get(0), ri.fields().get(0))) return 0;
        }
        byte[] script = scriptHash(o);
        return script != null && TokenNames.exactInstance(o, script) != null ? n : 0;
    }

    public static boolean holdsInstance(ConstrData txOut, byte[] policy) {
        return instanceName(txOut, policy) != null;
    }

    /** Whether a TxOut holds an intent token of {@code policy}: 29 bytes, first 0x49 (ADR-0004). */
    public static boolean holdsIntent(ConstrData txOut, byte[] policy) {
        if (!(txOut.fields().get(1) instanceof MapData v)) return false;
        for (var p : v.entries()) {
            if (p.key() instanceof BytesData k && Arrays.equals(k.value(), policy) && p.value() instanceof MapData ts) {
                for (var t : ts.entries()) {
                    if (t.key() instanceof BytesData n && TokenNames.intent(n.value())) return true;
                }
            }
        }
        return false;
    }

    /** The name of the instance token (32 bytes) of {@code policy} that a TxOut holds, or null. */
    public static byte[] instanceName(ConstrData txOut, byte[] policy) {
        if (!(txOut.fields().get(1) instanceof MapData v)) return null;
        for (var p : v.entries()) {
            if (p.key() instanceof BytesData k && Arrays.equals(k.value(), policy) && p.value() instanceof MapData ts) {
                for (var t : ts.entries()) if (t.key() instanceof BytesData n && TokenNames.instance(n.value())) return n.value();
            }
        }
        return null;
    }

    /**
     * The out-ref of the reference input a read of the instance ({@code Constr 0 [policy, id]}) resolves to, as both
     * validators resolve it: the first at the instance's script address whose token map under its policy is exactly
     * {@code {id: 1}} (#245 r8 C233: {@code foreignState}, {@code reads.ak}; {@link TokenNames#holdsExactly}). An input
     * holding the token twice, or beside another name of the policy, is no read state (and a decoy before the real one is
     * passed over, as the validators pass over it).
     */
    static PlutusData readInput(List<PlutusData> refs, PlutusData instance) {
        if (!(instance instanceof ConstrData fi) || fi.fields().size() != 2 || !(fi.fields().get(0) instanceof BytesData pol)
                || !(fi.fields().get(1) instanceof BytesData id)) return null;
        for (PlutusData r : refs) {
            var c = (ConstrData) r;
            if (!(c.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) continue;
            if (Arrays.equals(scriptHash(o), pol.value()) && TokenNames.holdsExactly(o, pol.value(), id.value())) return c.fields().get(0);
        }
        return null;
    }
}
