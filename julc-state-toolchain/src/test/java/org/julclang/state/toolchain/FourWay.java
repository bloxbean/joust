package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import com.bloxbean.cardano.client.plutus.spec.ConstrPlutusData;
import com.bloxbean.cardano.client.plutus.spec.PlutusData;
import org.julclang.core.types.JulcList;
import org.julclang.core.types.JulcMap;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.MapEntry;
import org.julclang.state.api.MerkleMap;
import org.julclang.state.api.MerkleMaps;
import org.julclang.state.api.Payout;
import org.julclang.state.api.Payouts;
import org.julclang.state.api.RequireException;
import org.julclang.state.api.mpf.Mpf;
import org.julclang.state.dsl.v2.Interpreter;
import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.MapV;
import org.julclang.state.dsl.v2.Interpreter.Opt;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.AddrV;
import org.julclang.state.dsl.v2.Interpreter.CredV;
import org.julclang.state.dsl.v2.Interpreter.FundsV;
import org.julclang.state.dsl.v2.Interpreter.StakeHash;
import org.julclang.state.dsl.v2.Interpreter.StakePtr;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.julclang.state.dsl.v2.Interpreter.InstV;
import org.julclang.state.dsl.v2.Interpreter.DepositV;
import org.julclang.state.dsl.v2.Interpreter.DepositOut;
import org.julclang.state.api.Deposit;
import org.julclang.state.api.DepositClaim;
import org.julclang.state.api.ForeignInstance;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.StakingCredential;
import org.julclang.ledger.Value;
import org.julclang.state.api.Assets;
import org.julclang.state.api.Funds;
import org.julclang.state.api.Send;
import org.julclang.state.runtime.Transition;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.runtime.InMemoryNodeStore;
import org.julclang.state.runtime.MerkleSupport;
import org.julclang.state.testkit.StateHarness;
import org.julclang.stdlib.Builtins;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static org.julclang.state.toolchain.TransitionParityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * J3's four legs for one {@code .jsc} 2 contract (ADR-0018 §9): the reference interpreter over the checked IR (the
 * independent oracle), the generated Java on the JVM (Gradle's build of examples/dsl), the UPLC transition program (the
 * npm toolchain's build, as the engine runs it) and the validator on-chain ({@link StateHarness}: the interpreter's
 * outcome must be accepted, a refusal rejected). Values cross between the legs as data, encoded as the runtime does.
 * <p>
 * BigMap contracts (M1a): the interpreter's map is its contents; the JVM's a MerkleMap over a node store. A state crosses
 * as the runtime stores it (each map's root of its contents, no reads or writes), so the JVM's next state, prepared
 * as the runtime prepares it ({@link MerkleSupport}), must equal the interpreter's byte for byte. The transition
 * program reads keys by discovery rounds (ADR-0015 D3) and must give exactly the JVM's result on the same proven reads;
 * the validator gets the map witnesses the runtime builds.
 */
final class FourWay {

    /** blake2b from cardano-client-lib, independent of JuLC's crypto binding. */
    static final Interpreter.Hashes HASHES = (name, in) -> switch (name) {
        case "blake2b_224" -> Blake2bUtil.blake2bHash224(in);
        case "blake2b_256" -> Blake2bUtil.blake2bHash256(in);
        default -> Interpreter.JDK_HASHES.hash(name, in);
    };

    static final String PKG = "org.julclang.state.examples.dsl";

    /** The package of the generated classes, and the class loader that holds them (examples/dsl's: {@link #PKG}). */
    final String pkg;
    final ClassLoader loader;

    /** A class of the contract's build, by binary name, from {@link #loader}. */
    Class<?> load(String binaryName) throws ClassNotFoundException {
        return Class.forName(binaryName, true, loader);
    }
    static final HexFormat HEX = HexFormat.of();
    static final int ROUND_LIMIT = 8;

    final String name;
    final Class<?> cls;
    final Class<?> stateClass;
    final Interpreter interp;
    final Map<String, String> transitions;
    /** The validator's harness; {@link #useScript} replaces it with another build of the contract (a mutant). */
    StateHarness<Object> harness;
    final LinkedHashMap<String, Boolean> bigMaps;
    final InMemoryNodeStore store = new InMemoryNodeStore();
    /** Each root this harness built, with its contents (key hex → stored bytes), for the transition leg's reads. */
    final Map<String, Map<String, byte[]>> contents = new LinkedHashMap<>();
    /** The checked IR as exported (ADR-0018 D15), for the JavaScript leg ({@link JsLeg}). */
    final String irJson;
    /** The lowering's message map ({@code .jscmap.json}), for an arm's check inventory (#245 r5 C123). */
    final String sourceMapJson;
    /** The JuLC program's strings (what it can trace), once ({@link org.julclang.state.testkit.RawI8#strings}). */
    private java.util.Set<String> programStrings;

    private java.util.Map<String, java.util.Set<String>> paramsEntryKeys;

    /** #253 r7 C-params: the Aiken backend's params entry keys by arm, from the exported IR, once. */
    synchronized java.util.Map<String, java.util.Set<String>> paramsEntryKeys() {
        if (paramsEntryKeys == null) paramsEntryKeys = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryKeys(irJson);
        return paramsEntryKeys;
    }

    private java.util.Map<String, java.util.List<String>> paramsEntryPlan;

    /** #253 r8 C345: the Aiken backend's params entry-check steps by arm (AikenEmitter.paramsEntryPlan), from the exported IR, once. */
    synchronized java.util.Map<String, java.util.List<String>> paramsEntryPlan() {
        if (paramsEntryPlan == null) paramsEntryPlan = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryPlan(irJson);
        return paramsEntryPlan;
    }

    /**
     * #253 r8 C345 (3): whether this program's Aiken transitions modules are byte-identical between its default and its
     * traced build (null: identical; else the difference), set where its Aiken leg is built ({@link GeneratedContracts});
     * unset (never compared): a params refusal is judged at no position.
     */
    volatile String aikenTransitionsDifference = "the transitions of the default and the traced build were not compared";

    synchronized java.util.Set<String> programStrings() {
        if (programStrings == null) programStrings = org.julclang.state.testkit.RawI8.strings(harness.program());
        return programStrings;
    }
    /** Every call {@link #check} made, with the outcome the four legs agreed on, for the JavaScript leg. */
    final List<JsLeg.Call> jsCalls = new ArrayList<>();
    int calls, refusals, validatorRuns, rounds, batchRuns, mutantsRejected, attacksRejected, modifierRefusals;
    /** M3c: refusals of a migration's half (migrate:to, migrate:from) and of its adopted state (input:old). */
    int migrateRefusals;
    StateHarness.Verdict lastVerdict;

    /** The {@code .jsc} libraries' classes the program imports (ADR-0018 D9, M4): their records and variants are theirs. */
    final List<String> libraries = new ArrayList<>();
    /**
     * ADR-0018 D9 (M4b): whether a call is first answered by the reference interpreters. A call into a {@code java:}
     * library has no answer there (no reference semantics; its library is certified, with per-function JVM-vs-UPLC
     * vectors), so a contract that imports one is checked on three legs: the JVM is where the comparison starts, and the
     * transition program and the validator must agree with it. Calls that reach no Java library are still five-way.
     */
    boolean threeLegs;
    int interpreterAnswers, noAnswers;

    FourWay(String name, String jscSource, Map<String, String> transitions) throws Exception {
        this(name, jscSource, transitions, null);
    }

    /**
     * M2b: a contract deployed with {@code params} (an interpreter {@code Config} record), as every leg sees it: both
     * interpreters read it as {@code params.f}, the JVM method and the transition program take it, and the harness's
     * script is applied to it ({@code StateHarness.of(spec, params)}).
     */
    FourWay(String name, String jscSource, Map<String, String> transitions, Rec params) throws Exception {
        this(name, jscSource, transitions, params, org.julclang.state.dsl.v2.JscModules.NONE);
    }

    /** M2c: a contract that imports others ({@code import contract}), which {@code modules} holds (by bare file name). */
    FourWay(String name, String jscSource, Map<String, String> transitions, Rec params, org.julclang.state.dsl.v2.JscModules modules) throws Exception {
        this(name, jscSource, modules == org.julclang.state.dsl.v2.JscModules.NONE ? null : name + ".jsc", modules,
                org.julclang.state.dsl.v2.JavaLibraries.NONE, transitions, params);
    }

    /** The contract {@code name} of a build: the module {@code id}, with the {@code .jsc} libraries {@code modules} finds (M4). */
    FourWay(String name, String jscSource, String id, org.julclang.state.dsl.v2.JscModules modules, Map<String, String> transitions)
            throws Exception {
        this(name, jscSource, id, modules, org.julclang.state.dsl.v2.JavaLibraries.NONE, transitions);
    }

    /** The same, with the certified Java libraries its java: imports name (M4b). */
    FourWay(String name, String jscSource, String id, org.julclang.state.dsl.v2.JscModules modules,
            org.julclang.state.dsl.v2.JavaLibraries javaLibs, Map<String, String> transitions) throws Exception {
        this(name, jscSource, id, modules, javaLibs, transitions, null);
    }

    /** Every leg of a contract: its module id and modules (M2c, M4), its Java libraries (M4b) and its params (M2b). */
    FourWay(String name, String jscSource, String id, org.julclang.state.dsl.v2.JscModules modules,
            org.julclang.state.dsl.v2.JavaLibraries javaLibs, Map<String, String> transitions, Rec params) throws Exception {
        this(PKG, FourWay.class.getClassLoader(), name, jscSource, id, modules, javaLibs, transitions, params);
    }

    /**
     * The same, for a contract whose generated classes are in package {@code pkg} of {@code loader}: a contract built
     * while the tests run (the five-way fuzz test's generated contracts, compiled by javac with the processors as Gradle
     * compiles examples/dsl), rather than one of examples/dsl on the test class path.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    FourWay(String pkg, ClassLoader loader, String name, String jscSource, String id, org.julclang.state.dsl.v2.JscModules modules,
            org.julclang.state.dsl.v2.JavaLibraries javaLibs, Map<String, String> transitions, Rec params) throws Exception {
        this.pkg = pkg;
        this.loader = loader;
        this.name = name;
        this.cls = load(pkg + "." + name);
        this.stateClass = load(pkg + "." + name + "$State");
        Interpreter i = JscV2.interpreter(jscSource, name + ".jsc", id, modules, javaLibs, HASHES);
        this.params = params;
        this.interp = params == null ? i : i.withParams(params);
        var lowered = JscV2.lower(jscSource, name + ".jsc", id, modules, javaLibs);
        this.irJson = lowered.irJson();
        this.sourceMapJson = lowered.sourceMapJson();   // #245 r5 C123: the message map (each message with its methods)
        var jr = java.util.regex.Pattern.compile("\"import\": \"([A-Za-z0-9_.]+)\"").matcher(irJson);
        while (jr.find()) libraries.add(jr.group(1));
        var lm = java.util.regex.Pattern.compile("\"library\": \"([A-Za-z0-9_.]+)\"").matcher(irJson);
        while (lm.find()) libraries.add(lm.group(1));
        this.transitions = transitions;
        var spec = (org.julclang.state.runtime.ContractSpec) load(pkg + "." + name + "Client").getField("SPEC").get(null);
        this.spec = spec;
        this.harness = (StateHarness<Object>) harnessFor(name, spec, params == null ? null : java(params));
        harness.unpaidNegativePayouts(MUTATION_RUN).unsentNegativeSends(MUTATION_RUN);
        this.events = interp.methods().keySet().stream().anyMatch(interp::carriesEvents);
        this.bigMaps = interp.bigMaps();
        contents.put(HEX.formatHex(Mpf.emptyRoot()), Map.of());
        // M2: an asset-aware contract (a method takes Funds) carries sends, its mint and what it accepted on every leg.
        boolean a = false;
        for (Method m : cls.getDeclaredMethods()) {
            var ps = m.getParameterTypes();
            a |= ps.length > 0 && ps[ps.length - 1] == Funds.class;
        }
        // M2c: a contract that deposits (a result record with deposits) is asset-aware too (its step carries them).
        for (Class<?> nested : cls.getDeclaredClasses()) {
            if (nested.isRecord()) for (var rc : nested.getRecordComponents()) a |= rc.getName().equals("deposits");
        }
        // M3c: a contract with a withdraw handler is asset-aware too (ContractIR.assetAware: its steps carry sends).
        a |= interp.methods().containsValue("withdraw");
        this.assets = a;
        // ADR-0026 M1: the Aiken leg (examples:dsl-aiken's validator on every context the validator leg evaluates), when on.
        AikenLeg.attach(this);
    }

    /** Whether a method takes Funds (M2): an asset-aware contract's legs carry its native assets. */
    final boolean assets;

    /** The contract's spec, as generated. */
    @SuppressWarnings("rawtypes")
    final org.julclang.state.runtime.ContractSpec spec;

    /**
     * #107 round-r2 review C4: this leg's validator becomes {@code cborHex}, another build of the contract (a mutant with
     * a defence removed). The policy is that script's, and every transaction is built for it; the other legs are unchanged,
     * so a vector whose defence is gone fails on "validator vs interpreter".
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    void useScript(String cborHex) throws Exception {
        var comps = org.julclang.state.runtime.ContractSpec.class.getRecordComponents();
        var types = new Class<?>[comps.length];
        var vals = new Object[comps.length];
        for (int i = 0; i < comps.length; i++) {
            types[i] = comps[i].getType();
            vals[i] = comps[i].getName().equals("scriptCborHex") ? cborHex : comps[i].getAccessor().invoke(spec);
        }
        var mutant = (org.julclang.state.runtime.ContractSpec) org.julclang.state.runtime.ContractSpec.class.getDeclaredConstructor(types).newInstance(vals);
        harness = (StateHarness<Object>) (params == null ? StateHarness.of(mutant) : StateHarness.of(mutant, java(params)));
        harness.unpaidNegativePayouts(MUTATION_RUN).unsentNegativeSends(MUTATION_RUN);
    }

    /**
     * #253 C126: in aikenLegM3Test's traced run only ({@link AikenLeg#M3_TRACES}), a traced JuLC script over the
     * reference-script bound is applied for evaluation only, so that its contexts still reach the Aiken leg; the deploy
     * path's refusal is recorded in {@link #OVER_BOUND} (contract: the exact message), which the leg's test checks. In every
     * other run, {@code StateHarness.of} applies it as before (bounded).
     */
    static StateHarness<?> harnessFor(String name, org.julclang.state.runtime.ContractSpec<?> spec, Object javaParams) {
        StateHarness<?> h = harnessOf(name, spec, javaParams);
        // #253 C130: the run's script of an M3 contract, named as soon as it exists (a context may name it before its leg
        // attaches: a migration's successor), so the records' vector ids mask it.
        String m3 = AikenLeg.onM3() ? AikenLeg.m3Name(spec) : null;
        if (m3 != null) {
            AikenLeg.SCRIPT_NAMES.put(java.util.HexFormat.of().formatHex(h.policy()), m3);
        }
        return h;
    }

    /**
     * #262 C308: a native pass over a generated program (AikenRound1FourWayTest's two-map contract): while set, a harness is
     * built on this script (the Aiken build's), so the transactions and the map verifier's claims are built for its own
     * policy, with nothing renamed.
     */
    static final ThreadLocal<String> SCRIPT_OVERRIDE = new ThreadLocal<>();

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static StateHarness<?> harnessOf(String name, org.julclang.state.runtime.ContractSpec<?> spec, Object javaParams) {
        if (SCRIPT_OVERRIDE.get() != null) {
            var a = new org.julclang.state.runtime.ContractSpec(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(),
                    spec.maxDatumBytes(), spec.maxValidityMs(), spec.stakeSelf(), SCRIPT_OVERRIDE.get(), spec.mapFields(), spec.keyed());
            return javaParams == null ? StateHarness.of(a) : StateHarness.of(a, javaParams);
        }
        // #253 V601: in the native pass, an M3 contract's harness is its Aiken build's (no renaming anywhere).
        if (AikenLeg.NATIVE && AikenLeg.onM3() && AikenLeg.m3Name(spec) != null) return AikenLeg.nativeHarness(AikenLeg.m3Name(spec), spec, javaParams);
        if (!(AikenLeg.M3_TRACES && AikenLeg.onM3())) return javaParams == null ? StateHarness.of(spec) : StateHarness.of(spec, javaParams);
        try {
            org.julclang.state.runtime.StateContractHandle.scriptFor(spec, javaParams);
        } catch (org.julclang.state.runtime.JoustException e) {
            int size = org.julclang.state.testkit.EvaluationScripts.forEvaluationOnly(spec, javaParams).getCborHex().length() / 2;
            String expected = spec.name() + ": the applied script is " + size + " bytes; a reference script must fit a 16 KB transaction (ADR-0009 r2)";
            OVER_BOUND.put(name, new String[]{e.getMessage(), expected});
        }
        return StateHarness.forEvaluationOnly(spec, javaParams);
    }

    /**
     * #253 C126: the traced scripts the deploy path refuses, in aikenLegM3Test's traced run: contract name to {its refusal,
     * the exact refusal expected for the evaluation-only script's size}.
     */
    static final Map<String, String[]> OVER_BOUND = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Set by {@link AikenLegMutants} alone (ADR-0026 D10): every harness made here then leaves a negative payout unpaid
     * ({@link StateHarness#unpaidNegativePayouts}) and a negative send unsent ({@link StateHarness#unsentNegativeSends}), so a
     * mutant's would-be transaction that pays or sends a negative amount reaches the validators instead of the ledger rule. Every other run keeps the harness's default.
     */
    static volatile boolean MUTATION_RUN = false;

    /** The deploy-time params (M2b), or null. */
    final Rec params;

    /**
     * Raw params data both validators are applied to instead of {@link #params}' (null: those), while
     * {@link #withRawParams} runs: data the interpreters cannot hold (a field of another kind or shape).
     */
    org.julclang.core.PlutusData rawParams;

    /**
     * ADR-0026 M2 (the forcing guards): runs {@code body} with the validator leg, and the Aiken leg when it is on, applied to
     * {@code raw} as the params; the interpreters, the JVM method and the transition program keep {@link #params}, so a
     * call they accept builds the transaction the validators then decide on malformed params. Every transaction is built
     * for the raw params' policy. The harness is restored afterwards.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    <T> T withRawParams(org.julclang.core.PlutusData raw, java.util.concurrent.Callable<T> body) throws Exception {
        var saved = harness;
        var savedRaw = rawParams;
        try {
            // The JuLC validator's unapplied script (beside its class), applied to the raw data as a described contract's.
            String julc = org.julclang.state.runtime.ValidatorScripts.output(spec.validatorClass()).cborHex();
            var comps = org.julclang.state.runtime.ContractSpec.class.getRecordComponents();
            var types = new Class<?>[comps.length];
            var vals = new Object[comps.length];
            for (int i = 0; i < comps.length; i++) {
                types[i] = comps[i].getType();
                vals[i] = comps[i].getName().equals("scriptCborHex") ? julc : comps[i].getAccessor().invoke(spec);
            }
            var applied = (org.julclang.state.runtime.ContractSpec) org.julclang.state.runtime.ContractSpec.class.getDeclaredConstructor(types).newInstance(vals);
            harness = (StateHarness<Object>) StateHarness.of(applied, raw);
            harness.unpaidNegativePayouts(MUTATION_RUN).unsentNegativeSends(MUTATION_RUN);
            rawParams = raw;
            AikenLeg.attach(this);
            return body.call();
        } finally {
            harness = saved;
            rawParams = savedRaw;
        }
    }

    /** Whether a result record of the contract has events (M2b): every step then carries them, and those redeemers too. */
    final boolean events;

    /**
     * The keys that sign the next call's transaction and the scripts that approve it (M2b: quorum, authorized), for the
     * next {@link #check} or {@link #mutants} only; null: the signer alone, no approvals.
     */
    private List<byte[]> signers, approvers;

    FourWay as(List<byte[]> signers, List<byte[]> approvers) {
        this.signers = signers;
        this.approvers = approvers;
        return this;
    }

    /** The transaction the interpreters see: {@link #interpreterTx}, then signed by {@link #signers} and approved by {@link #approvers}. */
    Tx itx(Tx t, byte[] signer) {
        Tx x = interpreterTx(t, signer);
        if (signers != null) {
            if (x == null) {
                x = new Tx(Bytes.of(signers.isEmpty() ? new byte[28] : signers.get(0)), BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
            }
            // The caller is always among the signers (semantics §2, #80 review S6): M2b's signers are added beside it.
            var keys = new ArrayList<Bytes>(signers.stream().map(Bytes::of).toList());
            if (!keys.contains(x.caller())) keys.add(x.caller());
            x = x.signedBy(keys);
        }
        if (approvers != null && x != null) x = x.approvedBy(approvers.stream().map(Bytes::of).toList());
        return x;
    }

    /** The redeemer tag of a spend method: actions in source order (not {@code batched only}), then destroys (ADR-0009 D3). */
    int spendTag(String method) {
        var order = new ArrayList<String>();
        interp.methods().forEach((m, k) -> {
            if (k.equals("action") && !interp.modifiers(m).contains("batched only")) order.add(m);
        });
        interp.methods().forEach((m, k) -> {
            if (k.equals("destroy")) order.add(m);
        });
        // M3a: the owned spends follow, owned actions then owned destroys (ADR-0003 D3).
        interp.methods().forEach((m, k) -> {
            if (k.equals("ownedAction")) order.add(m);
        });
        interp.methods().forEach((m, k) -> {
            if (k.equals("ownedDestroy")) order.add(m);
        });
        return order.indexOf(method);
    }

    /**
     * A method's kind as an instance method's ({@code init}, {@code action}, {@code destroy}, {@code view}): M3a's owned
     * kinds read as the instance kind they create, continue or end (their own legs are {@link #owned}'s branches).
     */
    String kindOf(String method) {
        return switch (interp.kind(method)) {
            case "ownedInit" -> "init";
            case "ownedAction" -> "action";
            case "ownedDestroy" -> "destroy";
            default -> interp.kind(method);
        };
    }

    /** M3a: whether the method is an owned type's (ADR-0003). */
    boolean owned(String method) {
        return interp.ownedType(method) != null;
    }

    /** Whether a JVM result is a plain value of the state or of an owned type (no effects record). */
    boolean plainValue(Object r) {
        if (stateClass.isInstance(r)) return true;
        for (String o : interp.ownedTypes()) if (r.getClass().getSimpleName().equals(o) && r.getClass().getEnclosingClass() == cls) return true;
        return false;
    }

    /**
     * M3a: an object's datum, the validator's Holding(instance, value); with several owned types (M3a2, ADR-0012 D1) the
     * sealed Holding_T of the value's type.
     */
    Object holding(Object value) throws Exception {
        return holding(value, harness.instanceId());
    }

    /** The same, under {@code instance} (a move's destination, M3a3). */
    Object holding(Object value, byte[] instance) throws Exception {
        String typed = "Holding_" + value.getClass().getSimpleName();
        Object h = construct(exists(pkg + "." + name + "Validator$" + typed) ? typed : "Holding", List.of(instance, value));
        // #245 r5 C122: the Holding is the explicit wrapper of the object's state (its field 1): declared as a state of its own.
        if (harness != null) own.wrapped(StateHarness.data(value), StateHarness.data(h), 1);
        return h;
    }

    // ------------------------------------------------------------------ keyed objects (M3b, ADR-0016)

    /**
     * M3b: a node of a keyed list as the transaction spends it: its type, its kind ({@code head}, {@code node} or
     * {@code retired}), its key (empty for a head), the next key, its linkedAt, a live node's value and its instance.
     */
    record Node(String type, String kind, Bytes key, Bytes next, BigInteger linkedAt, Rec value, byte[] instance) {
        static Node head(String type, byte[] instance, Bytes next, BigInteger linkedAt) {
            return new Node(type, "head", Bytes.of(new byte[0]), next, linkedAt, null, instance);
        }

        Node withNext(Bytes n) {
            return new Node(type, kind, key, n, linkedAt, value, instance);
        }

        Interpreter.AnchorV anchorV() {
            return new Interpreter.AnchorV(Bytes.of(instance), type, key, next, linkedAt);
        }
    }

    /** M3b: where a keyed call's anchor (an insert's) or predecessor (a removal's) sits; the node itself sits at OBJECT_REF. */
    static final org.julclang.ledger.TxOutRef ANCHOR_REF = new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x0E)),
            BigInteger.ZERO);

    /** The node the next checks relink (an insert's anchor, a removal's predecessor); null: none. */
    Node anchor;
    /** The next key and linkedAt of the node a keyed action, retire or removal spends. */
    Bytes nodeNext = Bytes.of(new byte[0]);
    BigInteger nodeLinkedAt = BigInteger.valueOf(1_799_000_000_000L);
    /** Extra lovelace the anchor holds above the deposit (a builder's earlier top-up, ADR-0016 D4b). */
    BigInteger anchorExtra = BigInteger.ZERO;

    /** M3b: the method's keyed type, or null (an instance method, or a plain owned type's). */
    String keyedType(String method) {
        String o = interp.ownedType(method);
        return o != null && interp.keyField(o) != null ? o : null;
    }

    /** M3b: an insert (a keyed type's owned init) or a removal (its owned destroy without retire): a call that relinks. */
    boolean relinks(String method) {
        if (keyedType(method) == null) return false;
        return interp.kind(method).equals("ownedInit") || interp.kind(method).equals("ownedDestroy") && !interp.retires(method);
    }

    /** M3b: the transaction the interpreters see for a relinking call: τ with the instance and the anchor (semantics §2.9). */
    Tx keyedTi(String method, Tx ti) {
        if (ti == null || !relinks(method) || anchor == null) return ti;
        return ti.withAnchor(Bytes.of(harness.instanceId()), anchor.anchorV());
    }

    /** typeId = I2OSP(len(name), 1) ++ utf8(name) (ADR-0016 D2). */
    static byte[] typeId(String type) {
        byte[] n = type.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] t = new byte[n.length + 1];
        t[0] = (byte) n.length;
        System.arraycopy(n, 0, t, 1, n.length);
        return t;
    }

    /** keyId = 0x4B ++ blake2b_224(instance ++ typeId ++ key) (ADR-0016 D2), computed here from the ADR's definition. */
    static byte[] keyId(byte[] instance, String type, byte[] key) {
        byte[] t = typeId(type);
        byte[] pre = new byte[instance.length + t.length + key.length];
        System.arraycopy(instance, 0, pre, 0, instance.length);
        System.arraycopy(t, 0, pre, instance.length, t.length);
        System.arraycopy(key, 0, pre, instance.length + t.length, key.length);
        byte[] id = new byte[29];
        id[0] = 0x4B;
        System.arraycopy(Blake2bUtil.blake2bHash224(pre), 0, id, 1, 28);
        return id;
    }

    /** A keyed object's key: its key field. */
    Bytes keyOf(String type, Rec value) {
        return (Bytes) value.fields().get(interp.fields(type).indexOf(interp.keyField(type)));
    }

    /** A node's key: empty for a head, a live node's key field, a retired node's key. */
    Bytes keyOf(Node n) {
        return n.kind().equals("node") ? keyOf(n.type(), n.value()) : n.key();
    }

    /** A node's datum, the validator's Head_T, Keyed_T or Retired_T. */
    Object nodeDatum(Node n) throws Exception {
        String T = n.type();
        return switch (n.kind()) {
            case "head" -> construct("Head_" + T, List.of(n.instance(), n.next().bytes(), n.linkedAt()));
            case "node" -> construct("Keyed_" + T, List.of(n.instance(), n.next().bytes(), n.linkedAt(), java(n.value())));
            default -> construct("Retired_" + T, List.of(n.instance(), n.next().bytes(), n.linkedAt(), n.key().bytes()));
        };
    }

    /** A node's output: at the state address, its datum inline, {@code lovelace} and its one token. */
    TxOut nodeOut(Object datum, BigInteger lovelace, byte[] token) {
        return new TxOut(harness.stateAddress(), Value.lovelace(lovelace).merge(Value.singleton(new org.julclang.ledger.PolicyId(harness.policy()),
                new org.julclang.ledger.TokenName(token), BigInteger.ONE)), new OutputDatum.OutputDatumInline(StateHarness.data(datum)), Optional.empty());
    }

    /** The datum {@code d} with {@code next} and {@code linkedAt} replaced (relinked, D4b). */
    static org.julclang.core.PlutusData relinkedDatum(org.julclang.core.PlutusData d, byte[] next, BigInteger upper) {
        var c = (org.julclang.core.PlutusData.ConstrData) d;
        var fs = new ArrayList<>(c.fields());
        fs.set(1, org.julclang.core.PlutusData.bytes(next));
        fs.set(2, org.julclang.core.PlutusData.integer(upper));
        return new org.julclang.core.PlutusData.ConstrData(c.tag(), fs);
    }

    /** Payout outputs, tagged with the input they pay for (I7). */
    static void payoutsFor(org.julclang.state.testkit.TxModel tx, org.julclang.ledger.TxOutRef ref, JulcList<Payout> payouts) {
        var owed = new LinkedHashMap<String, BigInteger>();
        for (Payout p : payouts) owed.merge(HEX.formatHex(p.to()), p.lovelace(), BigInteger::add);
        var tag = StateHarness.data(ref);
        for (var e : owed.entrySet()) {
            tx.outputs.add(new TxOut(StateHarness.pkhAddress(HEX.parseHex(e.getKey())), Value.lovelace(e.getValue()),
                    new OutputDatum.OutputDatumInline(tag), Optional.empty()));
            tx.payoutOutputs.add(tx.outputs.size() - 1);
        }
    }

    /**
     * M3b: a keyed call's transaction, as the runtime builds it (ADR-0016 D4-D6, D10). An insert spends its anchor with Link,
     * mints the new key's token with Insert_m(instance, anchor, args, ctx), relinks the anchor to the key and outputs the new
     * node Keyed_T(instance, anchor.next, upper, value); a keyed action spends and continues its node (next and linkedAt
     * kept); a retire continues it as Retired_T(instance, next, linkedAt, key) holding the deposit; a removal spends the node
     * and its predecessor (Link), burns the node's token with Remove_T(predecessor, node) and relinks the predecessor past it.
     * A refused call proposes what {@link #ownedTx} does (the object unchanged, everything to the signer, or a candidate).
     */
    org.julclang.state.testkit.TxModel keyedTx(String method, Rec state, List<Object> args, Tx t, byte[] signer, boolean ok, Object next,
                                               JulcList<Payout> pays, Interpreter.Outcome o, Rec candidate) throws Exception {
        String T = keyedType(method);
        String k = interp.kind(method);
        boolean insert = k.equals("ownedInit"), retire = interp.retires(method), remove = relinks(method) && !insert;
        byte[] inst = harness.instanceId();
        var redeemerArgs = new ArrayList<Object>();
        if (insert) {
            redeemerArgs.add(inst);
            redeemerArgs.add(ANCHOR_REF);
        }
        for (Object a : args) redeemerArgs.add(java(a));
        if (interp.usesTx(method)) redeemerArgs.add(ctx(t));
        // #112 review C2: a refused keyed action proposes what its body would make without the defence (FourWay.unguarded),
        // so the validator must refuse that outcome itself; a refused insert proposes its candidate, the same.
        Rec unNext = ok ? null : unguardedNext;
        List<Object> unEvents = ok ? null : unguardedEvents;
        List<Interpreter.Payment> unPays = ok ? null : unguardedPays;
        unguardedNext = null;
        unguardedEvents = null;
        unguardedPays = null;
        if (unPays != null) pays = payouts(unPays);
        if (interp.carriesEvents(method)) redeemerArgs.add(unEvents != null ? java(unEvents) : events(o));
        Object redeemer = construct(insert ? "Insert_" + method : cap(method), redeemerArgs);
        var encoded = (org.julclang.core.PlutusData.ConstrData) StateHarness.data(redeemer);
        var fields = new ArrayList<>(encoded.fields());
        int offset = insert ? 2 : 0;
        for (int i = 0; i < args.size(); i++) fields.set(offset + i, rawArg(method, i, args.get(i), encoded.constructorTag(), offset + i));
        redeemer = new org.julclang.core.PlutusData.ConstrData(encoded.constructorTag(), fields);
        BigInteger minAda = BigInteger.valueOf(harness.minAda());
        BigInteger upper = t == null ? BigInteger.ZERO : t.validTo();
        var tx = new org.julclang.state.testkit.TxModel(remove ? org.julclang.state.testkit.TxModel.Kind.DESTROY : org.julclang.state.testkit.TxModel.Kind.ACTION);
        if (insert || remove) {
            assertNotNull(anchor, name + "." + method + " relinks a node: set anchor");
            byte[] at = keyId(anchor.instance(), anchor.type(), keyOf(anchor).bytes());
            Object ad = nodeDatum(anchor);
            tx.inputs.add(new TxInInfo(ANCHOR_REF, nodeOut(ad, minAda.add(anchorExtra), at)));
            tx.spendRedeemers.put(ANCHOR_REF, StateHarness.data(construct("Link", List.of())));
        }
        tx.inputs.add(new TxInInfo(new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x33)), BigInteger.ZERO),
                StateHarness.walletOut(signer == null ? StateHarness.fill(28, 0xFE) : signer, BigInteger.valueOf(50_000_000))));
        if (signer != null && keyedSigns(method)) tx.signers.add(signer);
        if (t != null && (interp.usesTx(method) || insert || remove)) tx.range = StateHarness.window(t.validFrom(), t.validTo());
        if (interp.takesShared(method)) tx.referenceInputs.add(harness.instanceReference(java(t.shared())));
        if (insert) {
            if (!ok && candidate == null) return null;
            Rec first = ok ? null : candidate;
            byte[] key = ok ? keyOfJava(T, next) : keyOf(T, first).bytes();
            byte[] id = keyId(inst, T, key);
            tx.token = id;
            var a = tx.inputs.get(0).resolved();
            tx.outputs.add(new TxOut(a.address(), a.value(), new OutputDatum.OutputDatumInline(relinkedDatum(
                    ((OutputDatum.OutputDatumInline) a.datum()).datum(), key, upper)), Optional.empty()));
            BigInteger received = t == null ? BigInteger.ZERO : t.received();
            tx.outputs.add(nodeOut(construct("Keyed_" + T, List.of(inst, anchor.next().bytes(), upper, next == null || !ok ? java(first) : next)),
                    minAda.add(received), id));
            tx.stateOutput = 1;
            tx.mint = Value.singleton(new org.julclang.ledger.PolicyId(harness.policy()), new org.julclang.ledger.TokenName(id), BigInteger.ONE);
            tx.mintRedeemer = StateHarness.data(redeemer);
            return tx;
        }
        Bytes key = keyOf(T, state);
        byte[] id = keyId(inst, T, key.bytes());
        tx.token = id;
        BigInteger in = k.equals("ownedAction") ? minAda.add(t == null ? BigInteger.ZERO : t.balance())
                : retire ? minAda.add(t.balance()) : t.balance();
        Node self = new Node(T, "node", key, nodeNext, nodeLinkedAt, state, inst);
        tx.inputs.add(0, new TxInInfo(StateHarness.OBJECT_REF, nodeOut(nodeDatum(self), in, id)));
        tx.spendRedeemers.put(StateHarness.OBJECT_REF, StateHarness.data(redeemer));
        BigInteger received = t == null ? BigInteger.ZERO : t.received();
        if (k.equals("ownedAction")) {
            Object after = ok ? next : unNext != null ? java(unNext) : java(state);
            tx.outputs.add(nodeOut(construct("Keyed_" + T, List.of(inst, nodeNext.bytes(), nodeLinkedAt, after)),
                    in.add(received).subtract(StateHarness.total(pays)), id));
            tx.stateOutput = 0;
            payoutsFor(tx, StateHarness.OBJECT_REF, pays);
        } else if (retire) {
            JulcList<Payout> out = ok || unPays != null ? pays : Payouts.of(signer, t.balance());
            tx.outputs.add(nodeOut(nodeDatum(new Node(T, "retired", key, nodeNext, nodeLinkedAt, null, inst)), minAda, id));
            tx.stateOutput = 0;
            payoutsFor(tx, StateHarness.OBJECT_REF, out);
        } else {
            JulcList<Payout> out = ok || unPays != null ? pays : Payouts.of(signer, in);
            var a = tx.inputs.get(1).resolved();
            tx.outputs.add(new TxOut(a.address(), a.value(), new OutputDatum.OutputDatumInline(relinkedDatum(
                    ((OutputDatum.OutputDatumInline) a.datum()).datum(), nodeNext.bytes(), upper)), Optional.empty()));
            tx.mint = Value.singleton(new org.julclang.ledger.PolicyId(harness.policy()), new org.julclang.ledger.TokenName(id), BigInteger.ONE.negate());
            tx.mintRedeemer = StateHarness.data(construct("Remove_" + T, List.of(ANCHOR_REF, StateHarness.OBJECT_REF)));
            payoutsFor(tx, StateHarness.OBJECT_REF, out);
        }
        return tx;
    }

    /** The messages of the program's requires (and its warnings', which no validator traces), read from the exported IR. */
    java.util.Set<String> requireMessages() {
        var out = new java.util.HashSet<String>();
        var mm = java.util.regex.Pattern.compile("\"message\": \"((?:[^\"\\\\]|\\\\.)*)\"").matcher(irJson);
        while (mm.find()) out.add(mm.group(1).replace("\\\"", "\""));
        return out;
    }

    /** Keyed refusals asserted against the validator's own refusal (#112 review C3). */
    int keyedParityChecks;

    /**
     * #112 review C3: a keyed call refused by both interpreters is refused by the validator in the same place and for the
     * same reason, as far as the validator tells it. A require's message is traced by the failing purpose; a checked input's
     * key (#input:) too; a rule of the list (keyed:anchor, window, cooldown, length, signed, order) fails the policy (MINT)
     * of an insert or a removal with neither, since the validator checks the list after the initializer's requires and
     * inputs; keyed:fixed fails the node's spend with neither. The validator gives no finer class: rules that fail together
     * after the body (the key's length, signer and place, the output checks) are told apart by the interpreters only.
     * Modifier and output-check classes are not compared here (the validator does not trace them).
     */
    /** Calls whose validators' refusals were checked against the JVM's require key (I8, both builds). */
    static final java.util.concurrent.atomic.AtomicInteger JVM_KEY_CHECKS = new java.util.concurrent.atomic.AtomicInteger();
    /** Of those, the calls whose Aiken leg ran and named the key too. */
    static final java.util.concurrent.atomic.AtomicInteger JVM_KEY_CHECKS_AIKEN = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * ADR-0026 I8 (#245 C85), in both builds: when the validator refuses a call the JVM refused with a require's key, and
     * its refusal reaches a require (a traced message of the contract's), that require is the JVM's: on the JuLC validator
     * and, when its leg ran, the Aiken validator ({@code aiken}: the refusing Aiken evaluations' last traces,
     * {@link AikenLeg#REFUSALS}). A transaction that both validators refuse before any require (its proposed outcome is
     * refused by a check of the transaction, untraced or named) is counted apart ({@link #JVM_KEY_BEFORE}) and listed.
     */
    void jvmKeyParity(String key, List<String> aiken, List<List<String>> traces, String what) {
        StateHarness.Verdict v = lastVerdict;   // this call's own (validator clears it first, C95), null when none ran
        if (v == null || v.accepted()) return;
        var julc = new ArrayList<String>();
        for (var e : v.results().entrySet()) if (!e.getValue().isSuccess()) julc.addAll(e.getValue().traces());
        var requires = requireMessages();
        var julcKeys = julc.stream().map(AikenLeg::traceClass).filter(requires::contains).distinct().toList();
        var aikenKeys = aiken == null ? List.<String>of() : aiken.stream().filter(requires::contains).distinct().toList();
        if (julcKeys.isEmpty() && aikenKeys.isEmpty()) {
            // ADR-0026 r22 (I8): the JVM-key clause applies where JuLC's validator refuses at a require; a refusal before any
            // require is compared Aiken against JuLC, trace list for trace list. Either no script ran (the harness's ledger rules refuse the transaction: an output
            // with a negative quantity, the proposal of a refused call), or a script refused it untraced; where the Aiken leg
            // ran, both validators agree exactly, verdict (AikenLeg's own check) and every trace, in both builds.
            for (int k = 0; traces != null && k + 1 < traces.size(); k += 2) {
                assertEquals(traces.get(k + 1), traces.get(k), "I8, refused before the require \"" + key + "\": Aiken's traces against JuLC's: " + what);
            }
            boolean ledger = v.results().containsKey("LEDGER");
            // #245 r2 V507: gated against AikenLegFourWayTest.EXPECTED_BEFORE_REQUIRE by this identity.
            JVM_KEY_BEFORE_IDS.add(name + ": " + key + " [" + (ledger ? "ledger" : traces == null || traces.isEmpty()
                    ? "untraced, no Aiken leg" : "untraced, both validators") + "]");
            JVM_KEY_BEFORE.add(name + ": " + key + " (" + (ledger ? "the ledger refuses it, no script runs" : "the JuLC validator refuses it untraced, "
                    + (traces == null || traces.isEmpty() ? "no Aiken leg" : traces.size() / 2 + " Aiken evaluations with the same traces")) + "; " + failing(v) + ")");
            if (Boolean.getBoolean("joust.failedTerm")) System.out.println("[I8 before] " + name + ": " + key + "\n" + v);
            return;
        }
        // One refusing purpose: its require is the JVM's. Several (a move between two instances of the contract, ADR-0012:
        // each spend checks its own side of the proposed transaction): one of them names the JVM's require, and the Aiken
        // validator names no require the JuLC validator does not (AikenLeg compares each evaluation's trace as well).
        long refusing = v.results().values().stream().filter(r -> !r.isSuccess()).count();
        if (refusing <= 1) {
            assertEquals(List.of(key), julcKeys, "I8: the JVM refused with \"" + key + "\", the JuLC validator's refusal names " + julcKeys + ": " + what + "\n" + v);
        } else {
            assertTrue(julcKeys.contains(key), "I8: the JVM refused with \"" + key + "\", none of the JuLC validator's " + refusing
                    + " refusing purposes names it: " + julcKeys + ": " + what + "\n" + v);
        }
        if (aiken != null && !aiken.isEmpty()) {
            if (refusing <= 1) {
                assertEquals(List.of(key), aikenKeys, "I8: the JVM refused with \"" + key + "\", the Aiken validator's refusals name " + aiken + ": " + what);
            } else {
                assertTrue(aikenKeys.contains(key) && julcKeys.containsAll(aikenKeys), "I8: the JVM refused with \"" + key
                        + "\", the Aiken validator's refusals name " + aiken + ", the JuLC validator's " + julcKeys + ": " + what);
            }
            JVM_KEY_CHECKS_AIKEN.incrementAndGet();
        }
        JVM_KEY_CHECKS.incrementAndGet();
    }

    /** The failing purposes of a verdict, each with its error and traces. */
    static String failing(StateHarness.Verdict v) {
        var b = new StringBuilder();
        for (var e : v.results().entrySet()) {
            if (e.getValue().isSuccess()) continue;
            if (b.length() > 0) b.append("; ");
            b.append(e.getKey()).append(": ").append(e.getValue().traces()).append(" ")
                    .append(e.getValue() instanceof org.julclang.vm.EvalResult.Failure fl ? fl.error() : e.getValue().getClass().getSimpleName());
        }
        return b.toString();
    }

    /** Calls refused by a require on the JVM whose transaction both validators refuse before any require (listed). */
    static final java.util.Set<String> JVM_KEY_BEFORE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** {@link #JVM_KEY_BEFORE}'s calls by contract, key and how they were refused (#245 r2 V507: gated, not only listed). */
    static final java.util.Set<String> JVM_KEY_BEFORE_IDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    void keyedParity(String method, String cls, StateHarness.Verdict v, String what) {
        if (keyedType(method) == null || v == null) return;
        var failing = v.results().entrySet().stream().filter(e -> !e.getValue().isSuccess()).toList();
        var traces = new ArrayList<String>();
        for (var e : failing) traces.addAll(e.getValue().traces());
        var requires = requireMessages();
        boolean requireTraced = traces.stream().anyMatch(requires::contains);
        boolean inputTraced = traces.stream().anyMatch(x -> x.startsWith("#input:"));
        String where = what + ": the interpreters' " + cls + " against the validator's\n" + v;
        if (cls.startsWith("require:")) {
            String msg = cls.split(":", 4)[3];
            assertTrue(traces.contains(msg), "a require's refusal is the validator's require: " + where);
        } else if (cls.startsWith("input:")) {
            assertTrue(inputTraced, "a checked input's refusal is the validator's input check: " + where);
        } else if (cls.startsWith("keyed:")) {
            assertFalse(requireTraced || inputTraced, "a list rule's refusal: the validator refused for a require or an input first: " + where);
            String purpose = cls.equals("keyed:fixed") ? "SPEND" : "MINT";
            assertTrue(failing.stream().anyMatch(e -> e.getKey().startsWith(purpose)), "the list rule fails " + purpose + ": " + where);
        } else {
            return;
        }
        keyedParityChecks++;
    }

    /** M3b: whether a keyed call needs a signer (Ctx, an audience, a signed key), as the runtime builds it. */
    boolean keyedSigns(String method) {
        String T = keyedType(method);
        return interp.usesTx(method) || interp.modifiers(method).stream().anyMatch(x -> x.startsWith("only ") || x.startsWith("quorum ")
                || x.startsWith("authorized ")) || interp.kind(method).equals("ownedInit") && interp.keyedOptions(T)[1] == 1;
    }

    /** A generated record's key (its key field's bytes). */
    byte[] keyOfJava(String type, Object v) throws Exception {
        return (byte[]) v.getClass().getMethod(interp.keyField(type)).invoke(v);
    }

    /**
     * M3b (ADR-0016 D3): a keyed contract's instance is created with one head per keyed type, Head_T(instance, "", 0) at the
     * state address with the deposit and its token, all minted with the instance token.
     */
    org.julclang.state.testkit.TxModel withHeads(org.julclang.state.testkit.TxModel tx) throws Exception {
        if (tx == null || interp.keyedTypes().isEmpty()) return tx;
        byte[] inst = harness.instanceId();
        for (String T : interp.keyedTypes()) {
            byte[] id = keyId(inst, T, new byte[0]);
            tx.outputs.add(nodeOut(nodeDatum(Node.head(T, inst, Bytes.of(new byte[0]), BigInteger.ZERO)), BigInteger.valueOf(harness.minAda()), id));
            tx.mint = tx.mint.merge(Value.singleton(new org.julclang.ledger.PolicyId(harness.policy()), new org.julclang.ledger.TokenName(id), BigInteger.ONE));
        }
        return tx;
    }

    /**
     * M3b: the mutants of a keyed call, each rejected by the validator: the next object and the payouts one step away (as an
     * owned call's), and the list's structure one step away: the new node's or the continuing node's next, linkedAt and
     * instance; the relinked anchor's next and linkedAt, a lovelace skimmed from it; the minted quantity; the anchor the
     * mint redeemer names; a retired node's key; a removal that keeps the token or names another node. Then the attack
     * suite on the accepted transaction (a retire's "one lovelace added" left out: a builder may top a retired node up, D10).
     */
    private int mutantsKeyed(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String k = interp.kind(method);
        boolean insert = k.equals("ownedInit"), retire = interp.retires(method), remove = relinks(method) && !insert;
        if (!keyedSigns(method)) signer = null;   // a call that needs no signature: the attack suite sees none
        var o = interp.transition(method, state, args, t);
        Object next = k.equals("ownedDestroy") ? null : java(o.value());
        JulcList<Payout> pays = payouts(o.payouts());
        var accepted = keyedTx(method, state, args, t, signer, true, next, pays, o, null);
        byte[] caller = t == null ? signer : t.caller().bytes();
        var txs = new ArrayList<org.julclang.state.testkit.TxModel>();
        if (next != null) for (Object m : nearbyRecords(next)) txs.add(keyedTx(method, state, args, t, signer, true, m, pays, o, null));
        if (!insert) for (var q : nearbyPayouts(pays, caller, k.equals("ownedAction"))) txs.add(keyedTx(method, state, args, t, signer, true, next, q, o, null));
        java.util.function.BiFunction<Integer, java.util.function.UnaryOperator<org.julclang.core.PlutusData.ConstrData>, org.julclang.state.testkit.TxModel> datum =
                (i, f) -> {
                    var c = accepted.copy();
                    var out = c.outputs.get(i);
                    var d = (org.julclang.core.PlutusData.ConstrData) ((OutputDatum.OutputDatumInline) out.datum()).datum();
                    c.outputs.set(i, new TxOut(out.address(), out.value(), new OutputDatum.OutputDatumInline(f.apply(d)), out.referenceScript()));
                    return c;
                };
        java.util.function.BiFunction<Integer, org.julclang.core.PlutusData, java.util.function.UnaryOperator<org.julclang.core.PlutusData.ConstrData>> set =
                (i, v) -> d -> {
                    var fs = new ArrayList<>(d.fields());
                    fs.set(i, v);
                    return new org.julclang.core.PlutusData.ConstrData(d.tag(), fs);
                };
        byte[] longer = new byte[nodeNext.bytes().length + 1];
        System.arraycopy(nodeNext.bytes(), 0, longer, 0, nodeNext.bytes().length);
        longer[longer.length - 1] = 0x01;
        if (accepted.stateOutput >= 0) {
            int s = accepted.stateOutput;
            txs.add(datum.apply(s, set.apply(1, org.julclang.core.PlutusData.bytes(longer))));                       // next
            var d = (org.julclang.core.PlutusData.ConstrData) ((OutputDatum.OutputDatumInline) accepted.outputs.get(s).datum()).datum();
            BigInteger la = ((org.julclang.core.PlutusData.IntData) d.fields().get(2)).value();
            txs.add(datum.apply(s, set.apply(2, org.julclang.core.PlutusData.integer(la.add(BigInteger.ONE)))));   // linkedAt
            txs.add(datum.apply(s, set.apply(0, org.julclang.core.PlutusData.bytes(OTHER))));                      // instance
            if (retire) txs.add(datum.apply(s, set.apply(3, org.julclang.core.PlutusData.bytes(longer))));         // the retired key
        }
        if (insert || remove) {
            int r = insert ? 0 : 0;   // the relinked anchor is the first output of an insert and of a removal
            var rd = (org.julclang.core.PlutusData.ConstrData) ((OutputDatum.OutputDatumInline) accepted.outputs.get(r).datum()).datum();
            BigInteger up = ((org.julclang.core.PlutusData.IntData) rd.fields().get(2)).value();
            txs.add(datum.apply(r, set.apply(2, org.julclang.core.PlutusData.integer(up.subtract(BigInteger.ONE)))));   // linkedAt not the upper bound
            txs.add(datum.apply(r, set.apply(1, org.julclang.core.PlutusData.bytes(anchor.next().bytes().length == 0 && insert
                    ? longer : anchor.next().bytes()))));                                                                 // not relinked
            var skim = accepted.copy();
            var ao = skim.outputs.get(r);
            skim.outputs.set(r, new TxOut(ao.address(), ao.value().merge(Value.lovelace(BigInteger.ONE.negate())), ao.datum(), ao.referenceScript()));
            txs.add(skim);                                                                                              // a lovelace skimmed
            var wrongRef = accepted.copy();
            var mr = (org.julclang.core.PlutusData.ConstrData) wrongRef.mintRedeemer;
            var mfs = new ArrayList<>(mr.fields());
            mfs.set(insert ? 1 : 0, StateHarness.data(OTHER_REF));
            wrongRef.mintRedeemer = new org.julclang.core.PlutusData.ConstrData(mr.tag(), mfs);
            txs.add(wrongRef);                                                                                          // another anchor named
            var twice = accepted.copy();
            twice.mint = twice.mint.merge(twice.mint);
            txs.add(twice);                                                                                             // two units minted or burned
        }
        if (remove) {
            var kept = accepted.copy();
            kept.mint = Value.zero();
            kept.outputs.add(nodeOut(construct("Keyed_" + keyedType(method), List.of(harness.instanceId(), nodeNext.bytes(), nodeLinkedAt, java(state))),
                    BigInteger.valueOf(harness.minAda()), accepted.token));
            txs.add(kept);                                                                                              // the token kept
        }
        var ok = evaluate(method, t, signer, accepted);
        assertTrue(ok.accepted(), name + "." + method + ": the unmutated transaction must be accepted\n" + ok);
        int attacks = 0;
        for (var a : org.julclang.state.testkit.Attacks.applicable(harness, accepted)) {
            if (retire && a.name().equals("one lovelace added to the state output")) continue;
            var v = AikenLeg.within("attack " + a.name(), () -> eval(a.mutate().apply(accepted)));
            assertFalse(v.accepted(), name + "." + method + ": attack '" + a.name() + "' accepted\n" + v);
            attacks++;
        }
        attacksRejected += attacks;
        int n = 0;
        for (var tx : txs) {
            var v = evaluate(method, t, signer, tx);
            assertFalse(v.accepted(), name + "." + method + ": keyed mutant #" + n + " accepted\n" + v);
            n++;
        }
        mutantsRejected += n;
        return n;
    }

    // ------------------------------------------------------------------ moves (M3a3, ADR-0012 D3)

    /** The other instance of a move: a move's destination, or an arriving object's source. */
    static final byte[] OTHER = StateHarness.fill(32, 0xB2);
    static final org.julclang.ledger.TxOutRef OTHER_REF = new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x0C)),
            BigInteger.ZERO);
    static final org.julclang.ledger.TxOutRef SOURCE_REF = new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x0D)),
            BigInteger.ZERO);

    /**
     * M3a3: a move's other half, which every transaction of the half under test carries. For a move (an owned action with
     * into): the destination's admits action ({@code method}, its extra {@code args} after the object's id) on the
     * destination instance's state {@code state}. For an admits action: the arriving object's move ({@code method},
     * {@code args}) on the object {@code state}, its source instance's state {@code shared} and this destination's state
     * {@code destination}.
     */
    record Partner(String method, Rec state, List<Object> args, Rec shared, Rec destination) {}

    /** The partner the next checks build their transactions with (null: none). */
    Partner partner;

    /** A move's half, the object continuing under the destination: adds the destination spent with its admits action. */
    org.julclang.state.testkit.TxModel withDestination(org.julclang.state.testkit.TxModel tx, Rec object, Tx t) throws Exception {
        assertNotNull(partner, "a move's transaction needs the destination's half: set partner");
        // #107 round-r2 review F1: the legs see the destination the validator's transaction spends, never another state.
        assertEquals(partner.state(), t.into(), "the move's into (what the legs read) is the destination the validator spends");
        var admitArgs = new ArrayList<Object>();
        admitArgs.add(Bytes.of(harness.objectId()));
        admitArgs.addAll(partner.args());
        Ctx c = new Ctx(t.caller().bytes(), BigInteger.ZERO, BigInteger.ZERO, t.validFrom(), t.validTo());
        Tx at = new Tx(t.caller(), BigInteger.ZERO, BigInteger.ZERO, t.validFrom(), t.validTo(), t.signers(), null, List.of(), Map.of(), null, null, object);
        Rec next;
        try {
            next = (Rec) interp.transition(partner.method(), partner.state(), admitArgs, at).value();
        } catch (Interpreter.Refused e) {
            next = partner.state();
        }
        var redeemerArgs = new ArrayList<Object>();
        for (Object a : admitArgs) redeemerArgs.add(java(a));
        if (interp.usesTx(partner.method())) redeemerArgs.add(c);
        return harness.withInstance(tx, OTHER, OTHER_REF, java(partner.state()), construct(cap(partner.method()), redeemerArgs), java(next),
                BigInteger.valueOf(harness.minAda()));
    }

    /**
     * An admits action's transaction: adds the arriving object, spent from the other instance with its move (into this
     * instance) and continuing under this one, with the source instance by reference when the move reads it.
     */
    org.julclang.state.testkit.TxModel withArrival(org.julclang.state.testkit.TxModel tx, Tx t) throws Exception {
        assertNotNull(partner, "an admits action's transaction needs the arriving object's move: set partner");
        // #107 round-r2 review F1: the legs see the arriving object the validator's transaction spends, never another one.
        assertEquals(partner.state(), t.arriving(), "the arriving object (what the legs read) is the input the validator spends");
        Ctx c = new Ctx(t.caller().bytes(), BigInteger.ZERO, BigInteger.ZERO, t.validFrom(), t.validTo());
        Tx mt = new Tx(t.caller(), BigInteger.ZERO, BigInteger.ZERO, t.validFrom(), t.validTo(), t.signers(), null, List.of(), Map.of(),
                partner.shared(), partner.destination(), null);
        Rec moved;
        try {
            moved = (Rec) interp.transition(partner.method(), partner.state(), partner.args(), mt).value();
        } catch (Interpreter.Refused e) {
            moved = partner.state();
        }
        var redeemerArgs = new ArrayList<Object>();
        redeemerArgs.add(harness.instanceId());
        for (Object a : partner.args()) redeemerArgs.add(java(a));
        if (interp.usesTx(partner.method())) redeemerArgs.add(c);
        var c2 = tx;   // in place, as withReads adds its reference inputs
        Value value = Assets.add(Assets.lovelace(BigInteger.valueOf(harness.minAda())), Assets.of(harness.policy(), harness.objectId(), BigInteger.ONE));
        c2.inputs.add(new TxInInfo(StateHarness.OBJECT_REF, new TxOut(harness.stateAddress(), value,
                new OutputDatum.OutputDatumInline(StateHarness.data(holding(java(partner.state()), OTHER))), Optional.empty())));
        c2.spendRedeemers.put(StateHarness.OBJECT_REF, StateHarness.data(construct(cap(partner.method()), redeemerArgs)));
        c2.outputs.add(new TxOut(harness.stateAddress(), value, new OutputDatum.OutputDatumInline(StateHarness.data(holding(java(moved)))),
                Optional.empty()));
        if (interp.takesShared(partner.method())) {
            c2.referenceInputs.add(new TxInInfo(SOURCE_REF, harness.instanceOut(OTHER, java(partner.shared()), BigInteger.valueOf(harness.minAda()))));
        }
        return c2;
    }

    /** M3a2: the generated record of the method's owned type. */
    Class<?> ownedClass(String method) throws Exception {
        return load(cls.getName() + "$" + interp.ownedType(method));
    }

    /** M3a2: whether a record keeps BigMaps (MerkleMap components): its calls carry map claims (ADR-0014). */
    static boolean keepsMaps(Class<?> record) {
        for (var rc : record.getRecordComponents()) if (rc.getType() == MerkleMap.class) return true;
        return false;
    }

    /** M3a2: the transaction with the native assets an owned call sees: under this harness's policy and the object's token. */
    Tx objectFunds(Tx t, ValueV received, ValueV held) {
        return t.withFunds(new FundsV(received, held, Bytes.of(harness.policy()), Bytes.of(harness.objectId())));
    }

    /**
     * The validator's transaction as signed and approved (M2b): the signers replaced by {@link #signers}; each approver a
     * zero withdrawal whose Approvals redeemer names this contract, instance and action (as examples/treasury's Guardian
     * approves). Then evaluated.
     */
    StateHarness.Verdict evaluate(String method, org.julclang.state.testkit.TxModel tx) {
        // #245 r4 C116: bound to this transaction when it is evaluated (eval); the encodings end with the call that made them
        // (mutants: own.clear() at its start and end), so the attack suite and the mutants after it keep their own.
        // #253 C138: the call's name is the evaluation's scenario in the Aiken legs' vector ids.
        return AikenLeg.within(name + "." + method, () -> eval(signedAndApproved(method, tx)));
    }

    /** {@code tx} with {@link #evaluate(String, org.julclang.state.testkit.TxModel)}'s signers and approvers. */
    org.julclang.state.testkit.TxModel signedAndApproved(String method, org.julclang.state.testkit.TxModel tx) {
        if (signers != null) {
            tx.signers.clear();
            for (byte[] k : signers) tx.signers.add(k);
        }
        if (approvers != null && !kindOf(method).equals("init")) {
            // The approval names what the call spends: the instance, or (an owned or keyed object) the object's token.
            byte[] target = tx.token != null ? tx.token : harness.instanceId();
            var a = new org.julclang.state.api.Approval(harness.policy(), target, BigInteger.valueOf(spendTag(method)));
            var data = StateHarness.data(new org.julclang.state.api.Approvals(JulcList.<org.julclang.state.api.Approval>empty().prepend(a)));
            // #245 r4 C117: the approval's policy is a typed own-script reference of this Approvals redeemer, bound at each
            // governor's withdrawal (its authorisation role), and nowhere else.
            own.encoded(data, approvalPaths(data));
            for (byte[] h : approvers) tx.withdrawals.put(new Credential.ScriptCredential(new ScriptHash(h)), data);
        }
        return tx;
    }

    /**
     * #245 r4 C117: the paths of an Approvals redeemer's ({@code Constr 0 [[Constr 0 [B policy, B target, I action], ...]]})
     * policies equal to this contract's script hash: {@code [0, i, 0]}.
     */
    List<int[]> approvalPaths(org.julclang.core.PlutusData approvals) {
        var out = new ArrayList<int[]>();
        if (harness != null && approvals instanceof org.julclang.core.PlutusData.ConstrData c && c.fields().size() == 1
                && c.fields().get(0) instanceof org.julclang.core.PlutusData.ListData l) {
            for (int i = 0; i < l.items().size(); i++) {
                if (l.items().get(i) instanceof org.julclang.core.PlutusData.ConstrData a && !a.fields().isEmpty()
                        && a.fields().get(0) instanceof org.julclang.core.PlutusData.BytesData b && java.util.Arrays.equals(b.value(), harness.policy())) {
                    out.add(new int[]{0, i, 0});
                }
            }
        }
        return out;
    }

    /** Whether a method of the generated contract takes the params (M2b). */
    boolean takesParams(String method) {
        for (Class<?> c : method(method).getParameterTypes()) if (c.getSimpleName().equals("Config") && c.getEnclosingClass() == cls) return true;
        return false;
    }

    /** An interpreter outcome's events as the generated Java's list (empty when none). */
    @SuppressWarnings("unchecked")
    JulcList<Object> events(Interpreter.Outcome o) {
        return o == null ? JulcList.empty() : (JulcList<Object>) java(o.events());
    }

    /**
     * #101 review C2: what a refused owned action's body would produce without the defence a vector targets (its next
     * object and events). Set, the validator's transaction for the refusal proposes it, so the validator must refuse the
     * outcome itself (an unchanged object could be refused for another reason); the next check consumes it.
     */
    Rec unguardedNext;
    List<Object> unguardedEvents;

    FourWay unguarded(Rec next, List<Object> events) {
        this.unguardedNext = next;
        this.unguardedEvents = events;
        return this;
    }

    /** #112 review C2: the payouts a refused keyed call's body would make without the defence (null: none). */
    List<Interpreter.Payment> unguardedPays;

    FourWay unguarded(Rec next, List<Object> events, List<Interpreter.Payment> pays) {
        this.unguardedPays = pays;
        return unguarded(next, events);
    }

    /**
     * A transition's result as the runtime encodes it: Constr 0 [Some(next) | None, payouts], and (M2b) its events when the
     * contract has any (the step's last field).
     */
    String encoded(Object next, JulcList<Payout> pays, JulcList<?> evs) {
        if (!events) return result(next, pays);
        var ps = new ArrayList<PlutusData>();
        if (pays != null) for (Payout p : pays) ps.add(data(p));
        var es = new ArrayList<PlutusData>();
        if (evs != null) for (Object e : evs) es.add(data(e));
        PlutusData n = next == null ? ConstrPlutusData.of(1) : ConstrPlutusData.of(0, data(next));
        return ConstrPlutusData.of(0, n, com.bloxbean.cardano.client.plutus.spec.ListPlutusData.builder().plutusDataList(ps).build(),
                com.bloxbean.cardano.client.plutus.spec.ListPlutusData.builder().plutusDataList(es).build()).serializeToHex();
    }

    boolean hasMaps() {
        return !bigMaps.isEmpty();
    }

    // ------------------------------------------------------------------ values

    static Bytes b(byte[] x) {
        return Bytes.of(x);
    }

    static Rec rec(String type, Object... fields) {
        return new Rec(type, List.of(fields));
    }

    static Tx tx(byte[] caller, long received, long balance, BigInteger from, BigInteger to) {
        return new Tx(Bytes.of(caller), BigInteger.valueOf(received), BigInteger.valueOf(balance), from, to);
    }

    /** A map's stored entry: an Int as its minimal big-endian bytes (MerkleMaps.putInt), Bytes as they are. */
    static byte[] stored(Object v) {
        return v instanceof BigInteger i ? Builtins.integerToByteString(true, 0, i) : ((Bytes) v).bytes();
    }

    /** The root of a map holding {@code m}'s contents, its nodes written to this harness's store. */
    byte[] root(Map<Bytes, Object> m) {
        if (m.isEmpty()) return Mpf.emptyRoot();
        var sorted = new TreeMap<String, byte[]>();
        m.forEach((k, v) -> sorted.put(HEX.formatHex(k.bytes()), stored(v)));
        JulcList<MapEntry> net = JulcList.empty();
        for (var e : sorted.descendingMap().entrySet()) net = net.prepend(new MapEntry(HEX.parseHex(e.getKey()), true, e.getValue()));
        byte[] root = new MerkleSupport.TrieProver(store).write(Mpf.emptyRoot(), net).root();
        contents.put(HEX.formatHex(root), sorted);
        return root;
    }

    /** An interpreter value as the generated Java's value (records and variants by their generated classes). */
    Object java(Object v) {
        return java(v, cls);
    }

    /** The same, with records and variants as nested classes of {@code c} (the port's, or its Java example's). */
    Object java(Object v, Class<?> c) {
        // #245 r3 C106: a top-level value's own-script references, declared by its D5 encoding (the codec's form of the Java
        // value); a value with no such encoding declares none, so a mention it makes is refused, never renamed.
        // #245 r4 C115: a record only (a state, a shared state, an object): the harness encodes it into a datum, where it is
        // bound (an own-address input's or output's inline datum). Any other value declares nothing here.
        if (javaDepth++ == 0 && harness != null && v instanceof Rec) {
            try {
                var e = encode(v);
                own.state(e.data(), e.paths(), e.wires());
            } catch (RuntimeException noDataForm) {
                // nothing declared
            }
        }
        try {
            return javaNode(v, c);
        } finally {
            javaDepth--;
        }
    }

    /** {@link #java(Object, Class)}'s depth: 0 outside it. */
    private int javaDepth;

    private Object javaNode(Object v, Class<?> c) {
        try {
            return switch (v) {
                case BigInteger i -> i;
                case Boolean x -> x;
                case Bytes x -> x.bytes();
                case Opt o -> o.present() ? Optional.of(java(o.value(), c)) : Optional.empty();
                case List<?> l -> {
                    if (l.isEmpty()) yield JulcList.empty();
                    var xs = new ArrayList<Object>();
                    for (Object x : l) xs.add(java(x, c));
                    yield JulcList.of(xs.toArray());
                }
                case MapV m -> {
                    // JulcMap.insert prepends: insert from the last key, so the map keeps the canonical order.
                    JulcMap<Object, Object> out = JulcMap.empty();
                    for (int i = m.keys().size() - 1; i >= 0; i--) out = out.insert(java(m.keys().get(i), c), java(m.values().get(i), c));
                    yield out;
                }
                // The stored form: the root of the contents now, no reads or writes.
                case BigMapV m -> new MerkleMap(root(m.now()), JulcList.empty(), JulcList.empty());
                case ValueV x -> value(x);
                case CredV x -> credential(x);
                case AddrV x -> new Address(credential(x.payment()), x.stake().present() ? Optional.of(staking(x.stake().value())) : Optional.empty());
                // M2c: an instance of another contract (a params field), the API's ForeignInstance.
                case InstV x -> new ForeignInstance(x.policy().bytes(), x.id().bytes());
                case Rec r -> {
                    // The Java example's state record may have another name (dex's Pool; M2).
                    String type = c == reference && r.type().equals("State") ? referenceState : r.type();
                    // M2c: another contract's type (Oracle.State) is a nested class of that contract, in the same package;
                    // M4: a library's type is a nested class of its library (recordClass).
                    Class<?> rc = type.contains(".") ? load(c.getPackageName() + "." + type.replace('.', '$'))
                            : recordClass(c, type);
                    var comps = rc.getRecordComponents();
                    var types = new Class<?>[comps.length];
                    var vals = new Object[comps.length];
                    for (int i = 0; i < comps.length; i++) {
                        types[i] = comps[i].getType();
                        vals[i] = java(r.fields().get(i), c);
                    }
                    yield rc.getDeclaredConstructor(types).newInstance(vals);
                }
                default -> throw new IllegalArgumentException("value " + v);
            };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A record's or variant's class: the program's own, else an imported {@code .jsc} or Java library's (M4). */
    Class<?> recordClass(Class<?> c, String type) throws ClassNotFoundException {
        try {
            return load(c.getName() + "$" + type);
        } catch (ClassNotFoundException e) {
            for (String lib : libraries) {
                try {
                    return load(lib + "$" + type);
                } catch (ClassNotFoundException ignored) {
                    // the next library
                }
            }
            throw e;
        }
    }

    /**
     * An interpreter value as data by D5's rules, written here independently of the runtime's codec: records Constr 0,
     * a variant Constr of its declaration index, Option Constr 0 [x] / Constr 1 [], Bool Constr 0/1, lists, and maps
     * as pairs in the value's own order. Arguments cross this way, so a map that is not canonical, or has a duplicate
     * key, reaches the transition program and the validator as an attacker would send it (J15).
     */
    org.julclang.core.PlutusData raw(Object v) {
        return raw(v, null);
    }

    /** {@link #raw}, the encoding bound only at {@code place} when given (#262 r13 C405). */
    private org.julclang.core.PlutusData raw(Object v, AikenLeg.OwnScope.Place place) {
        if (rawFound != null) return rawNode(v);   // inside a top-level value's encoding
        var e = encode(v);
        own.encoded(e.data(), e.paths(), e.wires(), place);   // #245 r4 C115: bound where this very data object sits in a transaction
        return e.data();
    }

    /**
     * #262 r12: argument {@code i} of {@code method}, as {@link #raw}, typed by the method's declared parameter type: a byte
     * string the test built as the own policy is a reference only at a {@code Hash} position ({@link #rawType}). #262 r13
     * C405: it is field {@code field} of a redeemer of constructor {@code tag}; on an M4 contract ({@link #strictOwn}) its
     * references bind only there, so the encoding moved into another argument (or anywhere else) declares nothing.
     */
    org.julclang.core.PlutusData rawArg(String method, int i, Object v, java.math.BigInteger tag, int field) {
        String before = rawTop;
        rawTop = interp.paramType(method, i);
        try {
            return raw(v, strictOwn() ? new AikenLeg.OwnScope.Place(tag.intValueExact(), field) : null);
        } finally {
            rawTop = before;
        }
    }

    /**
     * #262 r13 C405: whether this FourWay's own-script references are M4's strict ones: an M4 contract of examples/dsl
     * ({@link AikenLeg#M4}). There a byte string built as the own policy is a reference only at a position declared
     * {@code Hash} (an untyped position declares nothing), and an argument's references bind only at its own place in its
     * redeemer. The earlier legs keep their reviewed provenance rule (an untyped position by provenance alone).
     */
    boolean strictOwn() {
        return PKG.equals(pkg) && AikenLeg.M4.contains(name);
    }

    /** #245 r4 C117: a top-level value's encoding, its own-script reference paths and the paths of its wire values naming the script. */
    record Encoded(org.julclang.core.PlutusData data, List<int[]> paths, List<int[]> wires) {
    }

    /** A top-level value's D5 encoding, and the paths in it of its typed own-script references (#245 r3 C106). */
    private Encoded encode(Object v) {
        rawFound = new ArrayList<>();
        rawWires = new ArrayList<>();
        rawType = rawTop;
        try {
            var out = rawNode(v);
            return new Encoded(out, List.copyOf(rawFound), List.copyOf(rawWires));
        } finally {
            rawFound = null;
            rawWires = null;
            rawType = null;
            rawAt.clear();
        }
    }

    /**
     * #245 r4 C115: a byte string naming this contract's script, with provenance: the only byte string the encoder takes
     * for a typed own-script reference (by its identity; an equal byte string built otherwise is ordinary bytes, so a
     * mention of it in a payload is refused, never renamed).
     */
    Bytes ownPolicy() {
        Bytes b = Bytes.of(harness.policy().clone());
        ownMarked.add(b);
        return b;
    }

    private final java.util.Set<Bytes> ownMarked = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** {@link #harness}'s evaluation of {@code tx} with the references bound to it active (#245 r4 C115, C116). */
    /** #245 r4 C116: the attack suite's evaluations, each with its own transaction's references bound ({@link #scoped}). */
    final org.julclang.state.testkit.Attacks.Around AROUND = new org.julclang.state.testkit.Attacks.Around() {
        @Override
        public <T> T run(org.julclang.state.testkit.TxModel tx, java.util.function.Supplier<T> evaluation) {
            return scoped(tx, List.of(), evaluation);
        }
    };

    StateHarness.Verdict eval(org.julclang.state.testkit.TxModel tx) {
        return scoped(tx, List.of(), () -> harness.evaluate(tx));
    }

    /**
     * #253 r6 C219 (V616's all-constructor inventory, on M1/M2): BurnInstance (onlyBurns) on a contract with no destroy. The
     * MINT script accepts a context burning the instance token (-1) while the state input's spend (any redeemer: no arm
     * continues nothing) is refused; rule 8 edits each script evaluation both validators accept, so the MINT arm is edited.
     * Burning two under BurnInstance is refused by the MINT script.
     */
    void burnTheInstance(Rec state, byte[] signer) throws Exception {
        Object s = java(state);
        var live = harness.live(s, BigInteger.valueOf(3_000_000));
        var tx = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.DESTROY);
        tx.token = harness.instanceId();
        tx.inputs.add(new TxInInfo(live.ref(), harness.stateOut(s, live.lovelace())));
        tx.spendRedeemers.put(live.ref(), org.julclang.core.PlutusData.constr(0));
        var policy = new org.julclang.ledger.PolicyId(harness.policy());
        tx.mint = Value.singleton(policy, new org.julclang.ledger.TokenName(harness.instanceId()), BigInteger.ONE.negate());
        tx.mintRedeemer = StateHarness.data(construct("BurnInstance", List.of()));
        tx.outputs.add(new TxOut(StateHarness.pkhAddress(signer), Value.lovelace(live.lovelace()), new OutputDatum.NoOutputDatum(), Optional.empty()));
        tx.signers.add(signer);
        var v = eval(tx);
        org.junit.jupiter.api.Assertions.assertTrue(v.results().get("MINT").isSuccess(), name + ": the burn alone: " + v);
        org.junit.jupiter.api.Assertions.assertFalse(v.spend(live.ref()).isSuccess(), name + ": the spend: " + v);
        var two = tx.copy();
        two.mint = Value.singleton(policy, new org.julclang.ledger.TokenName(harness.instanceId()), BigInteger.TWO.negate());
        org.junit.jupiter.api.Assertions.assertFalse(eval(two).results().get("MINT").isSuccess(), name + ": burning two");
    }

    /**
     * #245 r4 C115, C116: {@code run} (an evaluation of {@code tx}, whose evaluated purpose's redeemer, when the harness
     * takes it apart from the transaction, is {@code current}) with this FourWay's encodings bound to {@code tx}'s slots
     * ({@link AikenLeg.OwnScope#place}) as the active references, restored after it.
     */
    <T> T scoped(org.julclang.state.testkit.TxModel tx, List<org.julclang.core.PlutusData> current, java.util.function.Supplier<T> run) {
        return own.within(harness == null ? AikenLeg.OwnRefs.NONE : own.place(tx, current, harness.policy()), run);
    }

    /**
     * #245 r3 C106: this FourWay's typed own-script references for the evaluation it is building ({@link AikenLeg.OwnScope}):
     * declared by {@link #raw} for each top-level value it encodes, captured by the leg's observer, cleared when the
     * evaluation (or the call) ends.
     */
    final AikenLeg.OwnScope own = new AikenLeg.OwnScope();
    /** #245 r4 C118: a generated program's Aiken description (its arms, for rule 8's classifier); null: read from the build. */
    String aikenDescription;
    /** The position in the top-level value {@link #raw} is encoding, and the own-script references found in it so far. */
    private final java.util.ArrayDeque<Integer> rawAt = new java.util.ArrayDeque<>();
    private List<int[]> rawFound;
    /** #245 r4 C117: the paths of the wire values (a typed Value) naming this contract's policy, in the value being encoded. */
    private List<int[]> rawWires;

    /** A typed own-script reference at the current position followed by {@code tail}. */
    private void ownAt(int... tail) {
        int[] p = new int[rawAt.size() + tail.length];
        int k = 0;
        for (int i : rawAt) p[k++] = i;
        for (int i : tail) p[k++] = i;
        rawFound.add(p);
    }

    /**
     * #262 r12: the declared type at the position being encoded (.jsc's form, {@link Interpreter#fieldType}), or null where no
     * declaration types it (a value a test encodes on its own). A byte string built as the own policy ({@link #ownPolicy})
     * is a reference at a {@code Hash} position, and (as before, by provenance alone) at an untyped one; at a position
     * declared otherwise ({@code Bytes}, {@code Key}) it is ordinary bytes, so a mention of it is refused, never renamed.
     */
    private String rawType;
    /** The declared type of the top-level value {@link #raw} encodes next ({@link #rawArg}), or null. */
    private String rawTop;

    /** Child {@code i} of the current position, encoded, whose declared type is {@code type} (null: untyped). */
    private org.julclang.core.PlutusData rawChild(int i, Object v, String type) {
        rawAt.addLast(i);
        String before = rawType;
        rawType = type;
        try {
            return rawNode(v);
        } finally {
            rawType = before;
            rawAt.removeLast();
        }
    }

    /** Child {@code i} of the current position, untyped (#262 r12: a value no declaration types). */
    private org.julclang.core.PlutusData rawChild(int i, Object v) {
        return rawChild(i, v, null);
    }

    /**
     * #262 r12: the type argument {@code k} of declared type {@code t} when it is {@code <outer><...>}, else null:
     * {@code Option<Hash>}, {@code List<Hash>}: 0; {@code Map<K, V>}: 0 the key, 1 the value.
     */
    static String typeArg(String t, String outer, int k) {
        if (t == null || !t.startsWith(outer + "<") || !t.endsWith(">")) return null;
        String in = t.substring(outer.length() + 1, t.length() - 1);
        int depth = 0;
        var parts = new ArrayList<String>();
        int from = 0;
        for (int i = 0; i < in.length(); i++) {
            char ch = in.charAt(i);
            if (ch == '<') depth++;
            else if (ch == '>') depth--;
            else if (ch == ',' && depth == 0) {
                parts.add(in.substring(from, i).trim());
                from = i + 1;
            }
        }
        parts.add(in.substring(from).trim());
        return k < parts.size() ? parts.get(k) : null;
    }

    private org.julclang.core.PlutusData rawNode(Object v) {
        return switch (v) {
            case BigInteger i -> org.julclang.core.PlutusData.integer(i);
            case Boolean x -> org.julclang.core.PlutusData.constr(x ? 1 : 0);
            case Bytes x -> {
                // #245 r2 C101, r3 C106, r4 C115: a byte string the test built as this contract's own hash ({@link #ownPolicy},
                // by identity: its provenance) is a typed own-script reference, at this position only.
                // #262 r12: typed: only at a Hash position (or an untyped one); never at a position declared Bytes or Key.
                // #262 r13 C405: on an M4 contract (strictOwn) an untyped position declares nothing.
                if (harness != null && ownMarked.contains(x) && java.util.Arrays.equals(x.bytes(), harness.policy())
                        && (rawType == null ? !strictOwn() : rawType.equals("Hash"))) ownAt();
                yield org.julclang.core.PlutusData.bytes(x.bytes());
            }
            case Opt o -> o.present() ? org.julclang.core.PlutusData.constr(0, rawChild(0, o.value(), typeArg(rawType, "Option", 0)))
                    : org.julclang.core.PlutusData.constr(1);
            case List<?> l -> {
                var xs = new ArrayList<org.julclang.core.PlutusData>(l.size());
                String elem = typeArg(rawType, "List", 0);
                for (int i = 0; i < l.size(); i++) xs.add(rawChild(i, l.get(i), elem));
                yield new org.julclang.core.PlutusData.ListData(xs);
            }
            case MapV m -> {
                var pairs = new ArrayList<org.julclang.core.PlutusData.Pair>();
                String kt = typeArg(rawType, "Map", 0), vt = typeArg(rawType, "Map", 1);
                for (int i = 0; i < m.keys().size(); i++) pairs.add(new org.julclang.core.PlutusData.Pair(rawChild(2 * i, m.keys().get(i), kt), rawChild(2 * i + 1, m.values().get(i), vt)));
                yield new org.julclang.core.PlutusData.MapData(pairs);
            }
            case Rec r -> {
                var fs = new ArrayList<org.julclang.core.PlutusData>(r.fields().size());
                for (int i = 0; i < r.fields().size(); i++) fs.add(rawChild(i, r.fields().get(i), interp.fieldType(r.type(), i)));
                yield new org.julclang.core.PlutusData.ConstrData(interp.tag(r.type()), fs);
            }
            // #262 r12: a BigMap state field as the harness stores it (its root, no reads or writes): a state holding one has
            // a data form, so its own-script references are declared (java(), OwnScope#state) as any state's are.
            case BigMapV m -> StateHarness.data(new MerkleMap(root(m.now()), JulcList.empty(), JulcList.empty()));
            // M2c (D5): a value as data, in its wire form: each policy's token names by their encoding (shorter first, then
            // bytewise), as cardano-client-lib writes a datum; written here from the rule, independently of ValueAdapter.toWire.
            case ValueV x -> {
                // #245 r4 C117: a typed Value naming this contract's policy is a wire value at this position: the runtime
                // writes it for the other script with the policy renamed (in ledger order), so it is declared here.
                if (harness != null && rawWires != null && x.entries().containsKey(HEX.formatHex(harness.policy()))) {
                    int[] w = new int[rawAt.size()];
                    int k = 0;
                    for (int i : rawAt) w[k++] = i;
                    rawWires.add(w);
                }
                var ps = new ArrayList<org.julclang.core.PlutusData.Pair>();
                for (var p : x.entries().entrySet()) {
                    var names = new ArrayList<>(p.getValue().keySet());
                    names.sort(java.util.Comparator.comparingInt(String::length).thenComparing(java.util.Comparator.naturalOrder()));
                    var ts = new ArrayList<org.julclang.core.PlutusData.Pair>();
                    for (String nm : names) ts.add(new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(HEX.parseHex(nm)),
                            org.julclang.core.PlutusData.integer(p.getValue().get(nm))));
                    ps.add(new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(HEX.parseHex(p.getKey())),
                            new org.julclang.core.PlutusData.MapData(ts)));
                }
                yield new org.julclang.core.PlutusData.MapData(ps);
            }
            case CredV x -> {
                // A script credential of this contract's own hash: its hash (field 0) is a typed own-script reference.
                if (x.script() && harness != null && java.util.Arrays.equals(x.hash().bytes(), harness.policy())) ownAt(0);
                yield org.julclang.core.PlutusData.constr(x.script() ? 1 : 0, org.julclang.core.PlutusData.bytes(x.hash().bytes()));
            }
            case AddrV x -> org.julclang.core.PlutusData.constr(0, rawChild(0, x.payment()), x.stake().present()
                    ? org.julclang.core.PlutusData.constr(0, x.stake().value() instanceof StakeHash h ? org.julclang.core.PlutusData.constr(0, stakeHash(h))
                    : org.julclang.core.PlutusData.constr(1, org.julclang.core.PlutusData.integer(((StakePtr) x.stake().value()).slot()),
                            org.julclang.core.PlutusData.integer(((StakePtr) x.stake().value()).txIndex()),
                            org.julclang.core.PlutusData.integer(((StakePtr) x.stake().value()).certIndex())))
                    : org.julclang.core.PlutusData.constr(1));
            // M2c: an instance, as the API's ForeignInstance encodes (Constr 0 [policy, instance]).
            case InstV x -> org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.bytes(x.policy().bytes()),
                    org.julclang.core.PlutusData.bytes(x.id().bytes()));
            default -> throw new IllegalArgumentException("no argument form for " + v);
        };
    }

    /** A staking hash's credential, at its place in an address: field 1 (the staking option), 0, 0. */
    private org.julclang.core.PlutusData stakeHash(StakeHash h) {
        rawAt.addLast(1);
        rawAt.addLast(0);
        try {
            return rawChild(0, h.credential());
        } finally {
            rawAt.removeLast();
            rawAt.removeLast();
        }
    }

    // ------------------------------------------------------------------ native assets (M2)

    /** An interpreter value as the ledger's (canonical, in ledger order: Assets builds it so). */
    static Value value(ValueV v) {
        Value out = Assets.none();
        for (var p : v.entries().entrySet()) {
            for (var t : p.getValue().entrySet()) out = Assets.add(out, Assets.of(HEX.parseHex(p.getKey()), HEX.parseHex(t.getKey()), t.getValue()));
        }
        return out;
    }

    /** A ledger value as the interpreter's. */
    static ValueV valueV(Value v) {
        var m = new TreeMap<String, TreeMap<String, BigInteger>>();
        Assets.read(v).forEach((p, ts) -> m.put(p, new TreeMap<>(ts)));
        return new ValueV(m);
    }

    static Credential credential(CredV c) {
        return c.script() ? new Credential.ScriptCredential(new ScriptHash(c.hash().bytes())) : new Credential.PubKeyCredential(new PubKeyHash(c.hash().bytes()));
    }

    static StakingCredential staking(Object s) {
        return s instanceof StakeHash h ? new StakingCredential.StakingHash(credential(h.credential()))
                : new StakingCredential.StakingPtr(((StakePtr) s).slot(), ((StakePtr) s).txIndex(), ((StakePtr) s).certIndex());
    }

    /** The transaction with the native assets the call sees: offered and held, under this harness's policy and instance. */
    Tx funds(Tx t, ValueV received, ValueV held) {
        return t.withFunds(new FundsV(received, held, Bytes.of(harness.policy()), Bytes.of(harness.instanceId())));
    }

    /** The Funds a JVM method gets for a transaction (none offered and none held when it does not say). */
    Funds javaFunds(Tx t) {
        FundsV f = t.funds();
        // M2c: the deposits a receiving action sees, as the registry's claims (on this call's output, from the input the
        // harness spends, each memo as D5 encodes it; an untyped receiver's memo is any data).
        JulcList<DepositClaim> ds = JulcList.empty();
        for (int k = f.deposits().size() - 1; k >= 0; k--) {
            DepositV d = f.deposits().get(k);
            ds = ds.prepend(new DepositClaim(BigInteger.ZERO, depositor(k), value(d.value()), rawMemos != null ? rawMemos.get(k) : memoData(d.memo())));
        }
        return new Funds(f.policy().bytes(), f.self().bytes(), value(f.received()), value(f.held()), ds);
    }

    /** While {@link #jvmRaw} runs: the deposits' memos as raw data, in place of the honest ones. */
    private List<org.julclang.core.PlutusData> rawMemos;

    /**
     * M2c: the JVM leg of a receiving call whose deposits' memos are raw data ({@code memos}, one per deposit of {@code t}),
     * as {@link #receiverRaw} hands them to the transition program: "refused" (a RequireException or an arithmetic failure),
     * the step as the other legs encode it, or the exception the generated Java threw otherwise ("threw: …").
     */
    String jvmRaw(String method, Rec state, Tx t, List<org.julclang.core.PlutusData> memos) throws Exception {
        rawMemos = memos;
        lastJvmThrow = null;
        try {
            return jvm(method, state, List.of(), t);
        } catch (RuntimeException e) {
            lastJvmThrow = e;
            return "threw: " + e;
        } finally {
            rawMemos = null;
        }
    }

    /** The last JVM call's raw result (null when it refused): its next state is {@code nextState(r)}. */
    Object lastJvmResult;
    /**
     * ADR-0026 I8 (#245 C85): the JVM's refusal of the last {@link #jvm} call, kept: a {@code require}'s key (the
     * RequireException's message), {@link #NO_KEY} for a builtin's or an arithmetic failure, null when it accepted.
     */
    String lastJvmKey;
    static final String NO_KEY = "\u0000no key";
    private String invokeRefusal;

    /** The next state of a JVM result (the record itself, or an outcome's state). */
    static Object nextStateOf(Object r) throws Exception {
        return nextState(r);
    }

    /** The exception the last {@link #jvmRaw} threw (its class and stack, for a caller that classifies it), or null. */
    RuntimeException lastJvmThrow;

    /** M2c: the k-th depositor's input in a receiver's transaction (the registry names it as a claim's by). */
    static org.julclang.ledger.TxOutRef depositor(int k) {
        return new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x50 + k)), BigInteger.ZERO);
    }

    /** M2c: a memo as data: D5's encoding of the interpreter's value; an untyped receiver's (null) as Constr 0 []. */
    org.julclang.core.PlutusData memoData(Object memo) {
        return memo == null ? org.julclang.core.PlutusData.constr(0) : raw(memo);
    }

    /**
     * Funds as data, as the runtime writes them: cardano-client-lib's canonical CBOR, which orders a policy's token names
     * by their encoding (shorter first), not the ledger's way ({@code 01} before {@code 00ff}). The transition program
     * converts them back (ValueAdapter.fundsFromWire), as the validator converts the offered assets (review r1, C1).
     */
    org.julclang.core.PlutusData fundsData(Tx t) {
        return StateHarness.data(javaFunds(t));
    }

    /** Whether a method of the generated contract takes Funds. */
    boolean takesFunds(String method) {
        var ps = method(method).getParameterTypes();
        return ps.length > 0 && ps[ps.length - 1] == Funds.class;
    }

    JulcList<Send> sends(List<Interpreter.SendV> ss) {
        if (ss.isEmpty()) return JulcList.empty();
        var xs = new ArrayList<Send>();
        for (var x : ss) {
            AddrV a = x.to();
            // M2c: a datum, encoded independently here by D5's rules (J17), inline.
            OutputDatum d = x.datum() == null ? new OutputDatum.NoOutputDatum() : new OutputDatum.OutputDatumInline(StateHarness.data(raw(x.datum())));
            xs.add(new Send(new Address(credential(a.payment()), a.stake().present() ? Optional.of(staking(a.stake().value())) : Optional.empty()),
                    value(x.value()), d));
        }
        return JulcList.of(xs.toArray(new Send[0]));
    }

    /** M2c: an outcome's deposits as the API's Deposit list (each memo encoded independently by D5's rules). */
    JulcList<Deposit> deposits(List<DepositOut> ds) {
        if (ds == null || ds.isEmpty()) return JulcList.empty();
        var xs = new ArrayList<Deposit>();
        for (var d : ds) xs.add(new Deposit(d.target().policy().bytes(), d.target().id().bytes(), value(d.value()), StateHarness.data(raw(d.memo()))));
        return JulcList.of(xs.toArray(new Deposit[0]));
    }

    /**
     * An asset-aware transition's result, as its transition program returns it (a step): Constr 0 [next as an option,
     * payouts, sends, mint, accepted, deposits], encoded by JuLC's writer, which keeps a value's ledger order.
     */
    static String step(Object next, JulcList<Payout> payouts, JulcList<Send> sends, Value mint, Value accepted) {
        return step(next, payouts, sends, mint, accepted, null);
    }

    /** The same, with (M2b) the events last when {@code evs} is not null (a contract with events). */
    static String step(Object next, JulcList<Payout> payouts, JulcList<Send> sends, Value mint, Value accepted, JulcList<?> evs) {
        return step(next, payouts, sends, mint, accepted, evs, null);
    }

    /** The same, with (M2c) the deposits in their place (empty when null). */
    static String step(Object next, JulcList<Payout> payouts, JulcList<Send> sends, Value mint, Value accepted, JulcList<?> evs,
                       JulcList<Deposit> deposits) {
        var ps = new ArrayList<org.julclang.core.PlutusData>();
        if (payouts != null) for (Payout p : payouts) ps.add(StateHarness.data(p));
        var ss = new ArrayList<org.julclang.core.PlutusData>();
        if (sends != null) {
            for (Send x : sends) ss.add(org.julclang.core.PlutusData.constr(0, x.to().toPlutusData(), x.value().toPlutusData(), x.datum().toPlutusData()));
        }
        var n = next == null ? org.julclang.core.PlutusData.constr(1) : org.julclang.core.PlutusData.constr(0, StateHarness.data(next));
        var fs = new ArrayList<>(List.of(n, new org.julclang.core.PlutusData.ListData(ps), new org.julclang.core.PlutusData.ListData(ss),
                (mint == null ? Assets.none() : mint).toPlutusData(), (accepted == null ? Assets.none() : accepted).toPlutusData(),
                new org.julclang.core.PlutusData.ListData(depositsData(deposits))));
        if (evs != null) {
            var es = new ArrayList<org.julclang.core.PlutusData>();
            for (Object e : evs) es.add(StateHarness.data(e));
            fs.add(new org.julclang.core.PlutusData.ListData(es));
        }
        var d = new org.julclang.core.PlutusData.ConstrData(0, fs);
        return HEX.formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(d));
    }

    /**
     * M2c: deposits as a transition program's step holds them: each value as the method returns it (the ledger's order,
     * as a step's sends, mint and accepted are written here), each memo the data the method built (a Value in it in its
     * wire form, D5).
     */
    static List<org.julclang.core.PlutusData> depositsData(JulcList<Deposit> ds) {
        var out = new ArrayList<org.julclang.core.PlutusData>();
        if (ds != null) {
            for (Deposit d : ds) {
                out.add(org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.bytes(d.policy()),
                        org.julclang.core.PlutusData.bytes(d.instance()), d.value().toPlutusData(), d.memo()));
            }
        }
        return out;
    }

    /** A component of a result record, or null when the record has none. */
    static Object component(Object r, String name) {
        try {
            return r.getClass().getMethod(name).invoke(r);
        } catch (NoSuchMethodException e) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private org.julclang.core.PlutusData rawArgs(List<Object> args) {
        return new org.julclang.core.PlutusData.ConstrData(0, args.stream().map(this::raw).toList());
    }

    static Ctx ctx(Tx t) {
        return t == null ? null : new Ctx(t.caller().bytes(), t.received(), t.balance(), t.validFrom(), t.validTo());
    }

    static JulcList<Payout> payouts(List<Interpreter.Payment> ps) {
        if (ps.isEmpty()) return JulcList.empty();
        var xs = new ArrayList<Payout>();
        for (var p : ps) xs.add(new Payout(p.to().bytes(), p.lovelace()));
        return JulcList.of(xs.toArray(new Payout[0]));
    }

    // ------------------------------------------------------------------ the legs

    /**
     * The interpreter's transition alone (no modifiers, semantics §2.6: what the JVM method and the transition program
     * compute), encoded as the runtime encodes a transition's result; "refused" when it fails.
     */
    String interpreted(String method, Rec state, List<Object> args, Tx t) {
        Interpreter.Outcome o;
        try {
            o = interp.transition(method, state, args, t);
        } catch (Interpreter.Refused e) {
            return "refused";
        }
        return encode(method, o);
    }

    /** An interpreter's outcome (either interpreter's: {@link JsLeg}) encoded as the runtime encodes a transition's result. */
    String encode(String method, Interpreter.Outcome o) {
        // M3c (ADR-0010 D1): a withdraw handler's result is its sends; certify's, vote's and propose's their Bool.
        switch (interp.kind(method)) {
            case "withdraw" -> {
                return "ok:" + PurposeLegs.sendsHex(sends(o.sends()));
            }
            case "certify", "vote", "propose" -> {
                return "ok:" + o.value();
            }
            default -> {
            }
        }
        if (assets && !kindOf(method).equals("view")) {
            return "ok:" + step(kindOf(method).equals("destroy") ? null : java(o.value()), payouts(o.payouts()), sends(o.sends()),
                    value(o.mint()), value(o.accepted()), events ? events(o) : null, deposits(o.deposits()));
        }
        return switch (kindOf(method)) {
            case "view" -> "ok:" + data(java(o.value())).serializeToHex();
            case "destroy" -> "ok:" + encoded(null, payouts(o.payouts()), events(o));
            default -> "ok:" + encoded(java(o.value()), payouts(o.payouts()), events(o));
        };
    }

    private Method method(String method) {
        Method m = null;
        for (Method x : cls.getDeclaredMethods()) if (x.getName().equals(method) && java.lang.reflect.Modifier.isStatic(x.getModifiers())) m = x;
        assertNotNull(m, method);
        return m;
    }

    /** A JVM call's raw result, or null when it is refused (a Require, or an arithmetic failure). */
    private Object invoke(String method, Object state, List<Object> args, Tx t) throws Exception {
        var call = new ArrayList<Object>();
        if (state != null) call.add(state);
        // M3a: an owned method's shared state and a move's destination right after its object (ADR-0003 D1, ADR-0012 D3).
        if (interp.takesShared(method)) call.add(java(t.shared()));
        if (interp.takesInto(method)) call.add(java(t.into()));
        // M2b: the params directly after the state (first in an init).
        if (takesParams(method)) call.add(java(params));
        // M2c: the read states directly after the params (ADR-0011 D2), as the transaction's reference inputs give them.
        for (String f : interp.reads(method)) call.add(java(t.reads().get(f)));
        // M3c (ADR-0011 D4): an init migrate's adopted state, after the params, as the spent instance holds it.
        if (interp.adoptsFrom(method) != null) call.add(java(t.prior().state()));
        for (int i = 0; i < args.size(); i++) {
            call.add(java(args.get(i)));
            // M3a3: an admits action's arriving object, after its first argument (the object's id).
            if (i == 0 && interp.readsArriving(method)) call.add(java(t.arriving()));
        }
        if (interp.usesTx(method)) call.add(ctx(t));
        if (takesFunds(method)) call.add(javaFunds(t));
        try {
            return method(method).invoke(null, call.toArray());
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RequireException r) {
                invokeRefusal = r.getMessage();
                return null;
            }
            if (e.getCause() instanceof ArithmeticException) {
                invokeRefusal = NO_KEY;
                return null;
            }
            // A builtin's failure on the JVM (as on-chain): integerToByteString past 8,192 bytes (review C4).
            if (e.getCause() instanceof IllegalArgumentException x && x.getMessage() != null && x.getMessage().startsWith("integerToByteString")) {
                invokeRefusal = NO_KEY;
                return null;
            }
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw e;
        }
    }

    /** Runs a JVM call with map reads served from this harness's store; RuntimeException-free. */
    private Object run(MerkleSupport ms, String method, Object state, List<Object> args, Tx t) throws Exception {
        Object[] out = new Object[1];
        Exception[] err = new Exception[1];
        ms.run(() -> {
            try {
                out[0] = invoke(method, state, args, t);
            } catch (Exception e) {
                err[0] = e;
            }
            return null;
        });
        if (err[0] != null) throw err[0];
        return out[0];
    }

    private static Object nextState(Object r) throws Exception {
        // M3a: an owned action's record is <T>Outcome; a creation that accepts returns Created or <T>Created (M3a2), an
        // action that takes assets Received or <T>Received: each holds the next value as its state.
        String n = r.getClass().getSimpleName();
        if (r.getClass().isRecord() && (n.endsWith("Outcome") || n.endsWith("Created") || n.endsWith("Received"))) {
            return r.getClass().getMethod("state").invoke(r);
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    private JulcList<Payout> outcomePayouts(Object r) {
        if (r instanceof JulcList<?> l) return (JulcList<Payout>) l;
        if (plainValue(r)) return null;
        return (JulcList<Payout>) component(r, "payouts");
    }

    /** A JVM result's events (M2b), or null when it has none. */
    private JulcList<?> outcomeEvents(Object r) {
        if (r instanceof JulcList<?> || plainValue(r)) return null;
        return (JulcList<?>) component(r, "events");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    String jvm(String method, Rec state, List<Object> args, Tx t) throws Exception {
        String kind = kindOf(method);
        Object before = state == null ? null : java(state);
        var ms = new MerkleSupport(store);
        invokeRefusal = null;
        Object r = run(ms, method, before, args, t);
        lastJvmResult = r;
        lastJvmKey = r == null ? invokeRefusal : null;
        if (r == null) return "refused";
        if (kind.equals("view")) return "ok:" + data(r).serializeToHex();
        // M3a2: the subject is the state or the method's owned type; its maps are stored as the runtime stores them.
        Class<?> subject = owned(method) ? ownedClass(method) : stateClass;
        if (assets) {
            if (kind.equals("destroy") || !keepsMaps(subject)) return "ok:" + jvmStep(r, kind, subject, events);
            Object next = subject.isInstance(r) ? r : component(r, "state");
            return "ok:" + jvmStep(r, kind, subject, events, stored(ms, method, subject, kind, before, next));
        }
        if (r instanceof JulcList<?> l) return "ok:" + encoded(null, (JulcList<Payout>) l, null);
        if (kind.equals("destroy")) return "ok:" + encoded(null, outcomePayouts(r), outcomeEvents(r));
        Object next = nextState(r);
        // The state the runtime stores: each map's new root, its witnesses dropped.
        if (keepsMaps(subject)) next = stored(ms, method, subject, kind, before, next);
        return "ok:" + encoded(next, outcomePayouts(r), outcomeEvents(r));
    }

    /** M3a2: {@code next} as the runtime stores it (each map's new root, its witnesses dropped), for the state or an object. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Object stored(MerkleSupport ms, String method, Class<?> subject, String kind, Object before, Object next) {
        return kind.equals("init") ? ms.prepareCreation(harness.policy(), (Class) subject, next, harness.seed()).stored()
                : ms.prepare(harness.policy(), (Class) subject, before, next, owned(method) ? StateHarness.OBJECT_REF : StateHarness.LIVE_REF).stored();
    }

    /** An asset-aware method's JVM result as a step (M2): the next state, payouts, sends, mint and accepted, read by name. */
    static String jvmStep(Object r, String kind, Class<?> stateClass) {
        return jvmStep(r, kind, stateClass, false);
    }

    /** The same; with {@code events} (M2b), the step's events last. */
    static String jvmStep(Object r, String kind, Class<?> stateClass, boolean events) {
        return jvmStep(r, kind, stateClass, events, kind.equals("destroy") || r instanceof JulcList<?> ? null
                : stateClass.isInstance(r) ? r : component(r, "state"));
    }

    /** The same, with the step's next value given (M3a2: as the runtime stores its maps). */
    @SuppressWarnings("unchecked")
    static String jvmStep(Object r, String kind, Class<?> stateClass, boolean events, Object next) {
        JulcList<?> none = events ? JulcList.empty() : null;
        if (r instanceof JulcList<?> l) return step(null, (JulcList<Payout>) l, null, null, null, none);
        if (stateClass.isInstance(r)) return step(next, null, null, null, null, none);
        JulcList<?> evs = events ? (JulcList<?>) component(r, "events") : null;
        return step(next, (JulcList<Payout>) component(r, "payouts"), (JulcList<Send>) component(r, "sends"), (Value) component(r, "mint"),
                (Value) component(r, "accepted"), events && evs == null ? none : evs, (JulcList<Deposit>) component(r, "deposits"));
    }

    /**
     * The transition program. With maps, by discovery rounds: each key it reads outside its proven reads comes back as a
     * {@code joust:read} trace; the reads are proven from the contents and the program runs again, until it reads nothing
     * new. The final result must equal the JVM's on the same reads, byte for byte; returned is what the interpreter's
     * outcome is compared with: "refused", or the JVM's result prepared as the runtime stores it.
     */
    String transition(String method, Rec state, List<Object> args, Tx t) throws Exception {
        String program = transitions.get(method);
        assertNotNull(program, name + " has no transition program " + method);
        var javaArgs = args.stream().map(this::java).toArray();
        PlutusData ctxData = interp.usesTx(method) ? data(ctx(t)) : NONE;
        Class<?> subject = owned(method) ? ownedClass(method) : stateClass;
        {
            // M2: a method with Funds takes them first in its arguments' record (the transition generator's leading fields).
            var in = rawArgs(args);
            // M3a3: a move's destination state and an admits action's arriving object lead the arguments, after the Funds.
            if (interp.takesInto(method) || interp.readsArriving(method)) {
                var fs = new ArrayList<org.julclang.core.PlutusData>();
                if (interp.takesInto(method)) fs.add(raw(t.into()));
                if (interp.readsArriving(method)) fs.add(raw(t.arriving()));
                fs.addAll(((org.julclang.core.PlutusData.ConstrData) in).fields());
                in = new org.julclang.core.PlutusData.ConstrData(0, fs);
            }
            if (takesFunds(method)) {
                var fs = new ArrayList<org.julclang.core.PlutusData>(List.of(fundsData(t)));
                fs.addAll(((org.julclang.core.PlutusData.ConstrData) in).fields());
                in = new org.julclang.core.PlutusData.ConstrData(0, fs);
            }
            // M2c: the read states lead the Funds (the transition generator's leading fields: params, reads, funds).
            if (!interp.reads(method).isEmpty()) {
                var fs = new ArrayList<org.julclang.core.PlutusData>();
                // As an attacker may write them (raw, not re-encoded canonically): a read state's map in its own order.
                for (String f : interp.reads(method)) fs.add(raw(t.reads().get(f)));
                fs.addAll(((org.julclang.core.PlutusData.ConstrData) in).fields());
                in = new org.julclang.core.PlutusData.ConstrData(0, fs);
            }
            // M3c (ADR-0011 D4): an init migrate's adopted state is its creation's read: after the params, before the arguments.
            if (interp.adoptsFrom(method) != null) {
                var fs = new ArrayList<org.julclang.core.PlutusData>(List.of(raw(t.prior().state())));
                fs.addAll(((org.julclang.core.PlutusData.ConstrData) in).fields());
                in = new org.julclang.core.PlutusData.ConstrData(0, fs);
            }
            // M2b: the params lead the arguments' record (the transition generator's joustParams), before the Funds.
            if (takesParams(method)) {
                var fs = new ArrayList<org.julclang.core.PlutusData>(List.of(raw(params)));
                fs.addAll(((org.julclang.core.PlutusData.ConstrData) in).fields());
                in = new org.julclang.core.PlutusData.ConstrData(0, fs);
            }
            // M3a: an owned method's shared state is the program's second argument (the transition generator's "shared").
            PlutusData shared = interp.takesShared(method) ? data(java(t.shared())) : NONE;
            if (!keepsMaps(subject) || state == null) {
                String res = evaluateRaw(program, List.of(julc(state == null ? NONE : data(java(state))), julc(shared), in, julc(ctxData)));
                if (!keepsMaps(subject) || res.equals("refused")) return res;
                // M3a2: a creation that writes its maps (Safes' openSafe): the program's step holds the writes as the JVM's
                // result does; what the runtime stores is the new roots.
                Object out = run(new MerkleSupport(store), method, null, args, t);
                assertNotNull(out, name + "." + method + ": the transition program accepts what the JVM refuses");
                String jvmSame = assets ? "ok:" + jvmStep(out, kindOf(method), subject, events)
                        : "ok:" + encoded(nextState(out), outcomePayouts(out), outcomeEvents(out));
                assertEquals(jvmSame, res, name + "." + method + ": transition program vs the JVM (a creation's map writes)");
                return jvm(method, state, args, t);
            }
            programIn = in;
            programShared = shared;
        }
        Object before = java(state);
        var proven = new LinkedHashMap<String, List<MapEntry>>();   // root hex -> proven entries, in discovery order
        ReadDiscoveryTest.Run r = null;
        int round = 1;
        for (; round <= ROUND_LIMIT; round++) {
            r = ReadDiscoveryTest.run(program, List.of(julc(data(opened(before, proven))), julc(programShared), programIn, julc(ctxData)), true);
            boolean fresh = false;
            for (String[] read : r.rootedReads()) {
                var entries = proven.computeIfAbsent(read[0], k -> new ArrayList<>());
                if (entries.stream().anyMatch(e -> HEX.formatHex(e.key()).equals(read[1]))) continue;
                Map<String, byte[]> backing = contents.get(read[0]);
                assertNotNull(backing, "a read of a map this harness did not build: " + read[0]);
                byte[] v = backing.get(read[1]);
                entries.add(new MapEntry(HEX.parseHex(read[1]), v != null, v != null ? v : new byte[0]));
                fresh = true;
            }
            if (!fresh) break;
        }
        assertTrue(round <= ROUND_LIMIT, name + "." + method + ": over the round limit");
        rounds = Math.max(rounds, round);
        // The JVM on exactly the proven reads (a lookup outside them fails the test).
        Object given = opened(before, proven);
        Object out = MerkleMaps.withReads((root, key) -> {
            throw new AssertionError("the JVM read " + HEX.formatHex(key) + " outside the proven reads");
        }, () -> {
            try {
                return invoke(method, given, args, t);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        String jvmSame = out == null ? "refused" : assets ? "ok:" + jvmStep(out, kindOf(method), subject, events)
                : kindOf(method).equals("destroy") ? "ok:" + encoded(null, outcomePayouts(out), outcomeEvents(out))
                : "ok:" + encoded(nextState(out), outcomePayouts(out), outcomeEvents(out));
        assertEquals(jvmSame, r.result(), name + "." + method + ": transition program vs the JVM on the same reads");
        return r.result().equals("refused") ? "refused" : jvm(method, state, args, t);
    }

    /** M3a2: the transition program's arguments' record and shared state, for the map discovery rounds. */
    private PlutusData programShared = NONE;
    private org.julclang.core.PlutusData programIn;

    /** {@code state} with each map opened with the reads proven for its root (as the engine opens it). */
    private Object opened(Object state, Map<String, List<MapEntry>> proven) throws Exception {
        Class<?> rc = state.getClass();   // the state, or an object (M3a2)
        var comps = rc.getRecordComponents();
        var types = new Class<?>[comps.length];
        var vals = new Object[comps.length];
        for (int i = 0; i < comps.length; i++) {
            types[i] = comps[i].getType();
            vals[i] = comps[i].getAccessor().invoke(state);
            if (vals[i] instanceof MerkleMap m) {
                JulcList<MapEntry> reads = JulcList.empty();
                var es = proven.getOrDefault(HEX.formatHex(m.root()), List.of());
                for (int k = es.size() - 1; k >= 0; k--) reads = reads.prepend(es.get(k));
                vals[i] = new MerkleMap(m.root(), reads, JulcList.empty());
            }
        }
        return rc.getDeclaredConstructor(types).newInstance(vals);
    }

    /**
     * The validator, given the interpreter's outcome: accepted when the call succeeded, rejected when it was refused.
     * For a refusal the transaction proposes the input state again (an action), everything to the caller (a destroy),
     * or {@code candidate} (an init; skipped when null). Map witnesses are built as the runtime builds them.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    Boolean validator(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate) throws Exception {
        own.clear();   // #245 r4 C116: a call starts with no encoding, and leaves none (also on failure)
        try {
            return validatorScoped(method, state, args, t, signer, candidate);
        } finally {
            own.clear();
        }
    }

    private Boolean validatorScoped(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate) throws Exception {
        // #245 r2 C95: a verdict is this invocation's or none: every path that evaluates sets it, every other leaves null, so
        // I8's parity (jvmKeyParity, in its finally) never compares a JVM refusal with an earlier call's verdict.
        lastVerdict = null;
        String kind = kindOf(method);
        // The transition's outcome builds the transaction; a broken modifier leaves it honest, for the validator to refuse.
        // The transition's outcome as the generated Java's values: the interpreter's, or (three legs, M4b: a Java library
        // call has no answer there) the JVM method's.
        boolean ok;
        Object nextJ = null;
        JulcList<Payout> paysJ = JulcList.empty();
        // M2: the interpreter's outcome also carries effects and events (null on a refusal, or with no answer: three legs).
        Interpreter.Outcome o = null;
        try {
            o = interp.transition(method, state, args, t);
            ok = true;
            nextJ = o.value() == null || kind.equals("destroy") || kind.equals("view") ? null : java(o.value());
            paysJ = payouts(o.payouts());
        } catch (Interpreter.Refused e) {
            ok = false;
        } catch (Interpreter.Limit e) {
            if (!threeLegs || !e.getMessage().contains("has no reference semantics")) throw e;
            Object r = run(new MerkleSupport(store), method, state == null ? null : java(state), args, t);
            ok = r != null;
            if (ok && kind.equals("destroy")) paysJ = (JulcList<Payout>) r;
            else if (ok) {
                nextJ = nextState(r);
                paysJ = outcomePayouts(r) == null ? JulcList.empty() : outcomePayouts(r);
            }
        }
        // ADR-0026 M2: with the Aiken leg on (aikenLegTest and the mutation runs only; never in an ordinary test run), a
        // refused call proposes what it would produce without its first failing require or effect check (the interpreter's
        // test-only skip hook, InterpreterSkip, #245 V502), when that is all that refuses it: the validators must refuse
        // that outcome by the check itself (on the Aiken leg, a mutant without the check accepts it). The unmutated leg
        // evaluates the same would-be transactions a mutation run does, so a mutant's kill is a difference on a transaction
        // both unmutated validators are shown to refuse alike (I8).
        // #262 r12 (ADR-0026 D10 on M4): a contract with BigMaps too; its proposal's claims carry the would-be writes
        // (proposalAfter), in each order they could have been made in (proposalOrders): a mutant without the check accepts
        // the order the transition makes, and the unmutated validators refuse every order by the check.
        boolean proposed = false;
        if (!ok && o == null && unguardedNext == null && List.of("init", "action", "destroy").contains(kind)
                && AikenLeg.proposals(this)) {
            // The mutant's own check, every time (a mutation run, AikenLegMutants), else the first failing check alone.
            var mutant = AikenLeg.MUTANT.get();
            int[] once = {1};
            try {
                o = org.julclang.state.dsl.v2.InterpreterSkip.transition(interp,
                        mutant != null && mutant.skip() != null ? mutant.skip() : refusal -> once[0]-- > 0, method, state, args, t);
                ok = true;
                proposed = true;
                nextJ = o.value() == null || kind.equals("destroy") ? null : java(o.value());
                paysJ = payouts(o.payouts());
            } catch (RuntimeException notOne) {   // refused again (more than one check fails) or not computable
                o = null;
            }
        }
        if (!proposed || !hasMapsAnywhere(method)) return proposedScoped(method, state, args, t, signer, candidate, kind, ok, nextJ, paysJ, o);
        // A proposal with BigMaps: one transaction per order of its writes; accepted when any is (the JuLC validator never
        // accepts one: the JVM refused the call).
        int orders = proposalOrders(o);
        Boolean any = null;
        StateHarness.Verdict accepting = null;
        try {
            for (int i = 0; i < orders; i++) {
                proposal = o;
                proposalOrder = i;
                Boolean r = proposedScoped(method, state, args, t, signer, candidate, kind, ok, nextJ, paysJ, o);
                if (r == null) continue;
                any = (any != null && any) || r;
                if (r && accepting == null) accepting = lastVerdict;
            }
        } finally {
            proposal = null;
            proposalOrder = 0;
        }
        if (accepting != null) lastVerdict = accepting;
        return any;
    }

    /** The rest of {@link #validatorScoped}: the transaction of the outcome (or proposal) given, evaluated. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Boolean proposedScoped(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate, String kind,
                                   boolean ok, Object nextJ, JulcList<Payout> paysJ, Interpreter.Outcome o) throws Exception {
        // M3 final pass (MD2): an init migrate's transaction is the test's adoption on either path (its Adopt carries no Funds).
        if (assets && !kind.equals("migrate")) return validatorAssets(method, state, args, t, signer, candidate, o);
        if (keyedType(method) != null) {
            var tx = keyedTx(method, state, args, t, signer, ok, ok ? nextJ : null, ok ? paysJ : JulcList.empty(), o, candidate);
            if (tx == null) return null;
            var v = evaluate(method, t, signer, tx);
            validatorRuns++;
            lastVerdict = v;
            return v.accepted();
        }
        if (owned(method)) {
            var tx = ownedTx(method, state, args, t, signer, ok, ok ? nextJ : null, ok ? paysJ : JulcList.empty(), o, candidate);
            if (tx == null) return null;
            var v = evaluate(method, t, signer, tx);
            validatorRuns++;
            lastVerdict = v;
            return v.accepted();
        }
        // #107 round-r2 review C4: a refused instance action may propose its unguarded outcome too (FourWay.unguarded).
        Rec unNext = ok ? null : unguardedNext;
        unguardedNext = null;
        unguardedEvents = null;
        var redeemerArgs = new ArrayList<Object>();
        if (kind.equals("init")) redeemerArgs.add(harness.seed());
        for (Object a : args) redeemerArgs.add(java(a));
        if (interp.usesTx(method)) redeemerArgs.add(ctx(t));
        // M2b: the events the method returns, last (a refused call proposes none).
        if (interp.carriesEvents(method)) redeemerArgs.add(events(o));
        String variant = kind.equals("init") ? "CreateInstance" : Character.toUpperCase(method.charAt(0)) + method.substring(1);
        if (kind.equals("action") && batched(method) && !direct(method)) {
            // A 'batched only' action has no direct redeemer: only the batch can run it.
            Object before = java(state);
            Object next = ok ? nextJ : before;
            var v = evaluate(method, batchTx(method, before, args, t, next, ok ? paysJ : JulcList.empty()));
            validatorRuns++;
            batchRuns++;
            lastVerdict = v;
            return v.accepted();
        }
        // M3c: an init migrate's redeemer is Adopt, built with its transaction below.
        Object redeemer = null;
        if (!kind.equals("migrate")) {
            redeemer = construct(variant, redeemerArgs);
            // The arguments as an attacker may send them (raw, not re-encoded canonically): the redeemer's fields replaced.
            var encoded = (org.julclang.core.PlutusData.ConstrData) StateHarness.data(redeemer);
            var fields = new ArrayList<>(encoded.fields());
            int offset = kind.equals("init") ? 1 : 0;
            for (int i = 0; i < args.size(); i++) fields.set(offset + i, rawArg(method, i, args.get(i), encoded.constructorTag(), offset + i));
            redeemer = new org.julclang.core.PlutusData.ConstrData(encoded.constructorTag(), fields);
        }
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        var ms = new MerkleSupport(store);
        StateHarness.Verdict v;
        switch (kind) {
            case "init" -> {
                Object first = ok ? nextJ : candidate == null ? null : java(candidate);
                if (first == null) return null;
                if (t != null && t.prior() != null && adoption != null) {
                    // M3c review S1: an ordinary creation seeded by the previous version's instance (τ.prior): the whole
                    // migration as this contract's mint sees it, under CreateInstance(seed = the spent instance, …).
                    var whole = adoption.apply(first);
                    var mine = whole.copy();
                    mine.spendRedeemers.clear();
                    var cr = (org.julclang.core.PlutusData.ConstrData) redeemer;
                    var crf = new ArrayList<>(cr.fields());
                    crf.set(0, StateHarness.data(StateHarness.LIVE_REF));
                    mine.mintRedeemer = new org.julclang.core.PlutusData.ConstrData(cr.constructorTag(), crf);
                    if (c != null) mine.range = StateHarness.window(c.validFrom(), c.validTo());
                    v = evaluate(method, t, signer, mine);
                    validatorRuns++;
                    lastVerdict = v;
                    return v.accepted();
                }
                var tx = withHeads(harness.create(redeemer, first, c));   // M3b: a keyed contract's heads
                if (hasMaps()) {
                    var p = ms.prepareCreation(harness.policy(), (Class) stateClass, first, harness.seed());
                    tx = harness.withClaims(harness.create(redeemer, p.stored(), c), p.claims());
                }
                v = evaluate(method, t, signer, tx);
            }
            case "action" -> {
                // An action's Ctx balance is what it may allocate: the instance's lovelace less the deposit (Ctx).
                Object before = java(state);
                var live = harness.live(before, t == null ? BigInteger.ZERO : t.balance());
                if (batched(method)) {
                    // M1c: a batched action also runs as an intent, applied by a batch (both forms must agree).
                    Object next = ok ? nextJ : before;
                    JulcList<Payout> pays = ok ? paysJ : JulcList.empty();
                    var b = evaluate(method, batchTx(method, before, args, t, next, pays));
                    if (!direct(method)) {
                        v = b;
                        break;
                    }
                    v = evaluate(method, t, signer, ok ? harness.act(live, redeemer, next, pays, signer, c)
                            : harness.act(live, redeemer, before, JulcList.empty(), signer, c));
                    assertEquals(v.accepted(), b.accepted(), name + "." + method + ": the direct call and the intent disagree\n" + v + b);
                    batchRuns++;
                } else if (!hasMaps()) {
                    v = evaluate(method, t, signer, withReads(method, ok ? harness.act(live, redeemer, nextJ, paysJ, signer, c)
                            : harness.act(live, redeemer, unNext != null ? java(unNext) : before, JulcList.empty(), signer, c), t));
                } else {
                    Object after = proposal != null ? proposalAfter(ms, method, before, args, t, (Class) stateClass)
                            : ok ? nextState(run(ms, method, before, args, t)) : before;
                    if (after == null) return null;   // no order of the proposal's writes the runtime could store
                    var p = ms.prepare(harness.policy(), (Class) stateClass, before, after, StateHarness.LIVE_REF);
                    v = evaluate(method, t, signer, harness.withClaims(harness.act(live, redeemer, p.stored(),
                            ok ? paysJ : JulcList.empty(), signer, c), p.claims()));
                }
            }
            case "destroy" -> {
                // A destroy's balance is everything the instance holds, deposit included.
                Object before = java(state);
                var live = harness.live(before, t.balance().subtract(BigInteger.valueOf(harness.minAda())));
                var tx = withReads(method, harness.destroy(live, redeemer, construct("BurnInstance", List.of()),
                        ok ? paysJ : Payouts.of(signer, live.lovelace()), signer, c), t);
                // M3c (ADR-0011 D4): a migrating destroy's transaction mints its successor's instance and pays it the value.
                if (interp.migratesTo(method) != null && successor != null) tx = successor.apply(tx, live);
                if (hasMaps()) {
                    if (ok) run(ms, method, before, args, t);
                    tx = harness.withClaims(tx, ms.prepare(harness.policy(), (Class) stateClass, before, null, StateHarness.LIVE_REF).claims());
                }
                v = evaluate(method, t, signer, tx);
            }
            case "migrate" -> {
                // M3c (ADR-0011 D4): the whole migration as this contract's mint sees it: the previous instance spent and
                // burned, this instance minted with Adopt(seed = the spent instance, args…, [ctx]).
                Object first = ok ? nextJ : candidate == null ? null : java(candidate);
                if (first == null || adoption == null) return null;
                var whole = adoption.apply(first);
                var mine = whole.copy();
                mine.spendRedeemers.clear();
                var fs = new ArrayList<Object>(List.of(StateHarness.LIVE_REF));
                for (Object a : args) fs.add(java(a));
                if (c != null) fs.add(c);
                var adopt = (org.julclang.core.PlutusData.ConstrData) StateHarness.data(construct("Adopt", fs));
                var rf = new ArrayList<>(adopt.fields());
                for (int i = 0; i < args.size(); i++) rf.set(1 + i, rawArg(method, i, args.get(i), adopt.constructorTag(), 1 + i));
                mine.mintRedeemer = new org.julclang.core.PlutusData.ConstrData(adopt.constructorTag(), rf);
                // The adopting transaction's window is the one its Ctx states (the previous version's destroy set its own).
                if (c != null) mine.range = StateHarness.window(c.validFrom(), c.validTo());
                v = evaluate(method, t, signer, mine);
            }
            default -> {
                return null;
            }
        }
        validatorRuns++;
        lastVerdict = v;
        return v.accepted();
    }

    /**
     * M3c (ADR-0011 D4): for this contract's migrating destroy, what its transaction adds beside the destroy: the successor's
     * instance minted and its output holding the value (set by the test, with the successor's harness; null: none).
     */
    java.util.function.BiFunction<org.julclang.state.testkit.TxModel, StateHarness.Live<Object>, org.julclang.state.testkit.TxModel> successor;

    /**
     * M3c: for this contract's init migrate, the whole migration transaction from the adopted first state (the previous
     * version's destroy, built with its harness, and this instance's output and mint); null: none.
     */
    java.util.function.Function<Object, org.julclang.state.testkit.TxModel> adoption;

    // ------------------------------------------------------------------ asset-aware contracts (M2)

    /**
     * The redeemer of a call of an asset-aware contract, with the arguments as an attacker may send them (raw), and the
     * native assets offered ({@code assetsIn}, a payable method with Funds) in ledger order.
     */
    private Object assetRedeemer(String method, List<Object> args, Tx t, JulcList<Object> evs) throws Exception {
        String kind = kindOf(method);
        boolean object = owned(method);
        String variant = kind.equals("init") && !object ? "CreateInstance" : cap(method);
        var redeemerArgs = new ArrayList<Object>();
        if (kind.equals("init")) redeemerArgs.add(harness.seed());
        // M3a2: an owned init's redeemer names the instance after the seed (ADR-0003).
        if (kind.equals("init") && object) redeemerArgs.add(harness.instanceId());
        boolean move = interp.takesInto(method);
        if (move) redeemerArgs.add(OTHER);   // M3a3: a move's destination, first
        for (Object a : args) redeemerArgs.add(java(a));
        if (interp.usesTx(method)) redeemerArgs.add(ctx(t));
        Class<?> rc = load(pkg + "." + name + "Validator$" + variant);
        var comps = rc.getRecordComponents();
        boolean assetsIn = comps.length > 0 && comps[comps.length - 1].getName().equals("assetsIn");
        int assetsAt = redeemerArgs.size();
        if (assetsIn) redeemerArgs.add(value(t.funds() == null ? ValueV.NONE : t.funds().received()).toPlutusData());
        if (interp.carriesEvents(method)) redeemerArgs.add(evs == null ? JulcList.empty() : evs);
        var encoded = (org.julclang.core.PlutusData.ConstrData) StateHarness.data(construct(variant, redeemerArgs));
        var fields = new ArrayList<>(encoded.fields());
        int offset = kind.equals("init") ? object ? 2 : 1 : move ? 1 : 0;
        for (int i = 0; i < args.size(); i++) fields.set(offset + i, rawArg(method, i, args.get(i), encoded.constructorTag(), offset + i));
        // #245 r4 C117: the offered assets (a typed Value, its wire form) naming this contract's policy: declared as a wire.
        if (assetsIn && harness != null && fields.get(assetsAt) instanceof org.julclang.core.PlutusData.MapData m
                && m.entries().stream().anyMatch(e -> e.key() instanceof org.julclang.core.PlutusData.BytesData b
                        && java.util.Arrays.equals(b.value(), harness.policy()))) {
            own.encoded(fields.get(assetsAt), List.of(), List.of(new int[0]));
        }
        return new org.julclang.core.PlutusData.ConstrData(encoded.constructorTag(), fields);
    }

    /** What the instance holds besides lovelace and its token, as the call's funds say (none when they do not). */
    private static Value heldOf(Tx t) {
        return t == null || t.funds() == null ? Assets.none() : value(t.funds().held());
    }

    /** The instance as the transaction spends it: an action's balance is what it may allocate; a destroy's everything. */
    private StateHarness.Held held(String kind, Object before, Tx t) {
        BigInteger funds = t == null ? BigInteger.ZERO : kind.equals("destroy") ? t.balance().subtract(BigInteger.valueOf(harness.minAda())) : t.balance();
        return harness.held(before, funds, heldOf(t));
    }

    /** The mint redeemer: ByAction(own) when the transition mints user tokens, else BurnInstance for a destroy, else none. */
    private Object mintRedeemer(String kind, StateHarness.Held h, Value mint) throws Exception {
        if (!Assets.isEmpty(mint)) return construct("ByAction", List.of(h.ref()));
        return kind.equals("destroy") ? construct("BurnInstance", List.of()) : null;
    }

    /** One transaction of an asset-aware call proposing {@code tr} (next is null for a destroy). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private org.julclang.state.testkit.TxModel assetTx(String method, Object redeemer, Rec state, Tx t, byte[] signer, Transition tr)
            throws Exception {
        if (owned(method)) return ownedAssetTx(method, redeemer, state, t, signer, tr);
        String kind = kindOf(method);
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        if (kind.equals("init")) {
            var tx = harness.createWith(redeemer, tr.next(), c, tr.accepted(), false, null);
            return hasMaps() ? harness.withClaims(tx, mapClaims(method, stateClass, null, kind, t, harness.seed())) : tx;
        }
        var h = held(kind, java(state), t);
        var tx = harness.stepWith(h, redeemer, mintRedeemer(kind, h, tr.mint()), tr, kind.equals("destroy") ? null : tr.next(), signer, c, null);
        tx = composed(method, tx, t, tr, h);
        // M3 final pass MS1: an asset-aware contract's migrating destroy (one with a withdraw handler) mints its successor too.
        if (kind.equals("destroy") && interp.migratesTo(method) != null && successor != null) {
            tx = successor.apply(tx, harness.live(java(state), t.balance().subtract(BigInteger.valueOf(harness.minAda()))));
        }
        // M3a2: an instance's BigMaps with native assets (examples/locker's Locker): the honest call's claims.
        return hasMaps() ? harness.withClaims(tx, mapClaims(method, stateClass, java(state), kind, t, StateHarness.LIVE_REF)) : tx;
    }

    /**
     * M3a2: the arguments of the call whose transactions {@link #assetTx} builds: its maps' claims are the honest JVM run's
     * (the witnesses the runtime would supply, whatever next value a mutant proposes).
     */
    private List<Object> assetArgs = List.of();

    /** M3a2: the map claims of the honest JVM run of a call on {@code before} (null for a creation), owned by {@code ref}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    /**
     * #262 r12 (ADR-0026 D10 on M4): the refused call's proposal being evaluated (the interpreter's outcome without its
     * failing check, AikenLeg.proposals only), and which order of its writes ({@link #proposalOrders}); null otherwise.
     */
    private Interpreter.Outcome proposal;
    private int proposalOrder;

    /** Whether the call's subject (the state, or the method's owned type) keeps BigMaps. */
    private boolean hasMapsAnywhere(String method) throws Exception {
        return owned(method) ? keepsMaps(ownedClass(method)) : hasMaps();
    }

    /** The keys of each BigMap of the proposal whose entry it changes, sorted (hex), the maps in field order. */
    private static List<List<Bytes>> changedKeys(Interpreter.Outcome o) {
        var out = new ArrayList<List<Bytes>>();
        if (o == null || !(o.value() instanceof Rec r)) return out;
        for (Object f : r.fields()) {
            if (!(f instanceof BigMapV m)) continue;
            var keys = new TreeMap<String, Bytes>();
            var all = new java.util.HashSet<Bytes>(m.before().keySet());
            all.addAll(m.now().keySet());
            for (Bytes k : all) if (!java.util.Objects.equals(m.before().get(k), m.now().get(k))) keys.put(HEX.formatHex(k.bytes()), k);
            out.add(new ArrayList<>(keys.values()));
        }
        return out;
    }

    /**
     * How many orders a proposal's writes could have been made in: every order of its changed keys when they are at most
     * three in all (a validator compares the claim's writes with its own, in order), else one (sorted).
     */
    private static int proposalOrders(Interpreter.Outcome o) {
        int n = 0;
        for (var ks : changedKeys(o)) n += ks.size();
        return n <= 1 || n > 3 ? 1 : n == 2 ? 2 : 6;
    }

    /** The {@code i}-th permutation of {@code xs} (lexicographic over indexes). */
    private static <T> List<T> permutation(List<T> xs, int i) {
        var pool = new ArrayList<>(xs);
        var out = new ArrayList<T>();
        for (int n = pool.size(); n > 0; n--) {
            int f = 1;
            for (int k = 2; k < n; k++) f *= k;
            out.add(pool.remove((i / f) % n));
            i %= f;
        }
        return out;
    }

    /**
     * #262 r12: the proposal's next value as the runtime stores a call's maps before it prepares their claims: each BigMap
     * the input's (an init's: empty), with every key the proposal's map holds before or after read through {@code ms}
     * (witnessed) and its changed entries written in the order {@link #proposalOrder} selects; the other fields the
     * proposal's. The JVM's refused run is replayed first, so the reads it made before its refusal are witnessed too.
     * Null when a write could not be stored (a negative integer, which BigMap.set refuses).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Object proposalAfter(MerkleSupport ms, String method, Object before, List<Object> callArgs, Tx t, Class<?> type) throws Exception {
        Interpreter.Outcome o = proposal;
        Object next = nextState(java(o.value()));
        Rec rec = (Rec) o.value();
        run(ms, method, before, callArgs, t);   // refused: the reads it made before its refusal stay witnessed
        var changed = changedKeys(o);
        var flat = new ArrayList<Bytes>();
        for (var ks : changed) flat.addAll(ks);
        List<Bytes> order = flat.size() <= 3 ? permutation(flat, proposalOrder) : flat;
        var comps = type.getRecordComponents();
        var types = new Class<?>[comps.length];
        var vals = new Object[comps.length];
        boolean[] storable = {true};
        int mapAt = 0;
        for (int i = 0; i < comps.length; i++) {
            types[i] = comps[i].getType();
            vals[i] = comps[i].getAccessor().invoke(next);
            if (types[i] != MerkleMap.class) continue;
            BigMapV bv = (BigMapV) rec.fields().get(i);
            MerkleMap start = before == null ? MerkleMaps.empty() : (MerkleMap) comps[i].getAccessor().invoke(before);
            var mine = new java.util.HashSet<>(changed.get(mapAt++));
            var all = new TreeMap<String, Bytes>();
            for (Bytes k : bv.before().keySet()) all.put(HEX.formatHex(k.bytes()), k);
            for (Bytes k : bv.now().keySet()) all.put(HEX.formatHex(k.bytes()), k);
            vals[i] = ms.run(() -> {
                MerkleMap m = start;
                for (Bytes k : all.values()) MerkleMaps.lookup(m, k.bytes());
                for (Bytes k : order) {
                    if (!mine.contains(k)) continue;
                    Object v = bv.now().get(k);
                    if (v == null) m = MerkleMaps.remove(m, k.bytes());
                    else if (v instanceof BigInteger n && n.signum() < 0) storable[0] = false;
                    else if (v instanceof BigInteger n) m = MerkleMaps.setInt(m, k.bytes(), n);
                    else m = MerkleMaps.put(m, k.bytes(), ((Bytes) v).bytes());
                }
                return m;
            });
        }
        return storable[0] ? type.getDeclaredConstructor(types).newInstance(vals) : null;
    }

    private List<org.julclang.state.api.mpf.MapClaim> mapClaims(String method, Class<?> type, Object before, String kind, Tx t,
                                                               org.julclang.ledger.TxOutRef ref) throws Exception {
        var ms = new MerkleSupport(store);
        if (proposal != null && !kind.equals("destroy")) {
            // #262 r12: a refused call's proposal (the interpreter without its failing check): its would-be writes.
            Object made = proposalAfter(ms, method, before, assetArgs, t, (Class) type);
            if (made == null) return List.of();
            return kind.equals("init") ? ms.prepareCreation(harness.policy(), (Class) type, made, ref).claims()
                    : ms.prepare(harness.policy(), (Class) type, before, made, ref).claims();
        }
        Object r = run(ms, method, before, assetArgs, t);
        if (kind.equals("init")) {
            return r == null ? List.of() : ms.prepareCreation(harness.policy(), (Class) type, nextState(r), ref).claims();
        }
        Object after = kind.equals("destroy") ? null : r == null ? before : nextState(r);
        return ms.prepare(harness.policy(), (Class) type, before, after, ref).claims();
    }

    /**
     * M3a2: an owned call in an asset-aware contract, as the runtime builds it (OwnedObject's asset paths): a creation mints
     * the object's token from the seed with the instance as a reference input and holds what it accepted; an action or
     * destroy spends the object (its native assets held), with the instance by reference when it reads it; an object's
     * BigMaps carry the honest call's claims, owned by the seed or the object's input.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private org.julclang.state.testkit.TxModel ownedAssetTx(String method, Object redeemer, Rec state, Tx t, byte[] signer, Transition tr)
            throws Exception {
        String kind = kindOf(method);
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        Object shared = interp.takesShared(method) ? java(t.shared()) : null;
        boolean maps = keepsMaps(ownedClass(method));
        if (kind.equals("init")) {
            var tx = harness.createWith(redeemer, holding(tr.next()), c, tr.accepted(), true, shared == null ? java(defaultShared) : shared);
            return maps ? harness.withClaims(tx, mapClaims(method, ownedClass(method), null, kind, t, harness.seed())) : tx;
        }
        Object before = java(state);
        BigInteger funds = t.balance().subtract(kind.equals("destroy") ? BigInteger.valueOf(harness.minAda()) : BigInteger.ZERO);
        var h = harness.heldObject(holding(before), funds, heldOf(t));
        boolean move = interp.takesInto(method);
        var tx = harness.stepWith(h, redeemer, mintRedeemer(kind, h, tr.mint()), tr, kind.equals("destroy") ? null
                : holding(tr.next(), move ? OTHER : harness.instanceId()), signer, c, shared);
        if (move) tx = withDestination(tx, state, t);   // M3a3
        return maps ? harness.withClaims(tx, mapClaims(method, ownedClass(method), before, kind, t, StateHarness.OBJECT_REF)) : tx;
    }

    /** M2c: an output holding {@code inst}'s token (and {@code extra}) at its script's address, as another JOUST instance sits. */
    static TxOut instanceAt(InstV inst, Value extra) {
        Value v = Assets.add(Assets.add(Assets.lovelace(BigInteger.valueOf(2_000_000)), Assets.of(inst.policy().bytes(), inst.id().bytes(), BigInteger.ONE)), extra);
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(inst.policy().bytes())), Optional.empty()), v,
                new OutputDatum.OutputDatumInline(org.julclang.core.PlutusData.constr(0)), Optional.empty());
    }

    /**
     * M2c: a call's transaction as the runtime composes it (ADR-0011): each read state a reference input holding its
     * instance's token at its script's address, with the state as its inline datum (D2); each deposit the method makes
     * into another instance, which the same transaction spends and continues holding the deposit, claimed in the registry
     * by this call's input (D3); and for a receiving action, each deposit claimed on its own continuing output, which holds
     * it, from a depositor's input. This harness evaluates its own spends (and the output verifier); the other contract's
     * are its own harness's (CLAUDE.md: cross-contract transactions are checked with each contract's harness).
     */
    private org.julclang.state.testkit.TxModel composed(String method, org.julclang.state.testkit.TxModel tx, Tx t, Transition<?> tr,
                                                         StateHarness.Held h) {
        withReads(method, tx, t);
        var claims = composedClaims(method, tx, t, tr, h);
        if (!claims.isEmpty()) {
            claims.sort(java.util.Comparator.comparing(DepositClaim::output));
            tx.depositClaims = claims;
        }
        return tx;
    }

    /** M2c: each read state a reference input holding its instance's token at its script's address (ADR-0011 D2). */
    org.julclang.state.testkit.TxModel withReads(String method, org.julclang.state.testkit.TxModel tx, Tx t) {
        // M3a3: an admits action's transaction carries the arriving object's move.
        if (interp.admitsType(method) != null) {
            try {
                tx = withArrival(tx, t);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        for (String f : interp.reads(method)) {
            InstV inst = (InstV) params.fields().get(interp.paramsFields().indexOf(f));
            var out = instanceAt(inst, Assets.none());
            out = new TxOut(out.address(), out.value(), new OutputDatum.OutputDatumInline(raw(t.reads().get(f))), Optional.empty());
            tx.referenceInputs.add(new TxInInfo(new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x60 + tx.referenceInputs.size())),
                    BigInteger.ZERO), out));
        }
        return tx;
    }

    private List<DepositClaim> composedClaims(String method, org.julclang.state.testkit.TxModel tx, Tx t, Transition<?> tr, StateHarness.Held h) {
        var claims = new ArrayList<DepositClaim>();
        int k = 0;
        // #245 C88/C81: as the runtime composes them, deposits into one instance are one spend of it, whose continuing output
        // holds them all, each claimed on that output; a deposit into this instance itself is claimed on its own continuing
        // output (no other spend; its value is not added there, since the validator's value equation does not add it).
        var at = new java.util.HashMap<InstV, Integer>();
        // #245 C81: under a counterfactual own hash (AikenLeg.OWN_AS), a deposit into that hash and this instance's name is
        // into this instance itself.
        byte[] as = AikenLeg.OWN_AS.get();
        byte[] self = as != null ? as : harness.policy();
        for (Deposit d : tr.deposits()) {
            InstV inst = new InstV(Bytes.of(d.policy()), Bytes.of(d.instance()));
            int out;
            if (java.util.Arrays.equals(d.policy(), self) && java.util.Arrays.equals(d.instance(), harness.instanceId())
                    && tx.stateOutput >= 0) {
                out = tx.stateOutput;
            } else if (at.containsKey(inst)) {
                out = at.get(inst);
                TxOut o = tx.outputs.get(out);
                tx.outputs.set(out, new TxOut(o.address(), Assets.add(o.value(), d.value()), o.datum(), o.referenceScript()));
            } else {
                tx.inputs.add(new TxInInfo(new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x70 + k)), BigInteger.ZERO),
                        instanceAt(inst, Assets.none())));
                tx.outputs.add(instanceAt(inst, d.value()));
                out = tx.outputs.size() - 1;
                at.put(inst, out);
                k++;
            }
            claims.add(new DepositClaim(BigInteger.valueOf(out), h.ref(), d.value(), d.memo()));
        }
        if (interp.receives(method) && t != null && t.funds() != null && !t.funds().deposits().isEmpty() && tx.stateOutput >= 0) {
            Funds f = javaFunds(t);
            Value total = Assets.none();
            int j = 0;
            for (DepositClaim d : f.deposits()) {
                tx.inputs.add(new TxInInfo(d.by(), new TxOut(StateHarness.pkhAddress(StateHarness.fill(28, 0xD0)), Assets.lovelace(BigInteger.valueOf(50_000_000)),
                        new OutputDatum.NoOutputDatum(), Optional.empty())));
                claims.add(new DepositClaim(BigInteger.valueOf(tx.stateOutput), d.by(), d.value(), d.memo()));
                total = Assets.add(total, d.value());
                j++;
            }
            TxOut o = tx.outputs.get(tx.stateOutput);
            tx.outputs.set(tx.stateOutput, new TxOut(o.address(), Assets.add(o.value(), total), o.datum(), o.referenceScript()));
        }
        return claims;
    }

    /** The interpreter's outcome as a transition. */
    private Transition<Object> transitionOf(String kind, Interpreter.Outcome o) {
        return Transition.full(kind.equals("destroy") ? null : java(o.value()), payouts(o.payouts()), sends(o.sends()), value(o.mint()),
                value(o.accepted())).withEvents(events(o)).withDeposits(deposits(o.deposits()));
    }

    /**
     * The validator of an asset-aware contract (M2): the transaction is built as the runtime builds it ({@code createWith},
     * {@code stepWith}): the state output holds what came in, plus what was received and accepted and the mint, less the
     * payouts and sends, each send an output claimed in the registry; a refused call proposes the input state again with
     * no effects (an action), everything to the caller (a destroy) or {@code candidate} (an init).
     */
    Boolean validatorAssets(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate, Interpreter.Outcome o) throws Exception {
        String kind = kindOf(method);
        assetArgs = args;
        Object redeemer = assetRedeemer(method, args, t, o == null ? null : events(o));
        Transition<Object> tr;
        if (o != null) {
            tr = transitionOf(kind, o);
        } else {
            switch (kind) {
                case "init" -> {
                    if (candidate == null) return null;
                    tr = Transition.full(java(candidate), JulcList.empty(), JulcList.empty(), Assets.none(), Assets.none());
                }
                case "action" -> tr = Transition.full(java(state), JulcList.empty(), JulcList.empty(), Assets.none(), Assets.none());
                default -> tr = Transition.full(null, Payouts.of(signer, t.balance()), JulcList.empty(), Assets.none(), Assets.none());
            }
        }
        // #98 review C7: signed as the interpreters' transaction is (the signer or M2b's signers, and the caller).
        var v = evaluate(method, t, signer, assetTx(method, redeemer, state, t, signer, tr));
        validatorRuns++;
        lastVerdict = v;
        return v.accepted();
    }

    // ------------------------------------------------------------------ hostile inputs as raw data (J15; M2a review r1)

    /**
     * The transition program on arguments given as raw data, in place of {@code honest}'s (a value the interpreters'
     * vector form cannot express: an unknown constructor tag, a missing or an extra field): "refused", or its result.
     */
    String transitionRaw(String method, Rec state, List<org.julclang.core.PlutusData> raw, Tx t) {
        String program = transitions.get(method);
        assertNotNull(program, name + " has no transition program " + method);
        PlutusData ctxData = interp.usesTx(method) ? data(ctx(t)) : NONE;
        var fields = new ArrayList<org.julclang.core.PlutusData>();
        if (takesFunds(method)) fields.add(fundsData(t));
        fields.addAll(raw);
        return evaluateRaw(program, List.of(julc(state == null ? NONE : data(java(state))), julc(NONE),
                new org.julclang.core.PlutusData.ConstrData(0, fields), julc(ctxData)));
    }

    /**
     * The validator of an asset-aware contract on a redeemer whose arguments are raw data ({@code raw}, in place of
     * {@code honest}'s), in the transaction built from {@code next} (the next state as data, nothing moved) or, when it
     * is null, from the interpreter's outcome of the honest call. True when every script accepts.
     */
    boolean validatorRaw(String method, Rec state, List<Object> honest, List<org.julclang.core.PlutusData> raw, Tx t, byte[] signer,
            org.julclang.core.PlutusData next) throws Exception {
        own.clear();   // #245 r4 C116: a call starts with no encoding, and leaves none (also on failure)
        try {
            return validatorRawScoped(method, state, honest, raw, t, signer, next);
        } finally {
            own.clear();
        }
    }

    private boolean validatorRawScoped(String method, Rec state, List<Object> honest, List<org.julclang.core.PlutusData> raw, Tx t, byte[] signer,
            org.julclang.core.PlutusData next) throws Exception {
        String kind = kindOf(method);
        assetArgs = honest;
        var encoded = (org.julclang.core.PlutusData.ConstrData) assetRedeemer(method, honest, t, null);
        var fields = new ArrayList<>(encoded.fields());
        int offset = kind.equals("init") ? owned(method) ? 2 : 1 : interp.takesInto(method) ? 1 : 0;
        for (int i = 0; i < raw.size(); i++) fields.set(offset + i, raw.get(i));
        var redeemer = new org.julclang.core.PlutusData.ConstrData(encoded.constructorTag(), fields);
        Transition<Object> tr = next != null ? Transition.full(next, JulcList.empty(), JulcList.empty(), Assets.none(), Assets.none())
                : transitionOf(kind, interp.transition(method, state, honest, interpreterTx(t, signer)));
        var v = eval(assetTx(method, redeemer, state, t, signer, tr));
        lastVerdict = v;
        return v.accepted();
    }

    // ------------------------------------------------------------------ hostile memos and read states as raw data (M2c, J15)

    /**
     * M2c: a receiving call whose deposits' memos are raw data ({@code memos}, one per deposit of {@code t}, in place of
     * the honest ones): the transition program's result ("refused", or its step), and whether the validator accepts the
     * transaction proposing {@code next} (null: the input state, nothing moved) with those claims on its output.
     */
    Object[] receiverRaw(String method, Rec state, Tx t, List<org.julclang.core.PlutusData> memos, Rec next, byte[] signer) throws Exception {
        return receiverRawJava(method, state, t, memos, next == null ? java(state) : java(next), signer);
    }

    /** The same, proposing {@code nx}, a next state of the generated Java (the JVM leg's own, {@link #lastJvmResult}). */
    Object[] receiverRawJava(String method, Rec state, Tx t, List<org.julclang.core.PlutusData> memos, Object nx, byte[] signer) throws Exception {
        own.clear();   // #245 r4 C116: a call starts with no encoding, and leaves none (also on failure)
        try {
            return receiverRawJavaScoped(method, state, t, memos, nx, signer);
        } finally {
            own.clear();
        }
    }

    private Object[] receiverRawJavaScoped(String method, Rec state, Tx t, List<org.julclang.core.PlutusData> memos, Object nx, byte[] signer) throws Exception {
        Funds honest = javaFunds(t);
        JulcList<DepositClaim> ds = JulcList.empty();
        var claims = new ArrayList<DepositClaim>();
        int k = 0;
        for (DepositClaim d : honest.deposits()) {
            claims.add(new DepositClaim(d.output(), d.by(), d.value(), memos.get(k++)));
        }
        for (int i = claims.size() - 1; i >= 0; i--) ds = ds.prepend(claims.get(i));
        var funds = new Funds(honest.policy(), honest.self(), honest.received(), honest.held(), ds);
        String program = transitions.get(method);
        PlutusData ctxData = interp.usesTx(method) ? data(ctx(t)) : NONE;
        var in = new org.julclang.core.PlutusData.ConstrData(0, List.of(StateHarness.data(funds)));
        String tp = evaluateRaw(program, List.of(julc(data(java(state))), julc(NONE), in, julc(ctxData)));
        Object redeemer = assetRedeemer(method, List.of(), t, null);
        var h = held(kindOf(method), java(state), t);
        var tx = harness.stepWith(h, redeemer, null, Transition.full(nx, JulcList.empty(), JulcList.empty(), Assets.none(), Assets.none()), nx,
                signer, interp.usesTx(method) ? ctx(t) : null, null);
        Value total = Assets.none();
        var onChain = new ArrayList<DepositClaim>();
        for (DepositClaim d : claims) {
            tx.inputs.add(new TxInInfo(d.by(), new TxOut(StateHarness.pkhAddress(StateHarness.fill(28, 0xD0)), Assets.lovelace(BigInteger.valueOf(50_000_000)),
                    new OutputDatum.NoOutputDatum(), Optional.empty())));
            onChain.add(new DepositClaim(BigInteger.valueOf(tx.stateOutput), d.by(), d.value(), d.memo()));
            total = Assets.add(total, d.value());
        }
        TxOut o = tx.outputs.get(tx.stateOutput);
        tx.outputs.set(tx.stateOutput, new TxOut(o.address(), Assets.add(o.value(), total), o.datum(), o.referenceScript()));
        tx.depositClaims = onChain;
        var v = eval(tx);
        lastVerdict = v;
        return new Object[]{tp, v.accepted()};
    }

    /**
     * M2c: a reading call whose read state is raw data ({@code datum}, in place of the honest one for the params field
     * {@code field}): whether the validator accepts the transaction proposing the honest call's next state with that
     * reference input (the transition program is handed what the engine fetched and decoded: the validator's shape check,
     * ADR-0011 D2, is the guard; see the M2c report).
     */
    boolean readerRaw(String method, Rec state, List<Object> args, Tx t, String field, org.julclang.core.PlutusData datum, byte[] signer) throws Exception {
        own.clear();   // #245 r4 C116: a call starts with no encoding, and leaves none (also on failure)
        try {
            return readerRawScoped(method, state, args, t, field, datum, signer);
        } finally {
            own.clear();
        }
    }

    private boolean readerRawScoped(String method, Rec state, List<Object> args, Tx t, String field, org.julclang.core.PlutusData datum, byte[] signer) throws Exception {
        var o = interp.transition(method, state, args, t);
        String kind = kindOf(method);
        if (takesFunds(method)) {
            // An asset-aware reader (review r1, C4): the call's composed transaction, its read state's datum replaced.
            var tx = assetTx(method, assetRedeemer(method, args, t, null), state, t, signer, transitionOf(kind, o));
            int k = interp.reads(method).indexOf(field);
            var ref = tx.referenceInputs.get(k);
            tx.referenceInputs.set(k, new TxInInfo(ref.outRef(), new TxOut(ref.resolved().address(), ref.resolved().value(),
                    new OutputDatum.OutputDatumInline(datum), Optional.empty())));
            var v = eval(tx);
            lastVerdict = v;
            return v.accepted();
        }
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        var redeemerArgs = new ArrayList<Object>();
        for (Object a : args) redeemerArgs.add(java(a));
        if (c != null) redeemerArgs.add(c);
        Object encoded = construct(cap(method), redeemerArgs);
        var live = harness.live(java(state), t == null ? BigInteger.ZERO : t.balance());
        var tx = harness.act(live, encoded, java(o.value()), payouts(o.payouts()), signer, c);
        InstV inst = (InstV) params.fields().get(interp.paramsFields().indexOf(field));
        var out = instanceAt(inst, Assets.none());
        tx.referenceInputs.add(new TxInInfo(new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(StateHarness.fill(32, 0x60)), BigInteger.ZERO),
                new TxOut(out.address(), out.value(), new OutputDatum.OutputDatumInline(datum), Optional.empty())));
        var v = eval(tx);
        lastVerdict = v;
        return v.accepted();
    }

    /** Values one step away: each entry ±1 (a zero result drops it), and one entry added (a token named 0x6d under the own policy). */
    List<Value> nearbyValues(Value v, boolean grow) {
        var out = new ArrayList<Value>();
        for (var p : Assets.read(v).entrySet()) {
            for (var tk : p.getValue().entrySet()) {
                for (BigInteger d : grow ? List.of(BigInteger.ONE, BigInteger.ONE.negate()) : List.of(BigInteger.ONE.negate())) {
                    out.add(Assets.add(v, Assets.of(HEX.parseHex(p.getKey()), HEX.parseHex(tk.getKey()), d)));
                }
            }
        }
        if (grow) out.add(Assets.add(v, Assets.of(harness.policy(), new byte[]{0x6d}, BigInteger.ONE)));
        return out;
    }

    /**
     * Send lists one step away: one dropped, one sending one unit less of its first entry, one to another address, and
     * with {@code more}, one sending one unit more (what the one receiving it would want: taken from the instance, it
     * leaves the continuing output one short). Not for a destroy: there the instance's value is accounted exactly by its
     * payouts, sends and burn, so a send output holding more holds the submitter's own assets (a send is "at least its
     * value", I30), which the ledger's balance refuses to take from the instance.
     */
    static List<JulcList<Send>> nearbySends(JulcList<Send> sends, boolean more) {
        var ss = new ArrayList<Send>();
        for (Send x : sends) ss.add(x);
        var out = new ArrayList<JulcList<Send>>();
        // An address that is none of the sends' (#130: a fixed 0xBB key could be a send's own recipient).
        byte[] other = new byte[28];
        for (int b = 0xBB; ; b = (b + 1) & 0xFF) {
            Arrays.fill(other, (byte) b);
            Address a = new Address(new Credential.PubKeyCredential(new PubKeyHash(other)), Optional.empty());
            boolean taken = false;
            for (Send x : ss) taken |= x.to().equals(a);
            if (!taken) break;
        }
        for (int k = 0; k < ss.size(); k++) {
            Send x = ss.get(k);
            var dropped = new ArrayList<>(ss);
            dropped.remove(k);
            out.add(sendList(dropped));
            var moved = new ArrayList<>(ss);
            moved.set(k, new Send(new Address(new Credential.PubKeyCredential(new PubKeyHash(other)), Optional.empty()), x.value(), x.datum()));
            out.add(sendList(moved));
            var r = Assets.read(x.value());
            if (!r.isEmpty()) {
                var p = r.firstEntry();
                var tk = p.getValue().firstEntry();
                var less = new ArrayList<>(ss);
                less.set(k, new Send(x.to(), Assets.subtract(x.value(), Assets.of(HEX.parseHex(p.getKey()), HEX.parseHex(tk.getKey()), BigInteger.ONE)), x.datum()));
                out.add(sendList(less));
                if (more) {
                    var plus = new ArrayList<>(ss);
                    plus.set(k, new Send(x.to(), Assets.add(x.value(), Assets.of(HEX.parseHex(p.getKey()), HEX.parseHex(tk.getKey()), BigInteger.ONE)), x.datum()));
                    out.add(sendList(plus));
                }
            }
        }
        return out;
    }

    /** M2c: send lists whose one send's datum is one step away: dropped (none), or inline but other data. */
    static List<JulcList<Send>> nearbyDatums(JulcList<Send> sends) {
        var ss = new ArrayList<Send>();
        for (Send x : sends) ss.add(x);
        var out = new ArrayList<JulcList<Send>>();
        for (int k = 0; k < ss.size(); k++) {
            Send x = ss.get(k);
            if (!(x.datum() instanceof OutputDatum.OutputDatumInline)) continue;
            for (OutputDatum d : List.<OutputDatum>of(new OutputDatum.NoOutputDatum(),
                    new OutputDatum.OutputDatumInline(org.julclang.core.PlutusData.constr(9)))) {
                var l = new ArrayList<>(ss);
                l.set(k, new Send(x.to(), x.value(), d));
                out.add(sendList(l));
            }
        }
        return out;
    }

    /** M2c: deposit lists one step away: one dropped, one lovelace less, its memo other data. */
    static List<JulcList<Deposit>> nearbyDeposits(JulcList<Deposit> deposits) {
        var ds = new ArrayList<Deposit>();
        for (Deposit d : deposits) ds.add(d);
        var out = new ArrayList<JulcList<Deposit>>();
        for (int k = 0; k < ds.size(); k++) {
            Deposit d = ds.get(k);
            var dropped = new ArrayList<>(ds);
            dropped.remove(k);
            out.add(depositList(dropped));
            if (Assets.lovelaceOf(d.value()).compareTo(BigInteger.ONE) > 0) {
                var less = new ArrayList<>(ds);
                less.set(k, new Deposit(d.policy(), d.instance(), Assets.subtract(d.value(), Assets.lovelace(BigInteger.ONE)), d.memo()));
                out.add(depositList(less));
            }
            var memo = new ArrayList<>(ds);
            memo.set(k, new Deposit(d.policy(), d.instance(), d.value(), org.julclang.core.PlutusData.constr(9)));
            out.add(depositList(memo));
        }
        return out;
    }

    private static JulcList<Deposit> depositList(List<Deposit> ds) {
        JulcList<Deposit> l = JulcList.empty();
        for (int i = ds.size() - 1; i >= 0; i--) l = l.prepend(ds.get(i));
        return l;
    }

    private static JulcList<Send> sendList(List<Send> ss) {
        JulcList<Send> l = JulcList.empty();
        for (int i = ss.size() - 1; i >= 0; i--) l = l.prepend(ss.get(i));
        return l;
    }

    /**
     * Mutation rejection for an asset-aware call (M2): every transaction proposing a next state, payouts, sends, mint or
     * accepted value one step away from the interpreter's is rejected, and the accepted one passes the attack suite.
     */
    int mutantsAssets(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String kind = kindOf(method);
        assetArgs = args;
        var o = interp.transition(method, state, args, t);
        Object redeemer = assetRedeemer(method, args, t, events(o));
        var tr = transitionOf(kind, o);
        byte[] caller = t == null ? signer : t.caller().bytes();
        var txs = new ArrayList<org.julclang.state.testkit.TxModel>();
        var accepted = assetTx(method, redeemer, state, t, signer, tr);
        if (!kind.equals("destroy")) {
            for (Object m : nearbyRecords(tr.next())) txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(m, tr.payouts(), tr.sends(), tr.mint(), tr.accepted())));
        }
        if (!kind.equals("init")) {
            for (var q : nearbyPayouts(tr.payouts(), caller, kind.equals("action"))) {
                txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), q, tr.sends(), tr.mint(), tr.accepted())));
            }
            for (var q : nearbySends(tr.sends(), kind.equals("action"))) {
                txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), tr.payouts(), q, tr.mint(), tr.accepted())));
            }
            // A contract that never mints has no ByAction: its mint mutants are those of a contract that mints (Coins, Dex).
            if (exists(pkg + "." + name + "Validator$ByAction")) {
                for (var q : nearbyValues(tr.mint(), true)) {
                    txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), tr.payouts(), tr.sends(), q, tr.accepted())));
                }
            }
            for (var q : nearbyValues(tr.accepted(), false)) {
                txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), tr.payouts(), tr.sends(), tr.mint(), q)));
            }
            // M2c: a send's datum one step away (dropped, or other data), and the deposits one step away.
            for (var q : nearbyDatums(tr.sends())) {
                txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), tr.payouts(), q, tr.mint(), tr.accepted())
                        .withEvents(events(o)).withDeposits(tr.deposits())));
            }
            for (var q : nearbyDeposits(tr.deposits())) {
                txs.add(assetTx(method, redeemer, state, t, signer, Transition.full(tr.next(), tr.payouts(), tr.sends(), tr.mint(), tr.accepted())
                        .withEvents(events(o)).withDeposits(q)));
            }
        }
        var ok = evaluate(method, t, signer, accepted);   // #98 review C7: the merged signers
        assertTrue(ok.accepted(), name + "." + method + ": the unmutated transaction must be accepted\n" + ok);
        attacksRejected += org.julclang.state.testkit.Attacks.assertAllRejected(harness, accepted, AROUND);
        int n = 0;
        for (var tx : txs) {
            var v = evaluate(method, t, signer, tx);
            assertFalse(v.accepted(), name + "." + method + ": mutant #" + n + " accepted\n" + v);
            n++;
        }
        assertTrue(n > 0, name + "." + method + ": no mutants");
        mutantsRejected += n;
        return n;
    }

    /**
     * #253 (ADR-0026 M3, the staked ByAction mint): the honest transaction of an asset-aware action that mints, with the
     * spent state input moved off the staked state address (ADR-0010 I36) one component at a time: unstaked, staked to
     * another script, the script's hash under a key payment credential with the self stake kept, and another script's
     * payment credential with the self stake kept. Only the mint policy's ByAction arm reads that input's address
     * (effects.by_action with the staked flag; JuLC's byAction through isStateAddress), so each must be refused there. Each
     * is evaluated on both validators by the leg. Returns the number refused.
     */
    int stakedInputRefused(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        own.clear();
        try {
            assertTrue(interp.stakeSelf() && assets && exists(pkg + "." + name + "Validator$ByAction"), name + "." + method + ": a stakeSelf call that may mint");
            String kind = kindOf(method);
            assertEquals("action", kind, name + "." + method);
            assetArgs = args;
            var o = interp.transition(method, state, args, t);
            var accepted = assetTx(method, assetRedeemer(method, args, t, events(o)), state, t, signer, transitionOf(kind, o));
            assertFalse(accepted.mint.equals(org.julclang.ledger.Value.zero()), name + "." + method + ": the call mints or burns");
            var ok = evaluate(method, t, signer, accepted);
            assertTrue(ok.accepted(), name + "." + method + ": the unmutated transaction must be accepted\n" + ok);
            int at = -1;
            for (int i = 0; i < accepted.inputs.size(); i++) {
                if (accepted.inputs.get(i).resolved().address().equals(harness.stateAddress())) at = i;
            }
            assertTrue(at >= 0, name + "." + method + ": the state input at the staked state address");
            var addr = harness.stateAddress();
            var self = addr.stakingCredential();
            var scriptCred = addr.credential();
            var moved = new LinkedHashMap<String, org.julclang.ledger.Address>();
            moved.put("unstaked", new org.julclang.ledger.Address(scriptCred, Optional.empty()));
            moved.put("staked to another script", new org.julclang.ledger.Address(scriptCred, Optional.of(new org.julclang.ledger.StakingCredential.StakingHash(
                    new org.julclang.ledger.Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(StateHarness.fill(28, 0x5E)))))));
            moved.put("the script's hash under a key credential, the self stake kept", new org.julclang.ledger.Address(
                    new org.julclang.ledger.Credential.PubKeyCredential(new org.julclang.ledger.PubKeyHash(harness.policy())), self));
            moved.put("another script's payment credential, the self stake kept", new org.julclang.ledger.Address(
                    new org.julclang.ledger.Credential.ScriptCredential(new org.julclang.ledger.ScriptHash(StateHarness.fill(28, 0x5D))), self));
            int n = 0;
            for (var e : moved.entrySet()) {
                var c = accepted.copy();
                var in = c.inputs.get(at);
                var r = in.resolved();
                c.inputs.set(at, new org.julclang.ledger.TxInInfo(in.outRef(), new TxOut(e.getValue(), r.value(), r.datum(), r.referenceScript())));
                var v = AikenLeg.scenario(name + "." + method + ": the state input " + e.getKey(), () -> evaluate(method, t, signer, c));
                assertFalse(v.accepted(), name + "." + method + ": the state input " + e.getKey() + " is accepted\n" + v);
                n++;
            }
            mutantsRejected += n;
            return n;
        } finally {
            as(null, null);
            own.clear();
        }
    }

    // ------------------------------------------------------------------ batched actions (ADR-0004; M1c)

    /** The intent's lovelace on top of its payment (the processor's intent deposit). */
    static final BigInteger INTENT_DEPOSIT = BigInteger.valueOf(2_000_000);

    private static String cap(String method) {
        return Character.toUpperCase(method.charAt(0)) + method.substring(1);
    }

    private boolean exists(String cls) {
        try {
            load(cls);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Whether the action is batched, from the {@code .jsc} source's checked IR (review F8), never from the generated code
     * under test; the generated validator must agree (an intent variant {@code <M>Intent}, and a direct redeemer unless
     * {@code batched only}).
     */
    boolean batched(String method) {
        boolean source = interp.modifiers(method).stream().anyMatch(m -> m.startsWith("batched"));
        assertEquals(source, exists(pkg + "." + name + "Validator$" + cap(method) + "Intent"), name + "." + method + ": batched in the source and the validator");
        return source;
    }

    /** A direct call exists unless the action is {@code batched only} (from the source; the validator must agree). */
    boolean direct(String method) {
        boolean source = !interp.modifiers(method).contains("batched only");
        assertEquals(source, exists(pkg + "." + name + "Validator$" + cap(method)), name + "." + method + ": a direct redeemer in the source and the validator");
        return source;
    }

    @SuppressWarnings("unchecked")
    private org.julclang.state.runtime.IntentCodec<Object> intents() throws Exception {
        return (org.julclang.state.runtime.IntentCodec<Object>) load(pkg + "." + name + "Client").getField("INTENTS").get(null);
    }

    /**
     * A batch of one intent: {@code t.caller()} asks for {@code method(args)} paying {@code t.received()}, and the batch
     * proposes {@code next} and {@code pays} (the step's outcome as the test states it), over the harness's window. A
     * refused step proposes the input state, so the validator re-runs the step and must refuse it.
     */
    org.julclang.state.testkit.TxModel batchTx(String method, Object before, List<Object> args, Tx t, Object next, JulcList<Payout> pays)
            throws Exception {
        var codec = intents();
        var call = construct(cap(method) + "Intent", args.stream().map(this::java).toList(), "Validator$");
        var intent = codec.intent(harness.instanceId(), t.caller().bytes(), StateHarness.pkhAddress(t.caller().bytes()),
                StateHarness.T0.add(BigInteger.valueOf(3_600_000)), t.received(), call);
        var it = harness.liveIntent(1, intent, t.received().add(INTENT_DEPOSIT));
        var live = harness.live(before, t.balance());
        var pending = new org.julclang.state.runtime.Batcher.Pending(it.ref(), codec.read(intent), it.lovelace(), HEX.formatHex(it.token()), null);
        var stepPays = new ArrayList<Payout>();
        for (Payout po : pays) stepPays.add(po);
        var plan = new org.julclang.state.runtime.Batcher.Plan<>(next, t.balance().add(t.received()).subtract(StateHarness.total(pays)),
                List.of(pending), List.<List<Payout>>of(stepPays), Map.of());
        return harness.batch(live, codec, List.of(it), plan).tx();
    }

    // ------------------------------------------------------------------ mutation rejection (M1c)

    /** Values one step away from {@code v}: an Int ±1, a byte string with its last byte flipped, a map with an entry changed, dropped or added. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static List<Object> nearby(Object v) {
        var out = new ArrayList<Object>();
        switch (v) {
            case BigInteger i -> {
                out.add(i.add(BigInteger.ONE));
                out.add(i.subtract(BigInteger.ONE));
            }
            case byte[] b -> {
                byte[] c = b.length == 0 ? new byte[]{0} : b.clone();
                if (b.length > 0) c[c.length - 1] ^= 1;
                out.add(c);
            }
            case Boolean x -> out.add(!x);
            case JulcMap m -> {
                JulcMap<Object, Object> map = (JulcMap<Object, Object>) m;
                byte[] extra = new byte[28];
                Arrays.fill(extra, (byte) 0xEE);
                if (map.isEmpty()) {
                    out.add(map.insert(extra, BigInteger.ONE));
                } else {
                    Object k = map.keys().head();
                    Object val = map.lookup(k).get();
                    out.add(map.delete(k));
                    for (Object w : nearby(val)) out.add(map.delete(k).insert(k, w));
                }
            }
            default -> {
            }
        }
        return out;
    }

    /** Each state that differs from {@code s} in one non-map component by one step. */
    List<Object> nearbyStates(Object s) throws Exception {
        var comps = stateClass.getRecordComponents();
        var types = new Class<?>[comps.length];
        for (int i = 0; i < comps.length; i++) types[i] = comps[i].getType();
        var out = new ArrayList<Object>();
        for (int i = 0; i < comps.length; i++) {
            Object v = comps[i].getAccessor().invoke(s);
            for (Object w : nearby(v)) {
                var vals = new Object[comps.length];
                for (int j = 0; j < comps.length; j++) vals[j] = j == i ? w : comps[j].getAccessor().invoke(s);
                out.add(stateClass.getDeclaredConstructor(types).newInstance(vals));
            }
        }
        return out;
    }

    /**
     * Payout lists one step away from {@code pays}: an amount ±1, a recipient changed, one dropped, one more. In a
     * destroy, paying more than owed (an amount +1, one more payout) comes from the submitter's own inputs and is not an
     * attack (the validator requires each payout at least, as the attack suite's "under-paid by 1 lovelace"), so a
     * destroy's mutants only underpay; in an action every extra lovelace leaves the state output short.
     */
    static List<JulcList<Payout>> nearbyPayouts(JulcList<Payout> pays, byte[] caller) {
        return nearbyPayouts(pays, caller, true);
    }

    static List<JulcList<Payout>> nearbyPayouts(JulcList<Payout> pays, byte[] caller, boolean more) {
        var ps = new ArrayList<Payout>();
        for (Payout p : pays) ps.add(p);
        var out = new ArrayList<JulcList<Payout>>();
        for (int k = 0; k < ps.size(); k++) {
            Payout p = ps.get(k);
            // A recipient that is none of the payouts' (#130: the five-way fuzzer's keys are of any fill byte, so a fixed 0xBB
            // could be the payee itself, and the "redirected" payout the honest one).
            byte[] other = new byte[28];
            for (int b = 0xBB; ; b = (b + 1) & 0xFF) {
                Arrays.fill(other, (byte) b);
                boolean taken = false;
                for (Payout x : ps) taken |= Arrays.equals(x.to(), other);
                if (!taken) break;
            }
            for (Payout q : List.of(new Payout(p.to(), p.lovelace().add(BigInteger.ONE)), new Payout(p.to(), p.lovelace().subtract(BigInteger.ONE)),
                    new Payout(other, p.lovelace()))) {
                if (q.lovelace().signum() <= 0 || !more && q.lovelace().compareTo(p.lovelace()) > 0) continue;
                var c = new ArrayList<>(ps);
                c.set(k, q);
                out.add(list(c));
            }
            var dropped = new ArrayList<>(ps);
            dropped.remove(k);
            out.add(list(dropped));
        }
        if (more) {
            var extra = new ArrayList<>(ps);
            extra.add(new Payout(caller, BigInteger.valueOf(1_000_000)));
            out.add(list(extra));
        }
        return out;
    }

    private static JulcList<Payout> list(List<Payout> ps) {
        JulcList<Payout> l = JulcList.empty();
        for (int i = ps.size() - 1; i >= 0; i--) l = l.prepend(ps.get(i));
        return l;
    }

    /**
     * Mutation rejection: for a call the interpreter accepts, every transaction that proposes a next state one step
     * away from the interpreter's (one component changed; with maps, one extra map write too) or payouts one step away
     * (an amount ±1, another recipient, one dropped, one more) is rejected by the validator, and the accepted
     * transaction passes the attack suite ({@link org.julclang.state.testkit.Attacks}). Returns the mutants rejected.
     */
    int mutants(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        own.clear();   // #245 r3 C106
        try {
            return assets ? mutantsAssets(method, state, args, t, signer) : mutantsPlain(method, state, args, t, signer);
        } finally {
            as(null, null);
            own.clear();
        }
    }

    /**
     * M3a (ADR-0003 D3): the transaction of an owned call, as the runtime builds it: a creation mints the object's token
     * from the seed, with the instance as a reference input when the method reads it (shared); an owned action spends and
     * continues the object, its Holding naming its instance; an owned destroy spends it and burns its token. A refused call
     * proposes the object unchanged (an action), everything to the signer (a destroy) or {@code candidate} (a creation;
     * null: no transaction).
     */
    org.julclang.state.testkit.TxModel ownedTx(String method, Rec state, List<Object> args, Tx t, byte[] signer, boolean ok, Object next,
                                               JulcList<Payout> pays, Interpreter.Outcome o, Rec candidate) throws Exception {
        String kind = kindOf(method);
        var redeemerArgs = new ArrayList<Object>();
        if (kind.equals("init")) {
            redeemerArgs.add(harness.seed());
            redeemerArgs.add(harness.instanceId());
        }
        boolean move = interp.takesInto(method);
        if (move) redeemerArgs.add(OTHER);   // M3a3: a move's redeemer names its destination first (ADR-0012 D3)
        for (Object a : args) redeemerArgs.add(java(a));
        if (interp.usesTx(method)) redeemerArgs.add(ctx(t));
        // #101 review C2: a refusal's unguarded outcome proposes the events the body would emit.
        Rec unNext = ok ? null : unguardedNext;
        List<Object> unEvents = ok ? null : unguardedEvents;
        unguardedNext = null;
        unguardedEvents = null;
        if (interp.carriesEvents(method)) redeemerArgs.add(unEvents != null ? java(unEvents) : events(o));
        Object redeemer = construct(cap(method), redeemerArgs);
        // The arguments as an attacker may send them (raw, not re-encoded canonically).
        var encoded = (org.julclang.core.PlutusData.ConstrData) StateHarness.data(redeemer);
        var fields = new ArrayList<>(encoded.fields());
        int offset = kind.equals("init") ? 2 : move ? 1 : 0;
        for (int i = 0; i < args.size(); i++) fields.set(offset + i, rawArg(method, i, args.get(i), encoded.constructorTag(), offset + i));
        redeemer = new org.julclang.core.PlutusData.ConstrData(encoded.constructorTag(), fields);
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        Object shared = interp.takesShared(method) ? java(t.shared()) : null;
        var tx = switch (kind) {
            case "init" -> {
                Object first = ok ? next : candidate == null ? null : java(candidate);
                yield first == null ? null : harness.createObject(redeemer, holding(first), shared == null ? java(defaultShared) : shared, c);
            }
            case "action" -> {
                Object before = java(state);
                var live = harness.liveObject(holding(before), t == null ? BigInteger.ZERO : t.balance());
                Object proposed = ok ? next : unNext != null ? java(unNext) : before;
                if (!move) yield harness.actObject(live, redeemer, holding(proposed), pays, signer, c, shared);
                // M3a3: a move continues its object under the destination, which admits it in the same transaction.
                yield withDestination(harness.actObject(live, redeemer, holding(proposed, OTHER), pays, signer, c, shared), state, t);
            }
            default -> {
                // An owned destroy's balance is everything the object holds, deposit included.
                Object before = java(state);
                var live = harness.liveObject(holding(before), t.balance().subtract(BigInteger.valueOf(harness.minAda())));
                var d = harness.destroyObject(live, redeemer, construct("BurnInstance", List.of()), ok ? pays : Payouts.of(signer, live.lovelace()),
                        signer, c);
                // M3a2: an owned destroy that reads the instance (examples/market's buy; Studio's release) has it by reference.
                if (shared != null) d.referenceInputs.add(harness.instanceReference(shared));
                yield d;
            }
        };
        // M3a2: an object's BigMaps (without native assets) carry the honest call's claims.
        if (tx == null || !keepsMaps(ownedClass(method))) return tx;
        assetArgs = args;
        return harness.withClaims(tx, mapClaims(method, ownedClass(method), kind.equals("init") ? null : java(state), kind, t,
                kind.equals("init") ? harness.seed() : StateHarness.OBJECT_REF));
    }

    /** M3a: the instance state a creation that reads none still finds as its reference input (the runtime always adds it). */
    Rec defaultShared;

    /** M3a: the mutants of an owned call (its next object, payouts and events one step away), each rejected by the validator. */
    private int mutantsOwned(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String kind = kindOf(method);
        var o = interp.transition(method, state, args, t);
        Object next = kind.equals("destroy") ? null : java(o.value());
        JulcList<Payout> pays = payouts(o.payouts());
        var accepted = ownedTx(method, state, args, t, signer, true, next, pays, o, null);
        byte[] caller = t == null ? signer : t.caller().bytes();
        var txs = new ArrayList<org.julclang.state.testkit.TxModel>();
        if (next != null) for (Object m : nearbyRecords(next)) txs.add(ownedTx(method, state, args, t, signer, true, m, pays, o, null));
        // Security review A3 (I19): a creation's object pinned to another instance of the policy than the redeemer's, its
        // value unchanged (Attacks' "object's instance changed" covers the spends).
        if (kind.equals("init")) {
            var pinned = accepted.copy();
            var out = pinned.outputs.get(pinned.stateOutput);
            var datum = (org.julclang.core.PlutusData.ConstrData) ((org.julclang.ledger.OutputDatum.OutputDatumInline) out.datum()).datum();
            var fs = new ArrayList<>(datum.fields());
            fs.set(0, org.julclang.core.PlutusData.bytes(StateHarness.fill(32, 0x77)));
            pinned.outputs.set(pinned.stateOutput, new org.julclang.ledger.TxOut(out.address(), out.value(),
                    new org.julclang.ledger.OutputDatum.OutputDatumInline(new org.julclang.core.PlutusData.ConstrData(datum.tag(), fs)),
                    out.referenceScript()));
            txs.add(pinned);
        }
        if (!kind.equals("init")) {
            for (var q : nearbyPayouts(pays, caller, kind.equals("action"))) txs.add(ownedTx(method, state, args, t, signer, true, next, q, o, null));
        }
        var ok = evaluate(method, t, signer, accepted);
        assertTrue(ok.accepted(), name + "." + method + ": the unmutated transaction must be accepted\n" + ok);
        attacksRejected += org.julclang.state.testkit.Attacks.assertAllRejected(harness, accepted, AROUND);
        int n = 0;
        for (var tx : txs) {
            var v = evaluate(method, t, signer, tx);
            assertFalse(v.accepted(), name + "." + method + ": mutant #" + n + " accepted\n" + v);
            n++;
        }
        assertTrue(n > 0, name + "." + method + ": no mutants");
        mutantsRejected += n;
        return n;
    }

    /** {@link #nearbyStates} for any record of the contract (an owned object's value, M3a). */
    List<Object> nearbyRecords(Object s) throws Exception {
        var rc = s.getClass();
        var comps = rc.getRecordComponents();
        var types = new Class<?>[comps.length];
        for (int i = 0; i < comps.length; i++) types[i] = comps[i].getType();
        var out = new ArrayList<Object>();
        for (int i = 0; i < comps.length; i++) {
            Object v = comps[i].getAccessor().invoke(s);
            for (Object w : nearby(v)) {
                var vals = new Object[comps.length];
                for (int j = 0; j < comps.length; j++) vals[j] = j == i ? w : comps[j].getAccessor().invoke(s);
                out.add(rc.getDeclaredConstructor(types).newInstance(vals));
            }
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private int mutantsPlain(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        if (keyedType(method) != null) return mutantsKeyed(method, state, args, t, signer);
        if (owned(method)) return mutantsOwned(method, state, args, t, signer);
        String kind = kindOf(method);
        var o = interp.transition(method, state, args, t);
        var redeemerArgs = new ArrayList<Object>();
        if (kind.equals("init")) redeemerArgs.add(harness.seed());
        for (Object a : args) redeemerArgs.add(java(a));
        if (interp.usesTx(method)) redeemerArgs.add(ctx(t));
        // M2b: the events the method returns, last; the mutants below also carry events one step away.
        boolean ev = interp.carriesEvents(method);
        if (ev) redeemerArgs.add(events(o));
        Ctx c = interp.usesTx(method) ? ctx(t) : null;
        byte[] caller = t == null ? signer : t.caller().bytes();
        var txs = new ArrayList<org.julclang.state.testkit.TxModel>();
        org.julclang.state.testkit.TxModel accepted;
        var ms = new MerkleSupport(store);
        switch (kind) {
            case "init" -> {
                Object redeemer = construct("CreateInstance", redeemerArgs);
                Object first = java(o.value());
                if (hasMaps()) {
                    var p = ms.prepareCreation(harness.policy(), (Class) stateClass, first, harness.seed());
                    accepted = harness.withClaims(harness.create(redeemer, p.stored(), c), p.claims());
                    for (Object m : nearbyStates(p.stored())) txs.add(harness.withClaims(harness.create(redeemer, m, c), p.claims()));
                } else {
                    accepted = withHeads(harness.create(redeemer, first, c));   // M3b: a keyed contract's heads
                    for (Object m : nearbyStates(first)) txs.add(withHeads(harness.create(redeemer, m, c)));
                }
            }
            case "action" -> {
                Object before = java(state);
                JulcList<Payout> pays = payouts(o.payouts());
                if (batched(method)) {
                    Object next = java(o.value());
                    accepted = batchTx(method, before, args, t, next, pays);
                    for (Object m : nearbyStates(next)) txs.add(batchTx(method, before, args, t, m, pays));
                    for (var q : nearbyPayouts(pays, caller)) txs.add(batchTx(method, before, args, t, next, q));
                    break;
                }
                Object redeemer = construct(cap(method), redeemerArgs);
                var live = harness.live(before, t == null ? BigInteger.ZERO : t.balance());
                if (!hasMaps()) {
                    Object next = java(o.value());
                    accepted = harness.act(live, redeemer, next, pays, signer, c);
                    for (Object m : nearbyStates(next)) txs.add(harness.act(live, redeemer, m, pays, signer, c));
                    for (var q : nearbyPayouts(pays, caller)) txs.add(harness.act(live, redeemer, next, q, signer, c));
                    if (ev) for (Object r : nearbyEventRedeemers(method, redeemerArgs)) txs.add(harness.act(live, r, next, pays, signer, c));
                } else {
                    Object after = nextState(run(ms, method, before, args, t));
                    var p = ms.prepare(harness.policy(), (Class) stateClass, before, after, StateHarness.LIVE_REF);
                    accepted = harness.withClaims(harness.act(live, redeemer, p.stored(), pays, signer, c), p.claims());
                    for (Object m : nearbyStates(p.stored())) txs.add(harness.withClaims(harness.act(live, redeemer, m, pays, signer, c), p.claims()));
                    for (var q : nearbyPayouts(pays, caller)) txs.add(harness.withClaims(harness.act(live, redeemer, p.stored(), q, signer, c), p.claims()));
                    // One extra map write the method did not make (a stranger's balance set), with honest witnesses for it.
                    var ms2 = new MerkleSupport(store);
                    Object tampered = ms2.run(() -> {
                        try {
                            Object n = nextState(invoke(method, before, args, t));
                            return extraWrite(n);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    var p2 = ms2.prepare(harness.policy(), (Class) stateClass, before, tampered, StateHarness.LIVE_REF);
                    txs.add(harness.withClaims(harness.act(live, redeemer, p2.stored(), pays, signer, c), p2.claims()));
                }
            }
            case "destroy" -> {
                Object before = java(state);
                Object redeemer = construct(cap(method), redeemerArgs);
                var live = harness.live(before, t.balance().subtract(BigInteger.valueOf(harness.minAda())));
                Object burn = construct("BurnInstance", List.of());
                JulcList<Payout> pays = payouts(o.payouts());
                List<org.julclang.state.api.mpf.MapClaim> claims = null;
                if (hasMaps()) {
                    run(ms, method, before, args, t);
                    claims = ms.prepare(harness.policy(), (Class) stateClass, before, null, StateHarness.LIVE_REF).claims();
                }
                accepted = harness.destroy(live, redeemer, burn, pays, signer, c);
                if (claims != null) accepted = harness.withClaims(accepted, claims);
                if (ev) for (Object r : nearbyEventRedeemers(method, redeemerArgs)) txs.add(harness.destroy(live, r, burn, pays, signer, c));
                for (var q : nearbyPayouts(pays, caller, false)) {
                    var tx = harness.destroy(live, redeemer, burn, q, signer, c);
                    txs.add(claims != null ? harness.withClaims(tx, claims) : tx);
                }
            }
            default -> {
                return 0;
            }
        }
        // M2c: the read states the call references, in every transaction (ADR-0011 D2).
        accepted = withReads(method, accepted, t);
        for (var x : txs) withReads(method, x, t);
        var ok = evaluate(method, accepted);
        assertTrue(ok.accepted(), name + "." + method + ": the unmutated transaction must be accepted\n" + ok);
        attacksRejected += org.julclang.state.testkit.Attacks.assertAllRejected(harness, accepted, AROUND);
        int n = 0;
        for (var tx : txs) {
            var v = evaluate(method, tx);
            assertFalse(v.accepted(), name + "." + method + ": mutant #" + n + " accepted\n" + v);
            n++;
        }
        assertTrue(n > 0, name + "." + method + ": no mutants");
        mutantsRejected += n;
        return n;
    }

    /**
     * M2b: the method's redeemer with its events one step away (I35): each dropped, the first repeated, the first one's
     * first field one step away. The validator must refuse each, since the redeemer then carries other events than the
     * method returns.
     */
    @SuppressWarnings("unchecked")
    List<Object> nearbyEventRedeemers(String method, List<Object> redeemerArgs) throws Exception {
        var evs = new ArrayList<Object>();
        for (Object e : (JulcList<Object>) redeemerArgs.getLast()) evs.add(e);
        var lists = new ArrayList<List<Object>>();
        for (int k = 0; k < evs.size(); k++) {
            var dropped = new ArrayList<>(evs);
            dropped.remove(k);
            lists.add(dropped);
        }
        if (!evs.isEmpty()) {
            var twice = new ArrayList<>(evs);
            twice.add(evs.getFirst());
            lists.add(twice);
            Object first = evs.getFirst();
            var comps = first.getClass().getRecordComponents();
            if (comps.length > 0) {
                var types = new Class<?>[comps.length];
                for (int i = 0; i < comps.length; i++) types[i] = comps[i].getType();
                for (Object w : nearby(comps[0].getAccessor().invoke(first))) {
                    var vals = new Object[comps.length];
                    for (int j = 0; j < comps.length; j++) vals[j] = j == 0 ? w : comps[j].getAccessor().invoke(first);
                    var changed = new ArrayList<>(evs);
                    changed.set(0, first.getClass().getDeclaredConstructor(types).newInstance(vals));
                    lists.add(changed);
                }
            }
        }
        var out = new ArrayList<Object>();
        for (var l : lists) {
            var args = new ArrayList<>(redeemerArgs);
            args.set(args.size() - 1, l.isEmpty() ? JulcList.empty() : JulcList.of(l.toArray()));
            out.add(construct(cap(method), args));
        }
        return out;
    }

    /** {@code next} with one more write to its first BigMap (a fresh key set to 1), as a cheating client would add. */
    private Object extraWrite(Object next) throws Exception {
        var comps = stateClass.getRecordComponents();
        var types = new Class<?>[comps.length];
        var vals = new Object[comps.length];
        boolean done = false;
        for (int i = 0; i < comps.length; i++) {
            types[i] = comps[i].getType();
            vals[i] = comps[i].getAccessor().invoke(next);
            if (!done && vals[i] instanceof MerkleMap m) {
                byte[] k = new byte[28];
                Arrays.fill(k, (byte) 0xEE);
                vals[i] = MerkleMaps.putInt(m, k, BigInteger.ONE);
                done = true;
            }
        }
        return stateClass.getDeclaredConstructor(types).newInstance(vals);
    }

    Object construct(String variant, List<Object> values) throws Exception {
        return construct(variant, values, "Validator$");
    }

    private Object construct(String variant, List<Object> values, String in) throws Exception {
        Class<?> rc = load(pkg + "." + name + in + variant);
        var comps = rc.getRecordComponents();
        var types = new Class<?>[comps.length];
        for (int i = 0; i < comps.length; i++) types[i] = comps[i].getType();
        return rc.getDeclaredConstructor(types).newInstance(values.toArray());
    }

    // ------------------------------------------------------------------ the Java example, as a reference (M1c review F8)

    Class<?> reference;
    String referenceInit;
    /** Calls whose outcome on the Java example differs from the port's (each test states which it expects). */
    final List<String> javaDiffs = new ArrayList<>();

    /** The Java example's state record (dex's is Pool; M2). */
    String referenceState = "State";
    /** M3c: the Java example's @Migrate method (examples/upgrade's CounterV2.adopt). */
    String referenceMigrate = "adopt";

    /** Also runs every vector on the Java example {@code pkg.<name>}, whose init is {@code init}, and records differences. */
    FourWay reference(String pkg, String init) throws Exception {
        javaDiffs.clear();   // a test sets its reference first: its comparisons are its own (a repeated run, AikenLegMutants)
        this.reference = load(pkg + "." + name);
        this.referenceInit = init;
        return this;
    }

    /** M2c: as {@link #reference(String, String)}, the Java example's contract named {@code javaName} (oracle's Shop for Kiosk). */
    FourWay referenceNamed(String pkg, String javaName, String init) throws Exception {
        javaDiffs.clear();   // a test sets its reference first: its comparisons are its own (a repeated run, AikenLegMutants)
        this.reference = load(pkg + "." + javaName);
        this.referenceInit = init;
        return this;
    }

    /** As {@link #reference(String, String)}, the Java example's state record named {@code state}. */
    FourWay reference(String pkg, String init, String state) throws Exception {
        this.referenceState = state;
        return reference(pkg, init);
    }

    /** The Java example's JVM outcome, encoded as {@link #jvm} encodes the port's ("refused" when it fails). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    String javaReference(String method, Rec state, List<Object> args, Tx t) throws Exception {
        String kind = kindOf(method);
        Class<?> rs = load(reference.getName() + "$" + referenceState);
        Object before = state == null ? null : java(state, reference);
        // M3a: an owned init keeps its name; M3c: an init migrate is the Java example's @Migrate method (examples/upgrade's adopt).
        String m = interp.kind(method).equals("init") ? referenceInit : interp.kind(method).equals("migrate") ? referenceMigrate : method;
        Method found = null;
        for (Method x : reference.getDeclaredMethods()) if (x.getName().equals(m) && java.lang.reflect.Modifier.isStatic(x.getModifiers())) found = x;
        assertNotNull(found, reference.getName() + "." + m);
        var call = new ArrayList<Object>();
        if (before != null) call.add(before);
        // M3a: the shared state and a move's destination, right after the object.
        if (interp.takesShared(method)) call.add(java(t.shared(), reference));
        if (interp.takesInto(method)) call.add(java(t.into(), reference));
        // M2b: the Java example's params record, where its method takes it (directly after the state, first in an init).
        if (params != null && call.size() < found.getParameterCount() && found.getParameterTypes()[call.size()].getSimpleName().equals("Config")) {
            call.add(java(params, reference));
        }
        // M2c: the read states, right after the params.
        for (String f : interp.reads(method)) call.add(java(t.reads().get(f), reference));
        // M3c: an init migrate's adopted state, right after the params.
        if (interp.adoptsFrom(method) != null) call.add(java(t.prior().state(), reference));
        for (Object a : args) call.add(java(a, reference));
        // The Ctx and the Funds (M2) the Java method takes after its arguments, by type.
        for (int i = call.size(); i < found.getParameterCount(); i++) call.add(found.getParameterTypes()[i] == Funds.class ? javaFunds(t) : ctx(t));
        final Method target = found;
        var ms = new MerkleSupport(store);
        Object[] out = new Object[1];
        Throwable[] failed = new Throwable[1];
        ms.run(() -> {
            try {
                out[0] = target.invoke(null, call.toArray());
            } catch (InvocationTargetException e) {
                failed[0] = e.getCause();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        if (failed[0] != null) {
            if (failed[0] instanceof RequireException || failed[0] instanceof ArithmeticException) return "refused";
            throw new IllegalStateException(reference.getName() + "." + m, failed[0]);
        }
        Object r = out[0];
        if (kind.equals("view")) return "ok:" + data(r).serializeToHex();
        if (assets) return "ok:" + jvmStep(r, kind, rs, events);
        if (r instanceof JulcList<?> l) return "ok:" + encoded(null, (JulcList<Payout>) l, null);
        // M3a: an owned method's plain result is an object of an owned type of the example.
        boolean plain = rs.isInstance(r) || owned(method) && r.getClass().getEnclosingClass() == reference
                && r.getClass().getSimpleName().equals(interp.ownedType(method));
        Object next = kind.equals("destroy") ? null : plain ? r : r.getClass().getMethod("state").invoke(r);
        JulcList<Payout> pays = plain ? null : (JulcList<Payout>) component(r, "payouts");
        JulcList<?> evs = plain ? null : (JulcList<?>) component(r, "events");
        if (hasMaps()) {
            next = kind.equals("init") ? ms.prepareCreation(harness.policy(), (Class) rs, next, harness.seed()).stored()
                    : ms.prepare(harness.policy(), (Class) rs, before, next, StateHarness.LIVE_REF).stored();
        }
        return "ok:" + encoded(next, pays, evs);
    }

    /**
     * All four legs (two for a view), asserted equal; returns the agreed outcome. The call is also recorded for the fifth
     * leg, the JavaScript interpreter, which {@link JsLeg#check} runs over every recorded call at the end of a suite.
     */
    String check(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        return check(method, state, args, t, signer, null);
    }

    String check(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate) throws Exception {
        own.clear();   // #245 r3 C106: a call starts with no own-script reference, and leaves none
        try {
            return checkOnce(method, state, args, t, signer, candidate);
        } finally {
            as(null, null);
            own.clear();
        }
    }

    private String checkOnce(String method, Rec state, List<Object> args, Tx t, byte[] signer, Rec candidate) throws Exception {
        // The interpreters see the keys that sign the transaction the validator evaluates (semantics §2.6: 'only f'). A
        // method that reads nothing else of the transaction is called without one on the other legs (usesCtx: false).
        // A batched action's step in a batch is signed by the batcher, its caller being the intent's owner, who signed the
        // intent (ADR-0004; semantics §2, #80 review S5): its τ.signers are the intent's, the caller alone.
        Tx ti = t != null && kindOf(method).equals("action") && batched(method) ? t.signedBy(List.of(t.caller())) : keyedTi(method, itx(t, signer));
        String what = name + "." + method + " " + args + " " + (t == null ? "" : t);
        // The Java interpreter's outcome; a Limit (its stack ran out) propagates and fails the test (semantics §2, the transaction-level rules).
        Interpreter.Outcome o = null;
        Interpreter.Refused refused = null;
        try {
            o = interp.call(method, state, args, ti);
        } catch (Interpreter.Refused e) {
            refused = e;
        } catch (Interpreter.Limit e) {
            // A java: library call (M4b): no answer from the interpreters; the JVM starts the comparison (three legs).
            if (!threeLegs || !e.getMessage().contains("has no reference semantics")) throw e;
            noAnswers++;
            String jv = jvm(method, state, args, t);
            if (!kindOf(method).equals("view")) {
                assertEquals(jv, transition(method, state, args, t), "transition program vs JVM: " + what);
                Boolean accepted = validator(method, state, args, t, signer, candidate);
                if (accepted != null) assertEquals(!jv.equals("refused"), accepted, "validator vs JVM: " + what + " " + lastVerdict);
            }
            lastRefusal = null;
            calls++;
            if (jv.equals("refused")) refusals++;
            return jv;
        }
        interpreterAnswers++;
        String want = refused != null ? "refused" : encode(method, o);
        lastRefusal = refused == null ? null : refused.refusal();
        // The JVM method and the transition program compute the transition alone: a broken modifier (§2.6) is the
        // validator's to refuse, so they are compared with the interpreter's transition, which then succeeds.
        // M2b: so are the output checks (an invariant, a quorum's shape: semantics §2.7), which only the validator makes.
        // M3b: so are a keyed call's list rules (semantics §2.9: the anchor, the window, the cooldown, the key's length, signer,
        // place and fixity), which the validator's policy and node arms check.
        // M3c: so are a migration's halves (semantics §2.11: the successor minted, the instance adopted), the validators'.
        boolean modifier = refused != null && (refused.refusal().startsWith("modifier:") || refused.refusal().startsWith("invariant:")
                || refused.refusal().startsWith("keyed:") || refused.refusal().startsWith("migrate:"));
        String body = modifier ? interpreted(method, state, args, ti) : want;
        if (o != null) JsLeg.canonical(o.value(), what);
        assertEquals(body, jvm(method, state, args, t), "JVM vs interpreter: " + what);
        // ADR-0026 I8 (#245 C85): a require's refusal names the same key on the JVM as in the interpreters (the .jsc site's
        // message), and, below, in both validators' refusals, in both builds.
        String requireKey = refused != null && refused.refusal().startsWith("require:") ? refused.refusal().split(":", 4)[3] : null;
        if (requireKey != null) assertEquals(requireKey, lastJvmKey, "I8: the JVM's require key against the interpreter's: " + what);
        jsCalls.add(JsLeg.call(method, state, args, ti, params, want, o, refused, what));
        if (reference != null) {
            String ref = javaReference(method, state, args, t);
            if (!ref.equals(body)) javaDiffs.add(what + ": the Java example " + (ref.equals("refused") ? "refuses" : "accepts") + ", the port "
                    + (body.equals("refused") ? "refuses" : "accepts") + (ref.startsWith("ok:") && body.startsWith("ok:") ? " (different results)" : ""));
        }
        if (!kindOf(method).equals("view")) {
            assertEquals(body, transition(method, state, args, t), "transition program vs interpreter: " + what);
            boolean keyed = requireKey != null && AikenLeg.MUTANT.get() == null;
            if (keyed) AikenLeg.REFUSALS.set(new ArrayList<>());
            if (keyed) AikenLeg.REFUSAL_TRACES.set(new ArrayList<>());
            Boolean accepted;
            Throwable primary = null;
            try {
                accepted = validator(method, state, args, t, signer, candidate);
            } catch (Exception | Error x) {
                primary = x;
                throw x;
            } finally {
                // #245 r2 V507: a parity failure after the validator threw never replaces that exception (it is kept as
                // suppressed); after a normal return it is the call's failure.
                try {
                    if (keyed) jvmKeyParity(requireKey, AikenLeg.REFUSALS.get(), AikenLeg.REFUSAL_TRACES.get(), what);
                } catch (RuntimeException | Error parity) {
                    if (primary == null) throw parity;
                    primary.addSuppressed(parity);
                } finally {
                    AikenLeg.REFUSALS.remove();
                    AikenLeg.REFUSAL_TRACES.remove();
                }
            }
            if (transactionLevel) {
                assertEquals(Boolean.FALSE, accepted, "a transaction-level failure: the validator (or the ledger) refuses " + what + " " + lastVerdict);
            } else if (accepted != null) {
                assertEquals(!want.equals("refused"), accepted, "validator vs interpreter: " + what + " " + lastVerdict);
                if (refused != null) keyedParity(method, refused.refusal(), lastVerdict, what);
            }
        }
        calls++;
        if (want.equals("refused")) refusals++;
        return want;
    }

    /** Set while {@link #transactionLevel} runs a call. */
    private boolean transactionLevel;

    /**
     * A call that fails only at the transaction (semantics §2, the transaction-level rules): both interpreters, the JVM
     * method and the transition program accept it and agree, and the transaction built from their outcome is refused, by
     * the validator or by the ledger (StateHarness.ledgerProblem). Returns the agreed outcome; {@link #lastVerdict} says
     * which refused.
     */
    String transactionLevel(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        transactionLevel = true;
        try {
            String out = check(method, state, args, t, signer);
            assertTrue(out.startsWith("ok:"), "the call itself succeeds: " + name + "." + method + " " + args);
            transactionLevelRefusals++;
            return out;
        } finally {
            transactionLevel = false;
        }
    }

    /** Set by the forcing guards: {@link #rawCall} expects the validators to refuse what the interpreters accept. */
    boolean rawExpectRefusal;

    /**
     * A call on the raw params path ({@link #withRawParams}): {@link #check} for the honest data, {@link #transactionLevel}
     * (the interpreters accept, the validators refuse) for malformed data, as {@link #rawExpectRefusal} says.
     */
    String rawCall(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        return rawExpectRefusal ? transactionLevel(method, state, args, t, signer) : check(method, state, args, t, signer);
    }

    /** Calls that fail only at the transaction ({@link #transactionLevel}). */
    int transactionLevelRefusals;

    /**
     * The transaction the interpreters see: {@code t} signed by {@code signer} and by its caller (semantics §2: the
     * caller is among the signers; review S6 on #76), or the signer's alone when {@code t} is null. The validator's
     * transaction is signed by the same keys ({@link #evaluate}).
     */
    static Tx interpreterTx(Tx t, byte[] signer) {
        if (signer == null) return t;
        if (t == null) return new Tx(Bytes.of(signer), BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
        var keys = new ArrayList<Bytes>(List.of(Bytes.of(signer)));
        if (!keys.contains(t.caller())) keys.add(t.caller());
        return t.signedBy(keys);
    }

    /**
     * Evaluates {@code tx} signed by the keys the interpreters see ({@link #itx}): the signer (or M2b's {@link #signers})
     * and the caller, and approved by {@link #approvers}.
     */
    private StateHarness.Verdict evaluate(String method, Tx t, byte[] signer, org.julclang.state.testkit.TxModel tx) {
        // #245 r4 C115/C116: the references are bound to this transaction when it is evaluated (eval), each encoding where its
        // data object sits; the encodings end with the call (check, validator, mutants: own.clear() at its start and end).
        return evaluateOnce(method, t, signer, tx);
    }

    private StateHarness.Verdict evaluateOnce(String method, Tx t, byte[] signer, org.julclang.state.testkit.TxModel tx) {
        signedAndApproved(method, tx);
        Tx ti = itx(t, signer);
        if (ti != null && (signer != null || signers != null) && tx.signers.stream().noneMatch(k -> java.util.Arrays.equals(k, ti.caller().bytes()))) {
            tx.signers.add(ti.caller().bytes());
        }
        if (txTweak != null) txTweak.accept(tx);
        AikenLeg.CALL.set(name + "." + method);
        StateHarness.Verdict verdict;
        try {
            verdict = AikenLeg.within(name + "." + method, () -> eval(tx));   // #253 C138: the scenario
        } finally {
            AikenLeg.CALL.remove();
        }
        // #262 r12 (ADR-0026 D10 on M4): with the M3/M4 leg on, an accepted transaction carrying map claims also meets the
        // claims' old-root attack (mapClaimAttacks): each arm's mapsOpened and mapsCommitted decided by a verdict.
        if (verdict.accepted() && tx.mapClaims != null && !tx.mapClaims.isEmpty() && AikenLeg.onM3() && AikenLeg.M3.contains(name)) {
            for (var e : mapClaimAttacks(tx).entrySet()) {
                var v = AikenLeg.within(name + "." + method, () -> eval(e.getValue()));
                assertTrue(contractRefused(v), name + "." + method + ": " + e.getKey() + " accepted by the contract's validator\n" + v);
                attacksRejected++;
            }
        }
        // #262 r12 (ADR-0026 D10 on M4): the M4 legs keep M2's attack suite off (it waits for #245), but an accepted
        // transaction there meets the registry claims' attacks and honest variants (#245 C81), so effects.made_all's and
        // settle's refuses (no deposit into a call that receives none) are decided by a verdict on M4's contracts too.
        if (verdict.accepted() && AikenLeg.onM4() && AikenLeg.M4.contains(name) && !AikenLeg.attacks(this)) {
            for (var e : depositAttacks(tx, method).entrySet()) {
                var v = AikenLeg.within(name + "." + method, () -> eval(e.getValue()));
                assertFalse(v.accepted(), name + "." + method + ": " + e.getKey() + " accepted\n" + v);
                attacksRejected++;
            }
            for (var e : depositVariants(tx).entrySet()) {
                var v = AikenLeg.within(name + "." + method, () -> eval(e.getValue()));
                assertTrue(v.accepted(), name + "." + method + ": " + e.getKey() + " refused\n" + v);
                variantsAccepted++;
            }
        }
        // ADR-0026 M2: with the Aiken leg on, an accepted transaction (keyed and owned calls do not come here) also meets
        // the attack suite, so the instance checks (create, continue, burn) are decided on
        // both validators for every contract with an Aiken leg, as examples:dsl-aiken's harness tests decide them for M1.
        if (verdict.accepted() && AikenLeg.attacks(this)) {
            for (var a : org.julclang.state.testkit.Attacks.applicable(harness, tx)) {
                // The validator leg signs with the caller whether or not the method checks it (the four-way vectors decide
                // the signature checks, with and without the signer): the attack that drops it does not apply here.
                if (a.name().equals("required signer missing")) continue;
                var v = eval(a.mutate().apply(tx));
                assertFalse(v.accepted(), name + "." + method + ": attack '" + a.name() + "' accepted\n" + v);
                attacksRejected++;
            }
            // The two attacks examples:dsl-aiken's M1RefusalsAikenTest makes per contract, made here for every one: the state
            // UTxO holding a token of the policy that is not an instance token (each spend arm's kind check), and the create
            // minted under the burn redeemer (the burn arm's only-burns check).
            org.julclang.state.testkit.TxModel hostile = null;
            String what = null;
            try {
                if (tx.kind == org.julclang.state.testkit.TxModel.Kind.CREATE) {
                    hostile = tx.copy();
                    hostile.mintRedeemer = StateHarness.data(construct("BurnInstance", List.of()));
                    what = "the create minted under the burn redeemer";
                } else if (!tx.inputs.isEmpty() && (tx.kind == org.julclang.state.testkit.TxModel.Kind.ACTION
                        || tx.kind == org.julclang.state.testkit.TxModel.Kind.DESTROY)) {
                    hostile = otherKind(tx);
                    what = "a state UTxO holding a token of the policy that is not an instance token";
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            if (hostile != null) {
                var h0 = hostile;
                var v = org.julclang.state.testkit.LedgerShape.underAttack(what.startsWith("a state UTxO") ? "otherKind" : "burnRedeemerCreate", () -> eval(h0));
                assertFalse(v.accepted(), name + "." + method + ": " + what + " accepted\n" + v);
                attacksRejected++;
            }
            for (var e : ledgerImpossible(tx).entrySet()) {
                // #245 r8: an off-ledger base such a vector yields (the instance token renamed to 30 bytes, accepted by both
                // policies' burn arms while the spend refuses) is attributed to it in its pin row (LedgerShape.offLedger).
                var t0 = e.getValue();
                var v = org.julclang.state.testkit.LedgerShape.underAttack("ledgerImpossible (" + e.getKey() + ")", () -> eval(t0));
                assertFalse(v.accepted(), name + "." + method + ": " + e.getKey() + " accepted\n" + v);
                attacksRejected++;
            }
            for (var e : effectAttacks(tx).entrySet()) {
                var v = eval(e.getValue());
                assertFalse(v.accepted(), name + "." + method + ": " + e.getKey() + " accepted\n" + v);
                attacksRejected++;
            }
            for (var e : depositAttacks(tx, method).entrySet()) {
                var v = eval(e.getValue());
                assertFalse(v.accepted(), name + "." + method + ": " + e.getKey() + " accepted\n" + v);
                attacksRejected++;
            }
            // #245 C81: honest variants of an accepted transaction, which both validators accept (a mutant that refuses one is
            // killed by the verdict).
            for (var e : depositVariants(tx).entrySet()) {
                var v = eval(e.getValue());
                assertTrue(v.accepted(), name + "." + method + ": " + e.getKey() + " refused\n" + v);
                variantsAccepted++;
            }
        }
        return verdict;
    }

    /**
     * #262 r12: the map-claim attacks on an accepted transaction: every claim's old root replaced (the claims otherwise the
     * honest ones), which open's and commit's old-root checks refuse (a creation's commit expects the empty root). Generic
     * over every map call the four-way tests make, so each arm's mapsOpened (alone on a destroy, beside mapsCommitted on a
     * continuing arm: their group) and each creation's mapsCommitted meet a verdict.
     */
    static Map<String, org.julclang.state.testkit.TxModel> mapClaimAttacks(org.julclang.state.testkit.TxModel tx) {
        var out = new LinkedHashMap<String, org.julclang.state.testkit.TxModel>();
        var forged = tx.copy();
        var claims = new ArrayList<org.julclang.state.api.mpf.MapClaim>();
        for (var c : tx.mapClaims) {
            claims.add(new org.julclang.state.api.mpf.MapClaim(c.policy(), c.owner(), c.field(), StateHarness.fill(32, 0x9D), c.reads(),
                    c.writes(), c.newRoot()));
        }
        forged.mapClaims = claims;
        out.put("the map claims' old root forged", forged);
        return out;
    }

    /** Whether a script other than the map verifier refused (the contract's validator decided the transaction). */
    static boolean contractRefused(StateHarness.Verdict v) {
        return v.results().entrySet().stream().anyMatch(e -> !e.getKey().equals("MAP VERIFIER") && !e.getKey().equals("OUTPUT VERIFIER")
                && !e.getValue().isSuccess());
    }

    /** #245 C81: the honest deposit variants accepted ({@link #depositVariants}). */
    int variantsAccepted;

    /** The claims of the deposits {@code tx}'s call makes (on other instances' outputs), in registry order. */
    private static List<DepositClaim> madeClaims(org.julclang.state.testkit.TxModel tx) {
        var out = new ArrayList<DepositClaim>();
        if (tx.depositClaims != null) for (var c : tx.depositClaims) if (c.output().intValue() != tx.stateOutput) out.add(c);
        return out;
    }

    /** A spent input of {@code tx} other than {@code by}: another depositor the output verifier accepts. */
    private static org.julclang.ledger.TxOutRef otherInput(org.julclang.state.testkit.TxModel tx, org.julclang.ledger.TxOutRef by) {
        for (var i : tx.inputs) if (!i.outRef().equals(by)) return i.outRef();
        return null;
    }

    private static org.julclang.state.testkit.TxModel withDepositClaims(org.julclang.state.testkit.TxModel tx, List<DepositClaim> claims) {
        var t = tx.copy();
        var cs = new ArrayList<>(claims);
        cs.sort(java.util.Comparator.comparing(DepositClaim::output));   // the output verifier's order (stable)
        t.depositClaims = cs;
        return t;
    }

    /**
     * #245 C81 (effects.made_all, effects.no_deposits_at): attacks on the registry claims of an accepted transaction, each
     * refused by the validator: for each deposit the call makes, its claim naming another output while another depositor's
     * identical claim names the deposit's (only the claim's by tells them apart), and its claim's memo replaced; and, on a
     * call that receives nothing in a contract that receives deposits, a deposit claimed on its continuing output.
     */
    private Map<String, org.julclang.state.testkit.TxModel> depositAttacks(org.julclang.state.testkit.TxModel tx, String method) {
        var out = new LinkedHashMap<String, org.julclang.state.testkit.TxModel>();
        var made = madeClaims(tx);
        for (int i = 0; i < made.size(); i++) {
            DepositClaim c = made.get(i);
            var x = otherInput(tx, c.by());
            if (x != null && tx.stateOutput >= 0 && tx.stateOutput != c.output().intValue()) {
                var cs = new ArrayList<>(tx.depositClaims);
                cs.remove(c);
                cs.add(new DepositClaim(BigInteger.valueOf(tx.stateOutput), c.by(), c.value(), c.memo()));
                cs.add(new DepositClaim(c.output(), x, c.value(), c.memo()));
                out.put("deposit " + i + "'s claim on another output, another depositor's identical claim on its own", withDepositClaims(tx, cs));
            }
            var cs = new ArrayList<>(tx.depositClaims);
            cs.set(cs.indexOf(c), new DepositClaim(c.output(), c.by(), c.value(), org.julclang.core.PlutusData.constr(7)));
            out.put("deposit " + i + "'s claim with another memo", withDepositClaims(tx, cs));
        }
        boolean receivesAny = interp.methods().keySet().stream().anyMatch(interp::receives);
        if (receivesAny && method != null && !interp.receives(method) && tx.kind == org.julclang.state.testkit.TxModel.Kind.ACTION
                && tx.stateOutput >= 0 && !tx.inputs.isEmpty()) {
            var x = tx.inputs.get(0).outRef();
            var cs = tx.depositClaims == null ? new ArrayList<DepositClaim>() : new ArrayList<>(tx.depositClaims);
            cs.add(new DepositClaim(BigInteger.valueOf(tx.stateOutput), x, Assets.lovelace(BigInteger.valueOf(1_000_000)),
                    org.julclang.core.PlutusData.constr(0)));
            out.put("a deposit claimed on the output of a call that receives none", withDepositClaims(tx, cs));
        }
        return out;
    }

    /** #245 C81 (effects.deposits_made's mine): for each deposit the call makes, another depositor's claim beside it. */
    private Map<String, org.julclang.state.testkit.TxModel> depositVariants(org.julclang.state.testkit.TxModel tx) {
        var out = new LinkedHashMap<String, org.julclang.state.testkit.TxModel>();
        var made = madeClaims(tx);
        for (int i = 0; i < made.size(); i++) {
            DepositClaim c = made.get(i);
            var x = otherInput(tx, c.by());
            if (x == null) continue;
            var cs = new ArrayList<>(tx.depositClaims);
            cs.add(new DepositClaim(c.output(), x, Assets.lovelace(BigInteger.valueOf(1_000_000)), c.memo()));
            out.put("another depositor's claim beside deposit " + i + "'s", withDepositClaims(tx, cs));
        }
        return out;
    }

    /** {@code d} with its first Map of 28-byte keys and integer values made non-canonical, by how (none: no such map). */
    static Map<String, org.julclang.core.PlutusData> nonCanonicalMaps(org.julclang.core.PlutusData d) {
        var out = new LinkedHashMap<String, org.julclang.core.PlutusData>();
        for (String how : List.of("a repeated key", "two keys swapped", "a 29-byte key last", "a 27-byte key first")) {
            var state = new int[1];   // 0: no map yet, 1: tampered, 2: the first map cannot be tampered this way
            var t = tamperFirstMap(d, how, state);
            if (state[0] == 1) out.put(how, t);
        }
        return out;
    }

    private static org.julclang.core.PlutusData tamperFirstMap(org.julclang.core.PlutusData d, String how, int[] state) {
        if (state[0] != 0) return d;
        return switch (d) {
            case org.julclang.core.PlutusData.MapData m when !m.entries().isEmpty() && m.entries().stream().allMatch(e ->
                    e.key() instanceof org.julclang.core.PlutusData.BytesData k && k.value().length == 28
                            && e.value() instanceof org.julclang.core.PlutusData.IntData) -> {
                var es = new ArrayList<>(m.entries());
                switch (how) {
                    case "a repeated key" -> es.add(1, es.get(0));
                    case "two keys swapped" -> {
                        if (es.size() < 2) {
                            state[0] = 2;
                            yield d;
                        }
                        var first = es.get(0);
                        es.set(0, es.get(1));
                        es.set(1, first);
                    }
                    // Still strictly ascending (shorter first): only the first key's own length check refuses it.
                    case "a 27-byte key first" -> es.set(0, new org.julclang.core.PlutusData.Pair(
                            new org.julclang.core.PlutusData.BytesData(StateHarness.fill(27, 0x2A)), es.get(0).value()));
                    default -> es.add(new org.julclang.core.PlutusData.Pair(new org.julclang.core.PlutusData.BytesData(StateHarness.fill(29, 0x2A)),
                            es.get(0).value()));
                }
                state[0] = 1;
                yield new org.julclang.core.PlutusData.MapData(es);
            }
            case org.julclang.core.PlutusData.ConstrData c -> {
                var fs = new ArrayList<org.julclang.core.PlutusData>();
                for (var f : c.fields()) fs.add(tamperFirstMap(f, how, state));
                yield new org.julclang.core.PlutusData.ConstrData(c.tag(), fs);
            }
            case org.julclang.core.PlutusData.ListData l -> {
                var xs = new ArrayList<org.julclang.core.PlutusData>();
                for (var x : l.items()) xs.add(tamperFirstMap(x, how, state));
                yield new org.julclang.core.PlutusData.ListData(xs);
            }
            default -> d;
        };
    }

    /**
     * ADR-0026 M2: attacks on what an accepted transaction's effects need (the asset path's support checks, the M2
     * mutation run's support-module mutants): each must be refused.
     */
    private Map<String, org.julclang.state.testkit.TxModel> effectAttacks(org.julclang.state.testkit.TxModel tx) {
        var out = new LinkedHashMap<String, org.julclang.state.testkit.TxModel>();
        byte[] p = harness.policy();
        var wallet = new org.julclang.ledger.Address(new org.julclang.ledger.Credential.PubKeyCredential(
                new org.julclang.ledger.PubKeyHash(StateHarness.fill(28, 0xE7))), java.util.Optional.empty());
        java.util.function.IntFunction<org.julclang.ledger.TxOutRef> ref = i -> new org.julclang.ledger.TxOutRef(
                new org.julclang.ledger.TxId(StateHarness.fill(32, 0xE0 + i)), BigInteger.ZERO);
        // Deposits made with no output registry at all (effects.deposits_made: none to verify them), or with one claim more.
        if (tx.depositClaims != null && !tx.depositClaims.isEmpty()) {
            var t = tx.copy();
            t.depositClaims = null;
            if (t.outputClaims != null && t.outputClaims.isEmpty()) t.outputClaims = null;
            if (t.outputClaims == null) out.put("deposits with no output registry", t);
            var extra = tx.copy();
            extra.depositClaims = new ArrayList<>(tx.depositClaims);
            extra.depositClaims.add(tx.depositClaims.get(0));
            out.put("a deposit claimed twice", extra);
            // A memo's Map<Key|Hash, Int> made non-canonical (map.keys_ok, SortedMaps.before): a key repeated, two keys swapped,
            // a 29-byte key after a 28-byte one (canonical order: shorter first), a 27-byte first key (in order: only the first
            // key's own check, map.keys_ok's key_ok(k), refuses it); the action reads the memo, and refuses it. The
            // output verifier's redeemer is written as data here: StateHarness.data's canonical CBOR would sort and merge keys.
            try {
                var claimsData = StateHarness.class.getDeclaredMethod("outputClaimsData", org.julclang.state.testkit.TxModel.class);
                claimsData.setAccessible(true);
                var ovHash = StateHarness.class.getDeclaredField("outputVerifierHash");
                ovHash.setAccessible(true);
                var honest = (org.julclang.core.PlutusData.ConstrData) claimsData.invoke(null, tx);
                var ov = new org.julclang.ledger.Credential.ScriptCredential(new org.julclang.ledger.ScriptHash((byte[]) ovHash.get(harness)));
                var claims = ((org.julclang.core.PlutusData.ListData) honest.fields().get(1)).items();
                for (int c = 0; c < claims.size(); c++) {
                    var claim = (org.julclang.core.PlutusData.ConstrData) claims.get(c);   // DepositClaim(output, by, value, memo)
                    for (var bad : nonCanonicalMaps(claim.fields().get(3)).entrySet()) {
                        var cs = new ArrayList<>(claims);
                        var fs = new ArrayList<>(claim.fields());
                        fs.set(3, bad.getValue());
                        cs.set(c, new org.julclang.core.PlutusData.ConstrData(claim.tag(), fs));
                        var m = tx.copy();
                        m.depositClaims = null;
                        m.outputClaims = null;
                        m.withdrawals.put(ov, new org.julclang.core.PlutusData.ConstrData(0, List.of(honest.fields().get(0),
                                new org.julclang.core.PlutusData.ListData(cs))));
                        out.put("deposit memo " + c + " whose map has " + bad.getKey(), m);
                    }
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        for (int i : tx.sendOutputs) {
            var o = tx.outputs.get(i);
            // A send output carrying a reference script (effects.send_matches).
            var t = tx.copy();
            t.outputs.set(i, new org.julclang.ledger.TxOut(o.address(), o.value(), o.datum(),
                    java.util.Optional.of(new org.julclang.ledger.ScriptHash(StateHarness.fill(28, 0xE5)))));
            out.put("a send output with a reference script", t);
            // A send to a script that one of the transaction's inputs sits at (effects.send_matches: fresh).
            if (o.address().credential() instanceof org.julclang.ledger.Credential.ScriptCredential) {
                var u = tx.copy();
                u.inputs.add(new org.julclang.ledger.TxInInfo(ref.apply(1), new org.julclang.ledger.TxOut(o.address(),
                        Assets.lovelace(BigInteger.valueOf(2_000_000)), new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty())));
                out.put("a send to a script an input of the transaction sits at", u);
            }
        }
        // A read whose reference input is at a wallet, or holds no instance token (reads.holds_instance).
        for (int i = 0; i < tx.referenceInputs.size(); i++) {
            var r = tx.referenceInputs.get(i);
            if (!(r.resolved().address().credential() instanceof org.julclang.ledger.Credential.ScriptCredential)) continue;
            var moved = tx.copy();
            moved.referenceInputs.set(i, new org.julclang.ledger.TxInInfo(r.outRef(), new org.julclang.ledger.TxOut(wallet,
                    r.resolved().value(), r.resolved().datum(), r.resolved().referenceScript())));
            out.put("a read state at a wallet", moved);
            var bare = tx.copy();
            bare.referenceInputs.set(i, new org.julclang.ledger.TxInInfo(r.outRef(), new org.julclang.ledger.TxOut(r.resolved().address(),
                    Assets.lovelace(Assets.lovelaceOf(r.resolved().value())), r.resolved().datum(), r.resolved().referenceScript())));
            out.put("a read state holding no instance token", bare);
        }
        // A script's approval (Approvals, its zero withdrawal's redeemer) naming another target, or none (auth.authorized).
        for (var w : tx.withdrawals.entrySet()) {
            if (!(w.getValue() instanceof org.julclang.core.PlutusData.ConstrData c) || c.tag() != 0 || c.fields().size() != 1
                    || !(c.fields().get(0) instanceof org.julclang.core.PlutusData.ListData l) || l.items().isEmpty()) continue;
            var other = new ArrayList<org.julclang.core.PlutusData>();
            for (var a : l.items()) {
                var x = (org.julclang.core.PlutusData.ConstrData) a;
                byte[] target = ((org.julclang.core.PlutusData.BytesData) x.fields().get(1)).value().clone();
                target[0] ^= 1;
                other.add(new org.julclang.core.PlutusData.ConstrData(0, List.of(x.fields().get(0), new org.julclang.core.PlutusData.BytesData(target), x.fields().get(2))));
            }
            var t = tx.copy();
            var otherData = new org.julclang.core.PlutusData.ConstrData(0, List.of(new org.julclang.core.PlutusData.ListData(other)));
            own.encoded(otherData, approvalPaths(otherData));   // #245 r4 C117: the same reference, at this governor's withdrawal
            t.withdrawals.put(w.getKey(), otherData);
            out.put("an approval of another target", t);
            var u = tx.copy();
            u.withdrawals.put(w.getKey(), new org.julclang.core.PlutusData.ConstrData(0, List.of(new org.julclang.core.PlutusData.ListData(List.of()))));
            out.put("an approval naming no call", u);
        }
        // #245 r4 C114 (Codex's Coins.forge case): an action's mint of user tokens removed with its MINT redeemer, the
        // tokens supplied by another input instead (its lovelace returned as change), the continuing output kept: no mint by
        // the own input, so the declared mint must be empty (effects.mint_matches' `list.is_empty(declared)`), and it is not.
        if (tx.kind == org.julclang.state.testkit.TxModel.Kind.ACTION && assets && tx.mintRedeemer != null && !Assets.isEmpty(tx.mint)) {
            var minted = Assets.read(tx.mint);
            boolean onlyOwnPositive = minted.keySet().stream().allMatch(k -> k.equals(HEX.formatHex(p)))
                    && minted.values().stream().flatMap(m -> m.values().stream()).allMatch(q -> q.signum() > 0);
            if (onlyOwnPositive) {
                var t = tx.copy();
                var two = Assets.lovelace(BigInteger.valueOf(2_000_000));
                t.inputs.add(new org.julclang.ledger.TxInInfo(ref.apply(3), new org.julclang.ledger.TxOut(wallet, Assets.add(two, tx.mint),
                        new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty())));
                t.outputs.add(new org.julclang.ledger.TxOut(wallet, two, new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty()));
                t.mint = Value.zero();
                t.mintRedeemer = null;
                out.put("a mint removed, its tokens supplied by another input", t);
                MINT_SUPPLIED.add(name);
            }
        }
        // A destroy that also burns a user token of the policy, held by the caller (the burn arm's only-burns check). An
        // asset-aware contract's policy mints user tokens; a plain one's mints instance tokens only (no such token exists).
        if (tx.kind == org.julclang.state.testkit.TxModel.Kind.DESTROY && assets) {
            byte[] name = "j".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var t = tx.copy();
            t.mint = Assets.add(t.mint, Assets.of(p, name, BigInteger.ONE.negate()));
            t.inputs.add(new org.julclang.ledger.TxInInfo(ref.apply(2), new org.julclang.ledger.TxOut(wallet,
                    Assets.add(Assets.lovelace(BigInteger.valueOf(2_000_000)), Assets.of(p, name, BigInteger.ONE)),
                    new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty())));
            out.put("a destroy that also burns a user token", t);
        }
        return out;
    }

    /** #245 r4 C114: the contracts on which the mint-removed attack was made (reported; Coins must be among them). */
    static final java.util.Set<String> MINT_SUPPLIED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** A token name of the policy that is not an instance's (29 bytes, as an owned object's). */
    static final byte[] OTHER_KIND = StateHarness.fill(29, 0x4F);

    /** {@code tx} with the instance token replaced by {@link #OTHER_KIND} wherever it is: inputs, outputs and the mint. */
    /**
     * ADR-0026 D10 (#226 F21, ledger-rule conjuncts): transactions a ledger never admits, each deciding one instance-token
     * rule at its boundary; both validators refuse them. In the inputs, outputs or mint of {@code tx}: the instance token
     * renamed to 30 bytes (is_instance_token), its quantity 2 in the state input (id_of), the create minting 2
     * (mints_exactly_one), the destroy burning 2 (only_burns), a second continuing output holding it (unique_output_with).
     */
    private Map<String, org.julclang.state.testkit.TxModel> ledgerImpossible(org.julclang.state.testkit.TxModel tx) {
        var out = new LinkedHashMap<String, org.julclang.state.testkit.TxModel>();
        byte[] p = harness.policy(), id = tx.token != null ? tx.token : harness.instanceId();
        if (id == null || id.length != 32) return out;
        byte[] thirty = Arrays.copyOf(id, 30);
        java.util.function.BiFunction<org.julclang.state.testkit.TxModel, java.util.function.UnaryOperator<org.julclang.ledger.Value>,
                org.julclang.state.testkit.TxModel> everywhere = (t0, f) -> {
            var t = t0.copy();
            for (int i = 0; i < t.inputs.size(); i++) {
                var in = t.inputs.get(i);
                var o = in.resolved();
                t.inputs.set(i, new org.julclang.ledger.TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(), f.apply(o.value()), o.datum(), o.referenceScript())));
            }
            for (int i = 0; i < t.outputs.size(); i++) {
                var o = t.outputs.get(i);
                t.outputs.set(i, new org.julclang.ledger.TxOut(o.address(), f.apply(o.value()), o.datum(), o.referenceScript()));
            }
            t.mint = f.apply(t.mint);
            return t;
        };
        out.put("the instance token renamed to 30 bytes", everywhere.apply(tx, v -> {
            BigInteger q = Assets.quantity(v, p, id);
            return q.signum() == 0 ? v : Assets.add(Assets.subtract(v, Assets.of(p, id, q)), Assets.of(p, thirty, q));
        }));
        if (tx.kind == org.julclang.state.testkit.TxModel.Kind.CREATE) {
            var t = tx.copy();
            t.mint = Assets.add(t.mint, Assets.of(p, id, BigInteger.ONE));
            out.put("the create minting 2 of the instance token", t);
            // A second output at the state address holding the token too (the mint of 2 pays both).
            for (int i = 0; i < tx.outputs.size(); i++) {
                var o = tx.outputs.get(i);
                if (Assets.quantity(o.value(), p, id).signum() > 0) {
                    var u = t.copy();
                    u.outputs.add(o);
                    out.put("two outputs holding the instance token", u);
                    break;
                }
            }
        } else if (!tx.inputs.isEmpty()) {
            var t = tx.copy();
            for (int i = 0; i < t.inputs.size(); i++) {
                var in = t.inputs.get(i);
                var o = in.resolved();
                if (Assets.quantity(o.value(), p, id).signum() > 0) {
                    t.inputs.set(i, new org.julclang.ledger.TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(),
                            Assets.add(o.value(), Assets.of(p, id, BigInteger.ONE)), o.datum(), o.referenceScript())));
                }
            }
            out.put("the state input holding 2 of the instance token", t);
            if (tx.kind == org.julclang.state.testkit.TxModel.Kind.DESTROY) {
                var u = t.copy();
                u.mint = Assets.add(u.mint, Assets.of(p, id, BigInteger.ONE.negate()));
                out.put("the destroy burning 2 of the instance token", u);
            } else {
                for (int i = 0; i < tx.outputs.size(); i++) {
                    var o = tx.outputs.get(i);
                    if (Assets.quantity(o.value(), p, id).signum() > 0) {
                        var u = tx.copy();
                        u.outputs.add(o);
                        out.put("two continuing outputs holding the instance token", u);
                        break;
                    }
                }
            }
        }
        return out;
    }

    private org.julclang.state.testkit.TxModel otherKind(org.julclang.state.testkit.TxModel tx) {
        byte[] p = harness.policy(), id = tx.token != null ? tx.token : harness.instanceId();
        java.util.function.UnaryOperator<org.julclang.ledger.Value> swap = v -> {
            BigInteger q = Assets.quantity(v, p, id);
            return q.signum() == 0 ? v : Assets.add(Assets.subtract(v, Assets.of(p, id, q)), Assets.of(p, OTHER_KIND, q));
        };
        var t = tx.copy();
        for (int i = 0; i < t.inputs.size(); i++) {
            var in = t.inputs.get(i);
            var o = in.resolved();
            t.inputs.set(i, new org.julclang.ledger.TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(), swap.apply(o.value()), o.datum(), o.referenceScript())));
        }
        for (int i = 0; i < t.outputs.size(); i++) {
            var o = t.outputs.get(i);
            t.outputs.set(i, new org.julclang.ledger.TxOut(o.address(), swap.apply(o.value()), o.datum(), o.referenceScript()));
        }
        t.mint = swap.apply(t.mint);
        return t;
    }

    /**
     * A change made to the next validator transactions before they are evaluated (null: none): what an attacker may do
     * to an honest transaction that the interpreters' form cannot express, such as an unbounded validity end (FiveWayFuzzTest).
     */
    java.util.function.Consumer<org.julclang.state.testkit.TxModel> txTweak;

    /** The class of the last refusal {@link #check} saw (semantics §2.5), or null when it was accepted. */
    String lastRefusal;

    /**
     * A call that breaks one of the method's modifiers ({@code only f}: signed by a stranger who is the caller;
     * {@code after f}/{@code before f}: a window on the wrong side of, or straddling, the bound), on all five legs
     * (ADR-0018 D10, semantics §2.6; M1c review S2/F2, M1 integration review F1): both interpreters refuse it with the
     * modifier's class, the JVM method and the transition program compute the transition (they leave the modifiers to
     * the validator) and agree with the interpreter's transition, and the validator refuses it.
     */
    void modifierRefused(String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String what = name + "." + method + " " + args + " " + (t == null ? "" : t) + " signed by " + HEX.formatHex(signer).substring(0, 4);
        assertTrue(interpreted(method, state, args, itx(t, signer)).startsWith("ok:"),
                "the transition accepts it (stated): " + what);
        assertEquals("refused", check(method, state, args, t, signer), what);
        assertTrue(lastRefusal.startsWith("modifier:"), "refused by the modifier: " + what + " " + lastRefusal);
        modifierRefusals++;
    }

    /**
     * M2b (semantics §2.7): a call whose next state breaks an invariant or a quorum's shape, on all five legs: both
     * interpreters refuse it with {@code cls} ({@code invariant:<name>}, {@code invariant:quorum <keys> <threshold>}), the
     * JVM method and the transition program compute it (the validator checks the outputs), and the validator refuses it.
     */
    void invariantRefused(String cls, String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String what = name + "." + method + " " + args;
        assertTrue(interpreted(method, state, args, itx(t, signer)).startsWith("ok:"), "the transition accepts it (stated): " + what);
        assertEquals("refused", check(method, state, args, t, signer), what);
        assertEquals(cls, lastRefusal, what);
        invariantRefusals++;
    }

    int invariantRefusals;

    /**
     * M3b (semantics §2.9): a keyed call refused by a rule of its list, on all five legs: both interpreters refuse it with
     * {@code cls} ({@code keyed:anchor}, {@code keyed:window}, {@code keyed:cooldown}, {@code keyed:length},
     * {@code keyed:signed}, {@code keyed:order}, {@code keyed:fixed}), the JVM method and the transition program compute the
     * transition (the validator checks the list), and the validator refuses the transaction built from it.
     */
    void keyedRefused(String cls, String method, Rec state, List<Object> args, Tx t, byte[] signer) throws Exception {
        String what = name + "." + method + " " + args + " " + (t == null ? "" : t);
        assertTrue(interpreted(method, state, args, keyedTi(method, itx(t, signer))).startsWith("ok:"), "the transition accepts it (stated): " + what);
        assertEquals("refused", check(method, state, args, t, signer), what);
        assertEquals(cls, lastRefusal, what);
        keyedRefusals++;
    }

    int keyedRefusals;

    /** The interpreter's next state of a successful transition (to chain calls; modifiers are not checked). */
    Rec next(String method, Rec state, List<Object> args, Tx t) {
        return (Rec) interp.transition(method, state, args, t).value();
    }

    static PlutusData unit() {
        return ConstrPlutusData.of(0);
    }
}
