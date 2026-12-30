package org.julclang.state.host.conformance;

import com.bloxbean.cardano.client.address.Address;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.File;
import java.math.*;
import java.util.*;
import static java.math.BigInteger.*;
import static org.julclang.state.host.conformance.Cbor.*;
import static org.julclang.state.host.conformance.Ledger.JSON;

/** Protocol 1, D13. Only result is supplied by the host. All other arguments belong to the client. */
public final class ReferenceChecker {
    public static List<String> check(JsonNode vector) { return check(vector, Set.of()); }

    /**
     * Package-private test seam. Each check has a stable site id {@code <code>/<check>} (for example
     * {@code publicationShape/change}); {@code disabled} names codes (every site of the code) or single sites. A site id
     * passed to {@link #enabled} instead names a rule that changes the accounting rather than refusing by itself. The
     * public checker always runs every check.
     */
    static List<String> check(JsonNode vector, Set<String> disabled) {
        try {
            var c = new ReferenceChecker(vector, disabled);
            c.verify();
            return List.copyOf(c.problems);
        } catch (RuntimeException e) {
            return List.of("malformed");
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("expected a verifier input JSON file");
        var result = check(JSON.readTree(new File(args[0])));
        System.out.println(JSON.writeValueAsString(result));
        if (!result.isEmpty()) System.exit(1);
    }

    final JsonNode v, prepared, req, call, anchors, description, x, pp, plan;
    final Ledger ledger;
    final String payer, caller, policy, address, kind;
    final boolean publish, creation, destroy, owned;
    boolean keyed;
    List<String> mapFields = List.of();
    List<String> rewards = List.of();
    boolean mapContract() { return description.required("definitions").has("org.julclang.state.api.MerkleMap"); }
    String reward(String verifier) { return "f" + Integer.toHexString(network) + anchors.at("/"+verifier+"/hash").asText(); }
    final int network;
    final Set<String> disabled, problems = new LinkedHashSet<>();
    final Map<String,BigInteger> consumed = new HashMap<>(), walletIn = new HashMap<>(), targetValue = new HashMap<>();
    final Map<String,BigInteger> minted;
    final List<String> inputs;
    final Set<String> walletRefs = new HashSet<>();
    JsonNode meta, target;
    String spent, token;
    BigInteger deposit = ZERO;

    private ReferenceChecker(JsonNode v, Set<String> disabled) {
        this.v = v;
        this.disabled = disabled;
        prepared = v.required("result").required("prepared");
        req = v.required("request");
        publish = "publish".equals(v.required("method").textValue());
        call = publish ? req : req.required("call");
        payer = call.required("address").textValue();
        network = n(v,"networkId").intValueExact();
        caller = paymentKey(payer);
        require(caller != null);
        anchors = v.required("anchors");
        description = anchors.required("description");
        x = description.required("x-joust");
        policy = anchors.required("policy").textValue();
        address = anchors.required("address").textValue();
        pp = v.required("protocolParams");
        ledger = new Ledger(prepared.required("cbor").textValue());
        plan = ledger.plan;
        inputs = strings(plan.required("inputs"));
        kind = publish ? "publish" : call.required("kind").textValue();
        owned = kind.startsWith("owned");
        creation = Set.of("init","ownedInit","keyedInit").contains(kind);
        destroy = Set.of("destroy","ownedDestroy").contains(kind);

        minted = value(plan.required("mint"));
    }

    void test(String site, boolean ok) {
        if (!ok && enabled(site)) problems.add(site.substring(0, site.indexOf('/')));
    }
    /**
     * One conjunct of a check, {@code <site>#<part>}: true when it holds or is disabled. A disabled part (or an accounting
     * term guarded by {@link #enabled}) is a mutant of the reference for VerifierVectorsTest's mutation test.
     */
    boolean holds(String part, boolean ok) { return ok || !enabled(part); }
    boolean enabled(String site) {
        int slash = site.indexOf('/');
        if (slash <= 0) throw new IllegalStateException("site id without a check name");
        return !disabled.contains(site) && !disabled.contains(site.substring(0, slash));
    }
    private void verify() {
        test("bodyHash/digest", ledger.body.digest(256).equals(prepared.required("txHash").textValue()));
        test("planMismatch/plan", equal(plan, prepared.required("plan")));
        test("planMismatch/validFrom", equal(plan.get("validFrom"),prepared.required("validFrom")));
        test("planMismatch/validTo", equal(plan.get("validTo"),prepared.required("validTo")));
        test("network/client", network >= 0 && network <= 1 && network(payer)==network);
        test("network/body", plan.get("networkId").isNull() || valueOf(network).equals(plan.get("networkId").bigIntegerValue()));
        test("scriptIntegrity/hash",Objects.equals(ledger.scriptIntegrity(pp),plan.get("scriptDataHash").textValue()));
        test("isValid/flag",plan.get("isValid").booleanValue());
        test("auxiliaryData/present", holds("auxiliaryData/present#data",!plan.get("auxiliaryData").booleanValue()) &&
                holds("auxiliaryData/present#hash",plan.get("auxiliaryDataHash").isNull()));
        test("governance/votes", !ledger.b.containsKey(19));
        test("governance/proposals", !ledger.b.containsKey(20));
        test("governance/treasury", !ledger.b.containsKey(21));
        test("governance/donation", !ledger.b.containsKey(22));
        test("notVerifiable/onchain", onchainAnchored());
        if (!classify()) {
            test("notVerifiable/classify", false);
            if (enabled("notVerifiable/classify") || meta==null) return;
        }
        if (!creation && !publish && !keyed) token = policy + call.required(owned ? "object" : "instance").textValue();
        var resolved = v.required("resolved");
        for (var pair : List.of(List.of("inputs","unresolvedInput/spending"),List.of("referenceInputs","unresolvedInput/reference"),
                List.of("collateral","unresolvedInput/collateral"))) {
            String field = pair.get(0), site = pair.get(1);
            for (String ref : strings(plan.required(field))) {
                var u = resolved.path(ref);
                if (!u.isObject() || !ref.equals(u.path("tx_hash").asText()+"#"+u.path("output_index").asText())) {
                    test(site,false);
                    if (!field.equals("referenceInputs")) return; // No independently resolved value to balance.
                }
            }
        }
        inputs(resolved);
        envelope();
        certificates();
        withdrawals();
        if (publish) publication();
        else if (keyed) new KeyedRules(this).check();
        else new CallRules(this).check();
        var balance = new HashMap<>(consumed);
        if (enabled("balance/conserved#mint")) add(balance,minted,1);
        for (var o : plan.required("outputs")) {
            test("network/output",network(o.required("address").asText()) == network);
            var amount = value(o.required("value"));
            test("balance/nonNegative",amount.values().stream().allMatch(n -> n.signum() >= 0));
            add(balance,amount,-1);
        }
        balance.merge("lovelace",(enabled("balance/conserved#fee") ? n(plan,"fee") : ZERO).add(enabled("balance/conserved#deposit") ? deposit : ZERO).negate(),BigInteger::add);
        test("balance/conserved",zero(balance));
    }

    /**
     * ADR-0026 D6 (#230 D57): the snapshot's description and policy are one build. A description with no
     * {@code x-joust.onchain} is JuLC's. Otherwise it names the backend {@code aiken} and the 56-hex hash of the unapplied
     * script, and for a contract without {@code @Params} (whose policy is that script's hash) the anchored contract
     * policy is that hash. A shared verifier's hash is never compared: only the contract's own policy.
     */
    private boolean onchainAnchored() {
        var o = x.get("onchain");
        if (o == null) return true;
        String hash = o.path("scriptHash").isTextual() ? o.path("scriptHash").textValue() : "";
        return holds("notVerifiable/onchain#backend", o.isObject() && "aiken".equals(o.path("backend").textValue())) &&
                holds("notVerifiable/onchain#hash", hash.matches("[0-9a-f]{56}")) &&
                holds("notVerifiable/onchain#policy", x.hasNonNull("params") || hash.equals(policy));
    }

    private boolean classify() {
        boolean knownContract = holds("notVerifiable/classify#contract",description.at("/preamble/title").asText().equals(call.required("contract").asText())) &&
                holds("notVerifiable/classify#params",!x.hasNonNull("params")) &&
                holds("notVerifiable/classify#maps",!mapContract() || anchors.at("/mapVerifier/hash").asText().matches("[0-9a-f]{56}"));
        if (publish) return knownContract;
        if (!"prepare".equals(v.required("method").textValue()) ||
                !Set.of("init","action","destroy","ownedInit","ownedAction","ownedDestroy","keyedInit","keyedAction","keyedRemove","keyedRetire").contains(kind)) return false;
        for (var m : x.required(creation ? "creations" : "actions")) {
            if (kind.equals(m.required("kind").textValue()) && call.required("method").equals(m.required("name"))) meta = m;
        }
        if (meta == null) return false;
        if (mapContract()) {
            var codec = new org.julclang.state.runtime.described.SchemaCodec(description);
            var schema = owned ? codec.definition(meta.required("owned").asText()) : codec.resolve(x.required("state"));
            var names = new ArrayList<String>();
            for (var field : schema.at("/anyOf/0/fields"))
                if (field.path("$ref").asText().equals("#/definitions/org.julclang.state.api.MerkleMap"))
                    names.add(field.required("title").asText());
            mapFields = List.copyOf(names);
        }
        var p = meta.path("policies");
        var recipe = meta.path("recipe");
        boolean keyedInit = kind.equals("init") && !x.path("keyed").isEmpty();
        if (keyedInit || kind.startsWith("keyed")) {
            // A legacy description without the D11 tags and schemas cannot anchor a keyed transaction.
            boolean tagged = !x.path("keyed").isEmpty();
            for (var t : x.path("keyed")) tagged &= t.hasNonNull("typeId") && t.hasNonNull("link");
            keyed = tagged || kind.startsWith("keyed");
            if (!holds("notVerifiable/classify#keyedSchemas",tagged)) return false;
            if (!holds("notVerifiable/classify#keyedService",!meta.path("needsService").asBoolean()) ||
                    !holds("notVerifiable/classify#keyedRemoveCtx",!kind.equals("keyedRemove") || meta.path("ctx").asBoolean())) return false;
        }
        return knownContract &&
                holds("notVerifiable/classify#batched",!p.path("batched").asBoolean()) &&
                holds("notVerifiable/classify#into",!p.path("into").asBoolean()) &&
                holds("notVerifiable/classify#admits",!p.hasNonNull("admits")) &&
                holds("notVerifiable/classify#migrateTo",!p.hasNonNull("migrateTo")) &&
                holds("notVerifiable/classify#receives",!p.path("receives").asBoolean()) &&
                holds("notVerifiable/classify#authorizedBy",p.path("authorizedBy").isEmpty()) &&
                holds("notVerifiable/classify#deposits",!meta.at("/returns/deposits").asBoolean()) &&
                holds("notVerifiable/classify#service",!meta.path("needsService").asBoolean() || recipe.isObject()) &&
                holds("notVerifiable/classify#reads",recipe.path("reads").isEmpty()) &&
                holds("notVerifiable/classify#quorumCreation",!creation || !p.hasNonNull("quorum")) &&
                holds("notVerifiable/classify#verifierAnchor",!meta.at("/returns/sends").asBoolean() || anchors.path("outputVerifier").hasNonNull("hash"));
    }

    private void inputs(JsonNode resolved) {
        for (String ref : inputs) {
            var u = resolved.required(ref);
            String addr = u.required("address").asText();
            var amount = utxoValue(u);
            add(consumed,amount,1);
            if (wallet(addr)) {
                walletRefs.add(ref);
                add(walletIn,amount,1);
            } else if (keyed && address.equals(addr)) {
                // KeyedRules assigns target and predecessor by token, datum and ledger pointer.
            } else if (!keyed && !publish && !creation && spent == null && addr.equals(address) && ONE.equals(amount.get(token))) {
                spent = ref;
                target = u;
                targetValue.putAll(amount);
            } else test("scriptInput/foreign",false);
        }
        if (!publish && !creation && !keyed) test("scriptInput/target",spent != null);
        var scripts = new HashSet<String>();
        var inline = ledger.tx.at(1).fields().get(7);
        if (inline != null) for (var script : inline.set()) {
            byte[] bytes = HEX.parseHex("03"+script.bytes());
            scripts.add(digest(224,bytes,0,bytes.length));
        }
        test("referenceInput/witnessScript",scripts.stream().allMatch(h -> h.equals(policy) || h.equals(anchors.at("/outputVerifier/hash").textValue()) ||
                mapContract() && h.equals(anchors.at("/mapVerifier/hash").textValue())));
        boolean resolvedAll = true;
        for (String ref : strings(plan.required("referenceInputs"))) {
            var u = resolved.path(ref);
            if (!u.isObject()) { resolvedAll = false; continue; }
            String addr = u.required("address").asText();
            String hash = u.path("reference_script_hash").textValue();
            var verifier = anchors.path("outputVerifier");
            boolean holder = address.equals(addr) && policy.equals(hash);
            boolean shared = addr.equals(verifier.path("address").textValue()) && Objects.equals(hash,verifier.path("hash").textValue()) && hash != null;
            var map = anchors.path("mapVerifier");
            shared |= mapContract() && addr.equals(map.path("address").textValue()) && hash != null && hash.equals(map.path("hash").textValue());
            boolean instance = address.equals(addr) && call.hasNonNull("instance") && (!keyed || meta.at("/recipe/shared").asBoolean()) &&
                    ONE.equals(utxoValue(u).get(policy + call.get("instance").asText()));
            test("referenceInput/allowed", holds("referenceInput/allowed#call",!publish) && holds("referenceInput/allowed#pinned",holder || shared || instance));
            if (holder || shared) scripts.add(hash);
        }
        if (!publish && resolvedAll) test("referenceInput/scripts",holds("referenceInput/scripts#policy",scripts.contains(policy)) &&
                holds("referenceInput/scripts#verifier",!usesOutputVerifier() || scripts.contains(anchors.at("/outputVerifier/hash").asText())) &&
                holds("referenceInput/scripts#mapVerifier",mapFields.isEmpty() || scripts.contains(anchors.at("/mapVerifier/hash").asText())));
    }

    private boolean usesOutputVerifier() {
        var ws = ledger.b.get(5);
        if (ws == null) return false;
        for (int i = 0; i < ws.items.size(); i += 2) if (ws.items.get(i).bytes().equals(reward("outputVerifier"))) return true;
        return false;
    }

    private void envelope() {
        var upper = plan.required("validTo");
        var lower = plan.required("validFrom");
        BigInteger now = n(req,"now"), ttl = n(req,"ttlSlots");
        if (keyed) {
            var page = call.path("pageLimits");
            require(page.isMissingNode() || page.isArray() && page.size() == 2 &&
                    page.get(0).isIntegralNumber() && page.get(1).isIntegralNumber());
            BigInteger start = page.isMissingNode() ? valueOf(60) : page.get(0).bigIntegerValue();
            BigInteger validity = page.isMissingNode() ? valueOf(900) : page.get(1).bigIntegerValue();
            BigInteger from = lower.bigIntegerValue(), end = upper.bigIntegerValue();
            test("keyedWindow/bounds", holds("keyedWindow/bounds#present",lower.isIntegralNumber() && upper.isIntegralNumber()) &&
                    holds("keyedWindow/bounds#startAfterNow",from.compareTo(now)>=0) &&
                    holds("keyedWindow/bounds#startWithinLimit",from.compareTo(now.add(start))<=0) &&
                    holds("keyedWindow/bounds#nonempty",end.compareTo(from)>0) &&
                    holds("keyedWindow/bounds#withinTtl",end.compareTo(from.add(ttl))<=0) &&
                    holds("keyedWindow/bounds#withinValidity",end.compareTo(now.add(validity))<=0));
        } else test("upperBound/window",holds("upperBound/window#present",upper.isIntegralNumber()) &&
                holds("upperBound/window#afterNow",upper.bigIntegerValue().compareTo(now)>0) &&
                holds("upperBound/window#withinTtl",upper.bigIntegerValue().compareTo(now.add(ttl))<=0) &&
                holds("upperBound/window#nonempty",lower.isNull() || upper.bigIntegerValue().compareTo(lower.bigIntegerValue())>0));
        if (!keyed && !publish && (meta.path("ctx").asBoolean() || !meta.at("/policies/validBefore").isEmpty() ||
                !meta.at("/policies/validAfter").isEmpty()))
            test("lowerBound/context",holds("lowerBound/context#present",lower.isIntegralNumber()) &&
                    holds("lowerBound/context#notBefore",lower.bigIntegerValue().compareTo(now)>=0));

        var required = strings(plan.required("requiredSigners"));
        var named = new HashSet<>(strings(call.path("cosigners")));
        var allowed = new HashSet<>(named);
        allowed.add(caller);
        boolean quorum = !publish && meta.path("policies").hasNonNull("quorum");
        boolean callerRequired = !publish && (quorum || meta.path("ctx").asBoolean() || !meta.at("/policies/signedBy").isEmpty());
        test("signer/allowed", allowed.containsAll(required));
        test("signer/named", required.containsAll(named));
        test("signer/cosigners", quorum || named.isEmpty());
        test("signer/caller", !callerRequired || required.contains(caller));
        test("signer/form", holds("signer/form#distinct",required.size()==new HashSet<>(required).size()) &&
                holds("signer/form#keyHash",required.stream().allMatch(k -> k.matches("[0-9a-f]{56}"))));
        var witnesses = new HashSet<>(required);
        if (!walletRefs.isEmpty() || !plan.required("collateral").isEmpty()) witnesses.add(caller);
        var claims = strings(prepared.required("signers"));
        test("planMismatch/signers",holds("planMismatch/signers#set",new HashSet<>(claims).equals(witnesses)) &&
                holds("planMismatch/signers#distinct",claims.size()==witnesses.size()));

        BigInteger mem = ZERO, steps = ZERO;
        for (var r : plan.required("redeemers")) {
            mem = mem.add(n(r,"mem"));
            steps = steps.add(n(r,"steps"));
            test("budget/units", holds("budget/units#mem",n(r,"mem").signum()>=0) && holds("budget/units#steps",n(r,"steps").signum()>=0));
        }
        test("budget/total",holds("budget/total#mem",mem.compareTo(n(pp,"max_tx_ex_mem"))<=0) &&
                holds("budget/total#steps",steps.compareTo(n(pp,"max_tx_ex_steps"))<=0));
        var exFee = new BigDecimal(mem).multiply(new BigDecimal(pp.required("price_mem").asText()))
                .add(new BigDecimal(steps).multiply(new BigDecimal(pp.required("price_step").asText())))
                .setScale(0,RoundingMode.CEILING).toBigIntegerExact();
        // Normative (dev-host-1.md rule 3): floor(1.2 x (min_fee_a x (size + 200) + min_fee_b + ceil(execution fee))) + 500,000.
        var cap = n(pp,"min_fee_a").multiply(valueOf(ledger.length+(enabled("fee/derived#sizeMargin") ? 200L : 0L)))
                .add(enabled("fee/derived#minFeeB") ? n(pp,"min_fee_b") : ZERO).add(enabled("fee/derived#executionFee") ? exFee : ZERO)
                .multiply(valueOf(enabled("fee/derived#factor") ? 12 : 10)).divide(TEN).add(valueOf(enabled("fee/derived#margin") ? 500_000 : 0));
        test("fee/sign", n(plan,"fee").signum()>=0);
        test("fee/derived", n(plan,"fee").compareTo(cap)<=0);
        test("fee/max", n(plan,"fee").compareTo(n(v,"maxFee"))<=0);
        collateral();
    }

    private void collateral() {
        var refs = strings(plan.required("collateral"));
        var ret = plan.required("collateralReturn");
        var total = plan.required("totalCollateral");
        if (refs.isEmpty() && ret.isNull() && total.isNull()) {
            test("collateral/none",plan.required("redeemers").isEmpty());
            return;
        }
        test("collateral/present", holds("collateral/present#inputs",!refs.isEmpty()) && holds("collateral/present#return",ret.isObject()) &&
                holds("collateral/present#total",!total.isNull()) && holds("collateral/present#call",!publish));
        if (!ret.isObject() || total.isNull()) return;
        var amounts = new HashMap<String,BigInteger>();
        for (String ref : refs) {
            var u = v.required("resolved").required(ref);
            test("collateral/owner",wallet(u.required("address").asText()));
            add(amounts,utxoValue(u),1);
        }
        String addr = ret.required("address").asText();
        // wallet() also fixes the return's network: the exact payer address, or the caller's enterprise address on it.
        test("collateral/returnAddress",wallet(addr));
        test("collateral/returnClean",clean("collateral/returnClean",ret));
        test("collateral/limit",holds("collateral/limit#nonNegative",n(plan,"totalCollateral").signum()>=0) &&
                holds("collateral/limit#max",n(plan,"totalCollateral").compareTo(valueOf(5_000_000))<=0));
        var returned = value(ret.required("value"));
        test("collateral/returnNonNegative",returned.values().stream().allMatch(n -> n.signum()>=0));
        add(amounts,returned,-1);
        if (enabled("collateral/conserved#total")) amounts.merge("lovelace",n(plan,"totalCollateral").negate(),BigInteger::add);
        test("collateral/conserved",zero(amounts));
    }

    private String prerequisiteKind() { return req.required("prerequisite").asText().split(":",2)[0]; }
    private String prerequisiteHash() { return req.required("prerequisite").asText().split(":",2)[1]; }

    private void certificates() {
        var certs = ledger.set(4);
        boolean registration = publish && Set.of("stakeRegistration","verifier").contains(prerequisiteKind());
        test("certificate/count",certs.size()==(registration ? 1 : 0));
        for (var cert : certs) {
            int k = cert.at(0).uint();
            // Ledger value even for rejected certificates, including explicitly stated deposits and refunds.
            var money = switch (k) {
                case 0,11,12,13 -> k==0 ? n(pp,"key_deposit") : cert.items.getLast().integer();
                case 1 -> n(pp,"key_deposit").negate();
                case 7,16 -> cert.at(2).integer();
                case 8,17 -> cert.at(2).integer().negate();
                default -> ZERO;
            };
            deposit = deposit.add(money);
            if (!registration) continue;
            boolean pure = (k==0 && cert.array().size()==2 || k==7 && cert.array().size()==3);
            test("certificate/shape",holds("certificate/shape#pure",pure) && holds("certificate/shape#credentialForm",cert.at(1).array().size()==2) &&
                    holds("certificate/shape#script",cert.at(1).at(0).uint()==1) && holds("certificate/shape#anchored",cert.at(1).at(1).bytes().equals(prerequisiteHash())));
            if (k==7) test("deposit/registration",money.equals(n(pp,"key_deposit")));
        }
    }
    private void withdrawals() {
        var ws = ledger.b.get(5);
        boolean mapCall = !mapFields.isEmpty();
        if (ws == null) {
            test("mapWithdrawal/withdrawal", holds("mapWithdrawal/withdrawal#present", !mapCall));
            return;
        }
        require(ws.major==5);
        String reward = reward("outputVerifier"), mapReward = mapCall ? reward("mapVerifier") : null;
        // Ledger refuses a reward account named twice, so each verifier withdraws at most once.
        test("withdrawal/allowed",holds("withdrawal/allowed#call",!publish) && holds("withdrawal/allowed#single",ws.items.size()<=(mapCall ? 4 : 2)));
        var accounts = new ArrayList<String>();
        for (int i=0;i<ws.items.size();i+=2) {
            String account = ws.items.get(i).bytes();
            accounts.add(account);
            var coin = ws.items.get(i+1).integer();
            if (!mapCall || account.equals(reward)) {
                test("withdrawal/allowed",holds("withdrawal/allowed#sends",!publish && meta.at("/returns/sends").asBoolean()));
                test("withdrawal/account",account.equals(reward));
                test("withdrawal/amount",coin.signum()==0);
            } else {
                test("mapWithdrawal/withdrawal",holds("mapWithdrawal/withdrawal#account",account.equals(mapReward)));
                test("mapWithdrawal/amount",coin.signum()==0);
            }
            if (enabled("balance/conserved#withdrawals")) consumed.merge("lovelace",coin,BigInteger::add);
        }
        accounts.sort(String::compareTo);
        rewards = List.copyOf(accounts);
        if (mapCall) test("mapWithdrawal/withdrawal",holds("mapWithdrawal/withdrawal#present",accounts.contains(mapReward)));
    }

    private void publication() {
        String kind = prerequisiteKind(), hash = prerequisiteHash();
        var verifier = anchors.path("outputVerifier");
        boolean map = mapContract() && hash.equals(anchors.at("/mapVerifier/hash").textValue());
        if (map) verifier = anchors.required("mapVerifier");
        boolean shared = hash.equals(verifier.path("hash").textValue());
        boolean sends = false, withdraw = false;
        for (String group : List.of("creations","actions","purposes")) for (var m : x.path(group)) {
            sends |= m.at("/returns/sends").asBoolean() || m.at("/returns/deposits").asBoolean() || m.at("/policies/receives").asBoolean();
            withdraw |= "withdraw".equals(m.path("purpose").textValue());
        }
        String language = (shared ? verifier : anchors).required("language").textValue();
        boolean holder = !kind.equals("stakeRegistration");
        boolean registration = !kind.equals("referenceScript");
        test("publicationShape/kind",holds("publicationShape/kind#known",Set.of("stakeRegistration","referenceScript","verifier").contains(kind)) &&
                (shared ? holds("publicationShape/kind#sends",map || sends) : holds("publicationShape/kind#policy",hash.equals(policy)) &&
                        holds("publicationShape/kind#verifierShared",!kind.equals("verifier")) && holds("publicationShape/kind#withdraw",!registration || withdraw)));
        String target = shared ? verifier.required("address").textValue() : address;
        var node = v.required("node");
        if (holder) {
            var present = node.path("scriptsAt").path(target);
            test("publicationPresence/holder",holds("publicationPresence/holder#queried",present.isArray()) && holds("publicationPresence/holder#absent",!strings(present).contains(hash)));
        }
        if (registration) {
            var status = node.path("registrations").path(hash);
            test("publicationPresence/registration",status.isBoolean() && !status.booleanValue() || !kind.equals("verifier") && status.isTextual() && status.asText().equals("unknown"));
        }
        test("mint/publication",minted.isEmpty());
        test("redeemer/publication",plan.required("redeemers").isEmpty());
        int count = 0;
        for (int i=0;i<ledger.outputs.size();i++) {
            var o = plan.required("outputs").get(i);
            if (!o.required("hasScript").asBoolean()) {
                test("publicationShape/change",holds("publicationShape/change#payer",payer.equals(o.required("address").asText())) && clean("publicationShape/change",o));
                continue;
            }
            count++;
            var raw = ledger.outputs.get(i);
            var script = Cbor.read(HEX.parseHex(raw.fields().get(3).tagged(24).bytes()));
            require(script.array().size()==2);
            String bytes = script.at(1).bytes();
            var prefixed = HEX.parseHex("03"+bytes);
            test("publicationShape/holder",holds("publicationShape/holder#target",target.equals(o.required("address").asText())) &&
                    holds("publicationShape/holder#anchoredLanguage","PlutusScriptV3".equals(language)) && holds("publicationShape/holder#language",script.at(0).uint()==3) &&
                    holds("publicationShape/holder#hash",digest(224,prefixed,0,prefixed.length).equals(hash)) &&
                    holds("publicationShape/holder#datum",o.get("datum").isNull()) && holds("publicationShape/holder#datumHash",o.get("datumHash").isNull()) &&
                    holds("publicationShape/holder#lovelaceOnly",o.required("value").size()==1));
            var holderCoin = n(o.required("value"),"lovelace");
            var min = n(pp,"coins_per_utxo_size").multiply(valueOf(160L + raw.end - raw.start));
            test("holderLovelace/range",holds("holderLovelace/range#min",holderCoin.compareTo(min)>=0) &&
                    holds("holderLovelace/range#max",holderCoin.compareTo(min.add(valueOf(1_000_000)))<=0));
        }
        test("publicationShape/count",count==(holder ? 1 : 0));
        // With wallet-only inputs and payer-only change, conservation bounds loss by the fee, checked holder and deposit.
    }

    /** The payer's exact address, or the caller's payment key in an enterprise address on the selected network. */
    boolean wallet(String addr) {
        return payer.equals(addr) || holds("wallet/address#key",caller.equals(paymentKey(addr))) &&
                holds("wallet/address#enterprise",(addressBytes(addr)[0]>>>4 & 15)==6) && holds("wallet/address#network",network(addr)==network);
    }
    boolean clean(String site,JsonNode o) {
        return holds(site+"#datum",o.get("datum").isNull()) && holds(site+"#datumHash",o.get("datumHash").isNull()) &&
                holds(site+"#script",!o.get("hasScript").booleanValue());
    }
    static byte[] addressBytes(String addr) { return new Address(addr).getBytes(); }
    static int network(String addr) { return addressBytes(addr)[0]&15; }
    static String paymentKey(String addr) {
        byte[] b = addressBytes(addr);
        return switch ((b[0]&255)>>>4) { case 0,2,4,6 -> HEX.formatHex(b,1,29); default -> null; };
    }
    static List<String> strings(JsonNode array) {
        if (!array.isMissingNode()) require(array.isArray());
        var result = new ArrayList<String>();
        array.forEach(s -> { require(s.isTextual()); result.add(s.textValue()); });
        return result;
    }
    static BigInteger n(JsonNode obj,String field) { return new BigInteger(obj.required(field).asText()); }
    static boolean equal(JsonNode a,JsonNode b) {
        return a.equals((u,w) -> u.isIntegralNumber() && w.isIntegralNumber() ?
                u.bigIntegerValue().compareTo(w.bigIntegerValue()) : u.equals(w) ? 0 : 1,b);
    }
    static Map<String,BigInteger> utxoValue(JsonNode u) {
        var result = new HashMap<String,BigInteger>();
        for (var a : u.required("amount")) result.merge(a.required("unit").asText().replace(".",""),n(a,"quantity"),BigInteger::add);
        return result;
    }
    static Map<String,BigInteger> value(JsonNode value) {
        var result = new HashMap<String,BigInteger>();
        value.fields().forEachRemaining(e -> result.put(e.getKey(),new BigInteger(e.getValue().asText())));
        return result;
    }
    static void add(Map<String,BigInteger> into,Map<String,BigInteger> from,int sign) {
        from.forEach((k,q) -> into.merge(k,sign==1 ? q : q.negate(),BigInteger::add));
    }
    static boolean zero(Map<String,BigInteger> value) { return value.values().stream().allMatch(q -> q.signum()==0); }
}
