package org.julclang.state.processor;

import org.julclang.state.processor.gen.ClientGenerator;
import org.julclang.state.processor.gen.DescriptionWriter;
import org.julclang.state.processor.gen.TransitionsGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import java.util.Optional;

/**
 * JOUST's code generation for one {@code @StateContract} type, as one entry point for every host: the annotation
 * processor (Gradle) and the toolchain (ADR-0015 D2: JuLC's embedded javac in Node). Both run exactly this, so their
 * outputs can only differ through their inputs (I1).
 */
public final class JoustGenerators {

    private JoustGenerators() {
    }

    /** What to generate. */
    public record Options(boolean traces, boolean javaClient, boolean transitions) {
        public static Options of(ProcessingEnvironment env) {
            return new Options(Boolean.parseBoolean(env.getOptions().getOrDefault("joust.traces", "false")),
                    !Boolean.parseBoolean(env.getOptions().getOrDefault("joust.jsMode", "false")),
                    Boolean.parseBoolean(env.getOptions().getOrDefault("joust.transitions", "false")));
        }
    }

    /** The generated sources of one contract. {@code clientSource} and {@code transitions} may be null. */
    public record Generated(String packageName, String contractName, String validatorName, String validatorSource,
                            String clientName, String clientSource, String descriptionJson,
                            TransitionsGenerator.Transitions transitions) {
        public String validatorFqcn() {
            return packageName + "." + validatorName;
        }
    }

    /**
     * Reads {@code type} and generates its JuLC sources; empty when the reader reported errors (through the
     * environment's messager). Descriptions are generated here; a host that cannot produce one reports the exception.
     * <p>
     * ADR-0026 D3a (r9; #242 C29): a contract annotated {@code @OnchainBinding} was lowered for the Aiken backend, and
     * JuLC never builds it: it is refused here (JSC1405, through the messager), whatever the host. So is a contract read
     * from a class file, whose source-retained mark cannot be read (#230 r5 D17).
     */
    public static Optional<Generated> generate(ProcessingEnvironment env, TypeElement type, Options options) {
        if (!OnchainBindings.fromSource(env, type)) {
            // #230 r5 D17: a contract read from a class file cannot show its source-retained mark.
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, OnchainBindings.binaryMessage(type), type);
            return Optional.empty();
        }
        if (refuseMarked(env, type)) return Optional.empty();
        return new ContractReader(env).read(type).map(ir -> generate(ir, type, env, options));
    }

    /**
     * Reports JSC1405 at {@code type} when it carries {@code @OnchainBinding} (well formed or not); returns whether it
     * did. A JuLC build never builds such a contract.
     */
    static boolean refuseMarked(ProcessingEnvironment env, TypeElement type) {
        OnchainBindings.Mark mark = OnchainBindings.read(type);
        if (!mark.present()) return false;
        env.getMessager().printMessage(Diagnostic.Kind.ERROR, "error[" + AikenBackend.BINDING + "]: " + type.getQualifiedName()
                + " is annotated @OnchainBinding: it was lowered for the Aiken backend (ADR-0026 D3a), and JuLC never builds it;"
                + " build it with the Aiken backend, or regenerate its Java with onchain = julc", type);
        return true;
    }

    static Generated generate(ContractIR ir, TypeElement type, ProcessingEnvironment env, Options options) {
        if (OnchainBindings.read(type).present() || !OnchainBindings.fromSource(env, type)) {
            throw new IllegalStateException(type.getQualifiedName() + " is annotated @OnchainBinding or not from source: JuLC never builds it");
        }
        return new Generated(ir.packageName(), ir.name(), ir.validatorName(),
                ValidatorGenerator.generate(ir, options.traces()),
                ir.clientName(), options.javaClient() ? ClientGenerator.generate(ir) : null,
                DescriptionWriter.generate(ir, type, env),
                options.transitions() ? TransitionsGenerator.generate(ir, type, env) : null);
    }

    /**
     * The generated sources of a contract built with the Aiken backend (ADR-0026 D3, D6): the validator class is the
     * holder ({@link ValidatorGenerator#holder}), the description carries {@code x-joust.onchain}, the rest is unchanged.
     * Pure text generation: the Aiken validator itself and its build are the processor's (never here: the toolchain's
     * Web Image includes this class).
     */
    static Generated generateAiken(ContractIR ir, TypeElement type, ProcessingEnvironment env, Options options) {
        return new Generated(ir.packageName(), ir.name(), ir.validatorName(),
                ValidatorGenerator.holder(ir),
                ir.clientName(), options.javaClient() ? ClientGenerator.generateAiken(ir) : null,
                DescriptionWriter.generate(ir, type, env, "aiken"),
                options.transitions() ? TransitionsGenerator.generate(ir, type, env) : null);
    }
}
