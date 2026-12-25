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
 *   -1 when none: no position); {@code batch}: the batch arm ({@code x-joust.intents.batch}), whose inputs hold intents;</li>
 *   <li>{@code migrated}: a migrate's prior instance (kind {@code migrate}): the redeemer's {@code seed} out-ref, when the
 *   input it names is a state UTxO of the previous version as JuLC's {@code adopt} reads it: at the script address of the
 *   policy the migrate's read names ({@code recipe.reads[0].params}, a policy's bytes), holding exactly one token of that
 *   policy, of 32 bytes and quantity 1; null otherwise. {@code migratedAt}: that input's index, the last input under the
 *   seed's out-ref as {@code spentOutput} and Aiken's {@code purposes.spent_output} take it (#253 r5 C192); -1 with none;</li>
 *   <li>{@code sharedAt}: the reference input the arm's shared state is read from, as JuLC's {@code sharedState} and
 *   Aiken's {@code objects.shared_state} select it (#253 r5 C196): the first holding exactly one token of the instance
 *   (a shared owned call: the spent object's {@code Holding} field 0; a creation: the redeemer's {@code instance}) under
 *   the own policy, at the state address ({@code x-joust.stakeSelf}: staked to the own script, else no stake credential);
 *   -1 with none;</li>
 *   <li>{@code spentKind}, {@code holdingTag} (#253 r7 C-kind): the state the arm's call spends ({@link #spentKind}): "own
 *   state" (the instance), "Holding" (an owned object; {@code holdingTag} its type's {@code Holding_<Type>} constructor
 *   where the contract has several, else -1), or null (no own state's position at the spent input).</li>
 * </ul>
 * {@link #NONE}: an arm with no read, governor or registry (nothing classifies on it).
 */
public record RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                     boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                     boolean creation, boolean batch, int instanceField, PlutusData migrated, int migratedAt, int sharedAt,
                     String spentKind, int holdingTag, int intoAt) {

    /** #253 r7 C340: an arm with no resolved move destination ({@code intoAt} -1). */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                  boolean creation, boolean batch, int instanceField, PlutusData migrated, int migratedAt, int sharedAt,
                  String spentKind, int holdingTag) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, creation, batch,
                instanceField, migrated, migratedAt, sharedAt, spentKind, holdingTag, -1);
    }

    /**
     * #253 r7 C-kind: an arm with no spent kind ({@code spentKind} null: no own state's position at its spent input). The
     * description-built arm ({@link #of}) has the kind its call's {@code kind} names, {@link #withSpent} sets one.
     */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                  boolean creation, boolean batch, int instanceField, PlutusData migrated, int migratedAt, int sharedAt) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, creation, batch,
                instanceField, migrated, migratedAt, sharedAt, null, -1);
    }

    /** This arm with the spent kind {@code kind} ("own state", "Holding" or null) and the Holding's tag ({@code -1}: any, one owned type). */
    public RawArm withSpent(String kind, int tag) {
        return new RawArm(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into,
                creation, batch, instanceField, migrated, migratedAt, sharedAt, kind, tag, intoAt);
    }

    public static final RawArm NONE = new RawArm(null, List.of(), List.of(), null, false, false, false, null, -1, false, false, false, false, -1, null);

    /** An arm with no selected prior input or shared state (the positions {@code migratedAt}, {@code sharedAt}: none). */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                  boolean creation, boolean batch, int instanceField, PlutusData migrated) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, creation, batch,
                instanceField, migrated, -1, -1);
    }

    /** An arm that adopts no prior instance. */
    public RawArm(String word, List<PlutusData> reads, List<PlutusData> governors, PlutusData outputVerifier, boolean sends,
                  boolean depositsOut, boolean receives, PlutusData ownRef, int continuing, boolean shared, boolean into,
                  boolean creation, boolean batch, int instanceField) {
        this(word, reads, governors, outputVerifier, sends, depositsOut, receives, ownRef, continuing, shared, into, creation, batch, instanceField, null);
    }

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
        // #253 r5 (the coordinator's ruling): a purpose handler's Unit redeemer is never decoded, so a context with any
        // redeemer runs it: its arm is the purpose's handler when the description has exactly one for the purpose, Unit.
        if (index == null && purpose >= 2 && description != null) {
            String dp = purpose == 3 ? "publish" : pw;
            JsonNode only = null;
            int handlers = 0;
            for (JsonNode h : description.path("x-joust").path("purposes")) {
                if (!h.path("redeemer").path("purpose").asText().equals(dp)) continue;
                handlers++;
                only = h;
            }
            if (handlers == 1 && "Unit".equals(only.path("redeemer").path("constructor").asText())) {
                word = pw + only.path("redeemer").path("index").asInt();
            }
        }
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
            // #253 r7 C-kind: the batch arm's spent kind (the instance); any other unresolved constructor: none.
            String[] spent = purpose == 1 ? spentKind(x, pw, index) : null;
            return new RawArm(word, List.of(), List.of(), ov, false, false, false, ownRef, -1, false, false, false, batch, -1, null, -1, -1,
                    spent == null ? null : spent[0], spent == null ? -1 : Integer.parseInt(spent[1]));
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
        boolean shared = pol.path("shared").asBoolean();
        // #253 r5 C196: the shared state's reference input, as both validators select it: the instance the held object names
        // (a shared spend: the own input's Holding, field 0) or the creation's redeemer names, under the own policy.
        boolean staked = x.path("stakeSelf").asBoolean();
        int sharedAt = -1;
        if (shared && purpose == 1 && ownHash != null && field(own, 0) instanceof BytesData held) {
            sharedAt = sharedStateAt(refs, ownHash, held.value(), staked);
        } else if (creation && si.fields().get(0) instanceof BytesData mintPolicy
                && field(sc.fields().get(1), instanceField) instanceof BytesData named) {
            sharedAt = sharedStateAt(refs, mintPolicy.value(), named.value(), staked);
        }
        int migratedAt = migratedAt(description, x, call, params, ins, sc.fields().get(1));
        PlutusData migrated = migratedAt < 0 ? null : ((ConstrData) ins.get(migratedAt)).fields().get(0);
        String[] spent = purpose == 1 ? spentKind(x, pw, index) : null;
        int intoAt = purpose == 1 ? destinationAt(x, call, context, staked) : -1;
        return new RawArm(word, reads, governors, ov, ret.path("sends").asBoolean(), ret.path("deposits").asBoolean(),
                pol.path("receives").asBoolean(), ownRef, continuing, shared, pol.path("into").asBoolean(),
                creation, false, creation ? instanceField : -1, migrated, migratedAt, sharedAt,
                spent == null ? null : spent[0], spent == null ? -1 : Integer.parseInt(spent[1]), intoAt);
    }

    /**
     * #253 r7 C-kind (the coordinator's ruling): the kind of the state a spend arm's call spends, by the description's calls
     * under the redeemer's purpose and constructor index ({@code x-joust.actions[].redeemer}, never the name), as
     * DescriptionWriter.action writes them: {@code action} and {@code destroy} the instance ("own state"),
     * {@code ownedAction} and {@code ownedDestroy} an owned object ("Holding"), with its type's tag where the contract's
     * Holding is sealed over several types ({@code x-joust.owned[].multi}: {@code Holding_<Type>}'s constructor), else
     * {@code -1}; a move (an {@code ownedAction} with {@code policies.into}) is an owned call (#253 r7 C339, the
     * coordinator's reversal). Any other kind (keyed calls, intents), a constructor no call or calls of different kinds
     * resolve to, or a Holding whose type the description does not resolve: null (no own state's position).
     */
    static String[] spentKind(JsonNode x, String pw, BigInteger index) {
        if (x == null || index == null) return null;
        java.util.Set<String> kinds = new java.util.HashSet<>(), types = new java.util.HashSet<>();
        int calls = 0;
        for (String group : List.of("creations", "actions", "views")) {
            for (JsonNode a : x.path(group)) {
                JsonNode rd = a.path("redeemer");
                if (!rd.path("purpose").asText().equals(pw) || !rd.path("index").asText().equals(index.toString())) continue;
                calls++;
                // #253 r7 C339 (the coordinator's reversal of the move exclusion): a move (an ownedAction with
                // policies.into) spends its object's Holding like any owned call: its kind is the Holding, the destination
                // is resolved apart (intoAt, C340).
                String k = switch (a.path("kind").asText()) {
                    case "action", "destroy" -> "own state";
                    case "ownedAction", "ownedDestroy" -> "Holding";
                    default -> "none";
                };
                kinds.add(k);
                if (k.equals("Holding")) types.add(a.path("owned").asText());
            }
        }
        // #253 r7 C-kind (the batch arm, the coordinator's ruling): the spend constructor x-joust.intents.batch names
        // (constructor "Batch"), with no call under its index, spends the instance: both validators' Batch arm checks the
        // instance token and decodes the state (ValidatorGenerator's isInstanceToken(id); AikenValidatorGenerator's
        // instance.is_instance_token(id), then `expect current: State`). A call under the same index: no kind. InBatch,
        // CancelIntent and the intent calls: none (they resolve to no call and are not the batch's index).
        JsonNode batch = x.path("intents").path("batch");
        if (pw.equals("spend") && batch.isObject() && batch.path("index").asText().equals(index.toString())) {
            return calls == 0 && batch.path("constructor").asText().equals("Batch") ? new String[]{"own state", "-1"} : null;
        }
        if (calls == 0 || kinds.size() != 1 || kinds.contains("none")) return null;
        String kind = kinds.iterator().next();
        if (kind.equals("own state")) return new String[]{kind, "-1"};
        if (types.size() != 1) return null;
        String type = types.iterator().next();
        JsonNode match = null;
        int owned = 0;
        for (JsonNode t : x.path("owned")) {
            owned++;
            if (t.path("type").asText().equals(type)) match = t;
        }
        if (match == null || !match.path("tag").canConvertToInt()) return null;
        if (match.path("multi").asBoolean()) return new String[]{kind, String.valueOf(match.path("tag").asInt())};
        return owned == 1 ? new String[]{kind, "-1"} : null;
    }

    /**
     * #253 r7 C340: the input a move's arm reads as its destination, exactly as both validators select it
     * (ValidatorGenerator's {@code admittedBy_<T>(tx, policy, r.into(), id)}, Aiken's {@code objects.admitted_by}): the first
     * input holding exactly one {@code into} token (the redeemer's field 0) under the own policy
     * ({@code ValuesLib.assetOf} / {@code ledger_quantity}: the first entry of each key) at the state address
     * ({@code x-joust.stakeSelf}: staked to the own script), whose spend redeemer (the first under its out-ref in the
     * redeemer map) is an {@code @Admits} action for the moved type ({@code policies.admits}) naming the moved object (its
     * field 0: the spent input's one own-policy token, {@code id}). -1 for a call that is no move, or with none.
     */
    static int destinationAt(JsonNode x, JsonNode call, PlutusData context, boolean staked) {
        if (x == null || call == null || !call.path("policies").path("into").asBoolean(false)) return -1;
        var sc = (ConstrData) context;
        var info = (ConstrData) sc.fields().get(0);
        int spent = spentAt(context);
        if (spent < 0 || info.fields().size() <= 9 || !(info.fields().get(9) instanceof MapData redeemers)) return -1;
        List<PlutusData> ins = ((ListData) info.fields().get(0)).items();
        var so = (ConstrData) ((ConstrData) ins.get(spent)).fields().get(1);
        byte[] policy = scriptHash(so);
        byte[] object = policy == null ? null : singleToken(so, policy);
        if (object == null || !TokenNames.object(object)) return -1;
        if (!(sc.fields().get(1) instanceof ConstrData r) || r.fields().isEmpty() || !(r.fields().get(0) instanceof BytesData into)) return -1;
        // The admit constructors for the moved type (ValidatorGenerator: an @Admits bound to that owned type).
        String type = call.path("owned").asText();
        var tags = new java.util.HashSet<BigInteger>();
        for (JsonNode a : x.path("actions")) {
            String admits = a.path("policies").path("admits").asText("");
            if (admits.isEmpty() || a.path("policies").path("admits").isNull() || !a.path("redeemer").path("purpose").asText().equals("spend")) continue;
            if (type.equals(admits) || type.endsWith("." + admits)) tags.add(new BigInteger(a.path("redeemer").path("index").asText()));
        }
        if (tags.isEmpty()) return -1;
        for (int i = 0; i < ins.size(); i++) {
            var in = (ConstrData) ins.get(i);
            var o = (ConstrData) in.fields().get(1);
            if (!quantity(o, policy, into.value()).equals(BigInteger.ONE)) continue;
            Boolean address = stateAddress(o, policy, staked);
            if (address == null) return -1;   // both validators fail on this input's address: no destination, no position
            if (!address) continue;
            PlutusData spending = PlutusData.constr(1, in.fields().get(0));
            PlutusData rd = null;
            for (var e : redeemers.entries()) {
                if (RawTranslation.same(e.key(), spending)) {
                    rd = e.value();
                    break;
                }
            }
            if (rd instanceof ConstrData c && tags.contains(c.constructorTag()) && !c.fields().isEmpty()
                    && c.fields().get(0) instanceof BytesData named && Arrays.equals(named.value(), object)) return i;
        }
        return -1;
    }

    /** The one token of {@code policy} a TxOut holds (its first entry for the policy: exactly one name, quantity 1), or null. */
    static byte[] singleToken(ConstrData txOut, byte[] policy) {
        if (txOut.fields().size() < 2 || !(txOut.fields().get(1) instanceof MapData v)) return null;
        for (var p : v.entries()) {
            if (p.key() instanceof BytesData k && Arrays.equals(k.value(), policy)) {
                if (!(p.value() instanceof MapData ts) || ts.entries().size() != 1) return null;
                var t = ts.entries().get(0);
                return t.key() instanceof BytesData n && t.value() instanceof PlutusData.IntData q && q.value().equals(BigInteger.ONE) ? n.value() : null;
            }
        }
        return null;
    }

    /**
     * #253 r5 C196: the index of the reference input JuLC's {@code sharedState(tx, policy, instance)} (and Aiken's
     * {@code objects.shared_state}) reads: the first holding exactly one {@code instance} token of {@code policy}
     * ({@code ValuesLib.assetOf}: the first entry of the policy, the first of the name) at the state address; -1 when the
     * instance is not 32 bytes or no reference input holds it.
     */
    static int sharedStateAt(List<PlutusData> refs, byte[] policy, byte[] instance, boolean staked) {
        if (instance.length != 32) return -1;
        for (int i = 0; i < refs.size(); i++) {
            var o = (ConstrData) ((ConstrData) refs.get(i)).fields().get(1);
            if (!quantity(o, policy, instance).equals(BigInteger.ONE)) continue;
            Boolean address = stateAddress(o, policy, staked);
            if (address == null) return -1;   // both validators fail on this reference input's address
            if (address) return i;
        }
        return -1;
    }

    /**
     * #253 r8 C343: ValidatorGenerator's {@code isStateAddress} as its accessors read the address, and Aiken's
     * {@code instance.is_state_address_of} as they read it: the address's fields by position (its constructor tag and
     * fields after the second unread); the payment credential's constructor (0 or 1, else both fail) and its first field
     * (bytes, else both fail; fields after it unread), the script {@code policy} under constructor 1; then the stake
     * credential: unstaked, its constructor 1 (None; its fields unread); staked (stakeSelf), compared as data exactly with
     * {@code Some(StakingHash(ScriptCredential(policy)))}. TRUE or FALSE as both validators decide it, null where both
     * fail on it (no input is selected past it).
     */
    static Boolean stateAddress(ConstrData txOut, byte[] policy, boolean staked) {
        if (txOut.fields().isEmpty() || !(txOut.fields().get(0) instanceof ConstrData a) || a.fields().size() < 2
                || !(a.fields().get(0) instanceof ConstrData cred)) return null;
        BigInteger tag = cred.constructorTag();
        if (!(tag.signum() == 0 || tag.equals(BigInteger.ONE)) || cred.fields().isEmpty() || !(cred.fields().get(0) instanceof BytesData hash)) return null;
        if (!tag.equals(BigInteger.ONE) || !Arrays.equals(hash.value(), policy)) return Boolean.FALSE;
        PlutusData stake = a.fields().get(1);
        if (staked) {
            PlutusData expected = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(policy))));
            return RawTranslation.same(stake, expected);
        }
        if (!(stake instanceof ConstrData st)) return null;   // FstPair(UnConstrData(x)) fails on data that is no constructor
        return st.constructorTag().equals(BigInteger.ONE);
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
        return RawTranslation.same(a, b);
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
            if (ins.items().get(i) instanceof ConstrData in && in.fields().size() == 2 && RawTranslation.same(in.fields().get(0), si.fields().get(0))) at = i;
        }
        return at;
    }


    /**
     * #253 r6 C215 (shared by both datum families and both legs): "own state" or "Holding": the own-policy tokens of {@code o} are exactly one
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
     * #253 r6 C215: the own state's datum position of a spend's context, by both datum families: input {@code at} is the
     * spent input as resolved ({@link #spentAt}), its output at a script, holding the own state's token by its own script's
     * policy ({@link #ownTokenKind}); the kind, or null.
     */
    public static String ownStateAt(PlutusData context, int at, LedgerShape.Mintable kinds, RawArm arm) {
        if (at < 0 || at != spentAt(context)) return null;
        var info = (ConstrData) ((ConstrData) context).fields().get(0);
        var in = (ConstrData) ((ListData) info.fields().get(0)).items().get(at);
        if (!(in.fields().get(1) instanceof ConstrData o) || o.fields().size() != 4) return null;
        return ownKind(o, kinds, arm);
    }

    /**
     * #253 r7 C-kind: {@code o}'s own-state kind ({@link #ownTokenKind}) where it is {@code arm}'s spent kind
     * ({@link #spentKind}), and for a Holding of several types, its inline datum under the arm's type's tag; else null.
     */
    public static String ownKind(ConstrData o, LedgerShape.Mintable kinds, RawArm arm) {
        if (arm == null || arm.spentKind() == null) return null;
        String kind = ownTokenKind(o, scriptHash(o), kinds);
        if (kind == null || !kind.equals(arm.spentKind())) return null;
        if (kind.equals("Holding") && arm.holdingTag() >= 0
                && !(inline(o) instanceof ConstrData d && d.constructorTag().equals(BigInteger.valueOf(arm.holdingTag())))) return null;
        return kind;
    }

    /**
     * #245 r7 C231: whether {@code edited} is {@code base} with only the inline state payload of entry {@code at} of the
     * tx info's list {@code list} (0: the inputs, 1: the reference inputs) changed. That entry's resolved datum is an
     * {@code InlineDatum} (constructor 2, one field) in both, the payloads differ, and nothing else in the context differs,
     * save (#253 r8, F66) a spend's script info datum argument where the base's is that payload and the entry is the spent
     * input: there it must be {@code Some} of the edited payload (an unchanged argument is off-ledger, reason (c)). An edit of the {@code OutputDatum} wrapper (its constructor, a datum hash, its field count) is never one:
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
        // #253 r8 (ADR-0026 r37 F66): the spent input (as both validators resolve it) whose payload a spend's datum argument
        // is: only with the argument edited alike (Some of the edited payload), as the ledger builds it. Its payload edited
        // alone leaves the argument unequal to its datum: off-ledger by rule 8's reason (c), never a position.
        // #253 r9 C363: the spent input's identity decides first, and its branch never falls through to the input-only
        // comparison: the base's argument must be Some of the base's payload and the edited one Some of the edited payload
        // (an argument that happens to equal the edited payload in the base is not "the same edit at both places").
        if (list == 0 && at == spentAt(base)) {
            if (!(sc.fields().get(2) instanceof ConstrData p) || !p.constructorTag().equals(BigInteger.ONE) || p.fields().size() != 2
                    || !(p.fields().get(1) instanceof ConstrData sd) || sd.constructorTag().signum() != 0 || sd.fields().size() != 1
                    || !same(sd.fields().get(0), payload)) return false;
            var purpose = new ConstrData(p.constructorTag(), List.of(p.fields().get(0), new ConstrData(sd.constructorTag(), List.of(edit))));
            return same(new ConstrData(sc.constructorTag(), List.of(rebuilt, sc.fields().get(1), purpose)), edited);
        }
        return same(new ConstrData(sc.constructorTag(), List.of(rebuilt, sc.fields().get(1), sc.fields().get(2))), edited);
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
     * #253 (D12 class 2, a migrate's prior state): the adopted instance's input, named by the redeemer's seed; or null. As
     * JuLC's {@code adopt} (ValidatorGenerator.adoptMethod: {@code spentOutput(tx.inputs(), a.seed())}, {@code priorOk}):
     * the params field the read names is the previous version's policy ({@code byte[] previous}); the seed's input is at
     * that script's address and holds exactly one token of it, 32 bytes, quantity 1 ({@code instanceIdOf}).
     */
    static int migratedAt(JsonNode description, JsonNode x, JsonNode call, PlutusData params, List<PlutusData> ins, PlutusData redeemer) {
        if (!call.path("kind").asText().equals("migrate") || call.path("recipe").path("reads").size() != 1) return -1;
        if (!(field(params, fieldIndex(description, x.path("params"), call.path("recipe").path("reads").get(0).path("params").asText()))
                instanceof BytesData previous)) return -1;
        int seed = -1, k = 0;
        for (JsonNode f : call.path("recipe").path("redeemerFields")) {
            if (f.asText().equals("seed")) seed = k;
            k++;
        }
        if (seed < 0 || !(redeemer instanceof ConstrData r) || r.fields().size() <= seed) return -1;
        PlutusData ref = r.fields().get(seed);
        // #253 r5 C192: the last input under the seed's out-ref, as spentOutput's loop (each match overwrites hit) and
        // Aiken's spent_output take it; that input alone is validated and is the position.
        int last = -1;
        for (int i = 0; i < ins.size(); i++) if (((ConstrData) ins.get(i)).fields().get(0).equals(ref)) last = i;
        if (last < 0) return -1;
        var o = (ConstrData) ((ConstrData) ins.get(last)).fields().get(1);
        return Arrays.equals(priorScriptHash(o), previous.value()) && holdsOnlyInstance(o, previous.value()) ? last : -1;
    }

    /**
     * #253 r7 (2b, the coordinator's ruling): the prior's payment script hash as both validators read it at the adoption
     * (JuLC's {@code AddressLib.credentialHash}: the credential's tag picks the arm, a ScriptCredential's field 0 is the
     * hash as bytes, extra fields are not read; Aiken's priorOk accepts the same shapes:
     * AikenMigrationEvaluationTest.credentialsOfEveryShape's "priorOk script, extra field"). A key credential, another tag,
     * or a hash that is not bytes: null. {@link #scriptHash} (exactly one field) stays every other position's reading.
     */
    static byte[] priorScriptHash(ConstrData txOut) {
        if (txOut.fields().isEmpty() || !(txOut.fields().get(0) instanceof ConstrData a) || a.fields().isEmpty()
                || !(a.fields().get(0) instanceof ConstrData pc) || !pc.constructorTag().equals(BigInteger.ONE) || pc.fields().isEmpty()
                || !(pc.fields().get(0) instanceof BytesData h)) return null;
        return h.value();
    }

    /**
     * Whether a TxOut's value holds exactly one token of {@code policy} (its first entry for it), 32 bytes, quantity 1
     * ({@link TokenNames#exactInstance}, the read state's identity too: #245 r8).
     */
    static boolean holdsOnlyInstance(ConstrData txOut, byte[] policy) {
        return TokenNames.exactInstance(txOut, policy) != null;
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
