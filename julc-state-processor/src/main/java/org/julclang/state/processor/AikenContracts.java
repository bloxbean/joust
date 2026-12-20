package org.julclang.state.processor;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.aiken.ScriptHandOff;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The Aiken backend's per-contract steps, shared by both hosts (ADR-0026 D6): the annotation processor's last-round build
 * ({@link AikenBackend}) and the toolchain's two phases ({@code AikenToolchain}). The same code turns a marked contract
 * and its binding into the Aiken validator ({@link #prepare}), assembles the project ({@link #project}), and turns the
 * compiled blueprint into the script hand-off and the build record ({@link #attach}), so the two hosts' artefacts can
 * differ only through their inputs.
 * <p>
 * Never reachable from the toolchain's Web Image (Q5: no Aiken in the browser): {@link JoustGenerators} does not name this
 * class, and the image aborts if any of it becomes reachable.
 */
public final class AikenContracts {

    private AikenContracts() {
    }

    /**
     * A marked contract ready for the Aiken build: its generated sources (the holder, the client, the description), the
     * binding and the dsl's modules, and the Aiken validator generated from the State IR.
     *
     * @param holder   the binary name of the holder class (the hand-off file belongs to it)
     * @param libFiles the dsl-emitted modules ({@code lib/<module>/types.ak}, {@code transitions.ak}), checked against the
     *                 binding's hashes
     */
    public record Prepared(String packageName, String name, String holder, JoustGenerators.Generated generated,
                           AikenBindingReader.Binding binding, Map<String, byte[]> libFiles, AikenValidatorGenerator.Output validator) {
        public String fqcn() {
            return packageName.isEmpty() ? name : packageName + "." + name;
        }
    }

    /** The hand-off file and the build record of one contract, and the resource path each is written to. */
    public record Attached(ScriptHandOff handOff, BuildRecord record, String recordPath) {
        /** The resources to write ({@code META-INF/plutus/…plutus.json} and the build record), path to text. */
        public Map<String, String> resources() {
            var out = new TreeMap<String, String>();
            for (String p : handOff.resourcePaths()) out.put(p, handOff.json());
            out.put(recordPath, record.json());
            return out;
        }
    }

    /**
     * Reads {@code type} (a contract whose generated Java carries the Aiken marker) and prepares it: the holder, client and
     * description ({@link JoustGenerators#generateAiken}), then {@link #prepare}. Empty when the reader reported errors.
     * Refusals are {@link AikenException}s (JSC1400, JSC1402, JSC1405); an {@link IllegalStateException} is an internal
     * error.
     */
    public static Optional<Prepared> generate(ProcessingEnvironment env, TypeElement type, JoustGenerators.Options options,
                                              AikenBindingReader.Binding binding, Map<String, byte[]> libFiles) {
        var ir = new ContractReader(env).read(type);
        if (ir.isEmpty()) return Optional.empty();
        var g = JoustGenerators.generateAiken(ir.get(), type, env, options);
        return Optional.of(prepare(ir.get(), type, env.getElementUtils(), g, binding, libFiles, options.traces()));
    }

    /**
     * Classifies {@code ir} (JSC1400 for a feature or check with no Aiken twin), checks the binding against the State IR
     * and the contract's record components (the imported contracts' types too), and generates the Aiken validator with
     * the check list {@link ValidatorGenerator} records.
     */
    static Prepared prepare(ContractIR ir, TypeElement type, Elements elements, JoustGenerators.Generated g,
                            AikenBindingReader.Binding binding, Map<String, byte[]> libFiles, boolean traces) {
        // An unsupported feature is the user's diagnostic (JSC1400), before the binding is compared with the State IR.
        AikenValidatorGenerator.classify(ir);
        AikenBindingReader.verify(binding, ir);
        var foreign = new HashMap<String, TypeElement>();
        for (var f : binding.foreign()) {
            TypeElement fe = elements.getTypeElement(f.fqcn());
            if (fe != null && fe.getSimpleName().contentEquals(f.contract())) foreign.put(f.contract(), fe);
        }
        AikenBindingReader.verifyFields(binding, ir, java -> {
            String head = java.contains(".") ? java.substring(0, java.indexOf('.')) : java;
            return components(foreign.getOrDefault(head, type), java);
        });
        var out = AikenValidatorGenerator.generate(ir, binding, ValidatorGenerator.recorded(ir), traces);
        String holder = ir.packageName().isEmpty() ? ir.validatorName() : ir.packageName() + "." + ir.validatorName();
        return new Prepared(ir.packageName(), ir.name(), holder, g, binding, Map.copyOf(libFiles), out);
    }

    /**
     * The record components, in order, of the Java type {@code java} ({@code Pledges.Share}: a member of the contract
     * {@code type}, by simple names), or null when it is not a record of the contract.
     */
    static List<String> components(TypeElement type, String java) {
        String[] parts = java.split("\\.");
        if (parts.length < 2 || !parts[0].equals(type.getSimpleName().toString())) return null;
        Element cur = type;
        for (int i = 1; i < parts.length; i++) {
            Element next = null;
            for (Element e : cur.getEnclosedElements()) {
                if (e instanceof TypeElement te && te.getSimpleName().contentEquals(parts[i])) next = te;
            }
            if (next == null) return null;
            cur = next;
        }
        if (cur.getKind() != ElementKind.RECORD) return null;
        return Records.components((TypeElement) cur).stream().map(rc -> rc.getSimpleName().toString()).toList();
    }

    /** Parses a binding file's bytes, refusing (JSC1405) one that is not the binding {@code sha256} names. */
    public static AikenBindingReader.Binding binding(byte[] bytes, String sha256, String fqcn, String where) {
        String actual = AikenBindingReader.sha256(bytes);
        if (!actual.equals(sha256)) {
            throw new AikenException(AikenBackend.BINDING, "the binding file " + where + " (sha256 " + actual + ") is not the one the generated"
                    + " Java of " + fqcn + " was written with (" + sha256 + "): stale output of an earlier generateJsc; regenerate");
        }
        try {
            return AikenBindingReader.parse(bytes);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenBackend.BINDING, "the binding file " + where + ": " + e.getMessage());
        }
    }

    /**
     * Checks {@code bytes}, the dsl-emitted module at {@code path} ({@code lib/<module>/types.ak}), against the hash the
     * binding {@code b} records for it (JSC1405 when it differs).
     */
    public static void checkModule(AikenBindingReader.Binding b, String path, byte[] bytes, String where) {
        String want = b.files().get(path.substring(path.lastIndexOf('/') + 1));
        // Both hashes are required (the reader refuses a binding without them; review C4): never skip the comparison.
        if (want == null || !want.equals(AikenBindingReader.sha256(bytes))) {
            throw new AikenException(AikenBackend.BINDING, "the Aiken module " + where + " is not the one the binding of " + b.contract()
                    + " was written with: stale output; regenerate");
        }
    }

    /** One Aiken project for {@code contracts}: their dsl modules and validators, with the support library and stdlib. */
    public static AikenProject project(List<Prepared> contracts) {
        var builder = AikenProject.builder("joust/contracts");
        for (Prepared p : contracts) {
            builder.files(p.libFiles());
            builder.file(p.validator().path(), p.validator().source());
        }
        return builder.build();
    }

    /**
     * The hand-off file and the build record of {@code p} from the compiled project's {@code blueprint}, after the static
     * wire check (I1, JSC1404); {@code build} is the build's record (compiler, stdlib, support library, trace level),
     * whose script hash is replaced by the contract's.
     */
    public static Attached attach(Prepared p, Blueprint blueprint, BuildRecord build) {
        String name = p.validator().blueprintName();
        Blueprint.Validator v;
        try {
            v = blueprint.validator(name);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint has no validator " + name + " for " + p.fqcn() + ": " + e.getMessage(), e);
        }
        AikenWireCheck.check(blueprint, name, p.generated().descriptionJson(), p.binding(), p.validator().lifecycle(), p.validator().calls());
        var record = new BuildRecord(build.compilerVersion(), build.compilerSha256(), build.stdlibVersion(), build.stdlibTreeHash(),
                build.joustVersion(), build.supportTreeHash(), build.traceLevel(), v.hash());
        return new Attached(ScriptHandOff.of(p.holder(), v), record, BuildRecord.resourcePath(p.packageName(), p.name()));
    }
}
