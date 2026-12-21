package org.julclang.state.toolchain.wasm;

import org.julclang.state.toolchain.Toolchain;
import org.julclang.tools.service.ServiceResult;
import org.julclang.wasm.ApiRegistry;
import org.julclang.wasm.EngineInfo;
import org.julclang.wasm.JsApi;
import org.julclang.wasm.VmApi;

import java.util.List;
import java.util.Map;

/**
 * JOUST's toolchain engine (ADR-0015 D1): a GraalVM Web Image embedding {@code julc-wasm} (JuLC ADR-064). It installs
 * {@code globalThis.joust} with JuLC's VM operations ({@code vm.*}, {@code debug.*}) and {@code joust.build}, which
 * compiles {@code .java} and {@code .jsc} contracts exactly as the Gradle build does ({@link Toolchain}).
 */
public final class JoustToolchainWasm {

    /** The engine's version; the CLI checks it against its own. */
    static final String VERSION = EngineVersions.JOUST;

    /** The JuLC version the engine embeds (review r3 F9: recorded with each deployment; F13: stamped at build time). */
    static final String JULC_VERSION = EngineVersions.JULC;

    private JoustToolchainWasm() {
    }

    /** Sources by file name ({@code .java}, {@code .jsc}), and JOUST's processor options. */
    /**
     * {@code javaLibraries}: the on-chain sources of the Java libraries {@code .jsc} files may import with {@code java:}
     * (ADR-0018 D9, M4b), by path; may be absent.
     */
    public record BuildRequest(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibraries,
                               Map<String, String> packages) {}

    /** {@code code}: a {@code .jsc} 2 diagnostic's stable code (ADR-0018 D12), else null. */
    public record Diagnostic(String severity, String message, String file, long line, long col, String source, String code) {}

    public record Contract(String name, String packageName, String validatorName, String validatorSource,
                           String scriptCborHex, String scriptHash, int scriptSizeBytes, String descriptionJson,
                           String transitionsSource, Map<String, String> transitions, String manifestJson) {}

    public record Param(String name, String type) {}

    /** A plain JuLC validator of the project (a governor, ...): see {@link Toolchain.Validator}. */
    public record Validator(String name, String packageName, String purpose, String scriptCborHex, String scriptHash,
                            int scriptSizeBytes, List<Param> params) {}

    /** The Java a {@code .jsc} file lowered to, its source map, ABI manifest and checked IR (ADR-0018 D12, D15). */
    public record Generated(String jscFile, String javaFile, String java, String sourceMap, String abi, String ir, List<Library> libraries) {}

    /**
     * A library a lowering used (ADR-0018 D9, J12): {@code kind} jsc or java; {@code name} its module id
     * ({@code pkg:@acme/fees/fees.jsc} from an npm package) or {@code java:<class>}; its sources' SHA-256; whether
     * joust.lock pins it ({@code external}).
     */
    public record Library(String kind, String name, String sha256, boolean external) {}

    /** {@code joust}, {@code julc}: the versions that built it (review r3 F9). */
    public record BuildResult(boolean ok, List<Contract> contracts, List<Validator> validators, List<Diagnostic> diagnostics,
                              List<Generated> generated, String joust, String julc, List<Library> libraries) {}

    /** A transition program (script CBOR hex) and its Data arguments (CBOR hex). */
    public record RunRequest(String program, List<String> args) {}

    /** Its result Data (CBOR hex), or the refusal: the program failed, with the contract's message in the traces. */
    public record RunResult(boolean ok, String result, String error, List<String> traces, long cpu, long mem) {}

    /**
     * ADR-0021 D2: one {@code .jsc} file to analyse: its bare file name (as the build passes it) and its text; and, for a
     * file of a project (the integration with ADR-0018 M2c and M4), its module {@code id} and the project's other
     * {@code .jsc} files by id ({@code pkg:<package>/<path>} for a package's library), which its imports resolve to as in
     * the build. Without {@code files}: the file on its own.
     */
    public record AnalyzeRequest(String file, String source, String id, Map<String, String> files, Boolean index, String javaLibraries) {}

    /** ADR-0021 r8 (M5c): {@code java:} library on-chain sources by path, to describe (javac attribution and certification). */
    public record JavaLibrariesRequest(Map<String, String> sources) {}

    /**
     * The document model's JSON ({@link org.julclang.state.dsl.v2.JscLang}), or, when the analysis itself failed (never a
     * front-end diagnostic: those are in the model), {@code ok} false and the failure's class and message.
     */
    public record AnalyzeResult(boolean ok, String model, String error) {}

    /** ADR-0021 M5b: {@code lang.std} takes nothing; {@code lang.lower} the file as {@code lang.analyze} does. */
    public record StdRequest() {}

    public record LowerRequest(String file, String source, String id, Map<String, String> files) {}

    /** ADR-0021 r9 §15 (M5d): the text to format; #120 C3: as the module {@code id} of the project's {@code files}. */
    public record FormatRequest(String source, String id, Map<String, String> files) {}

    /** The catalogue's or the lowering's JSON, or {@code ok} false and the failure (never a front-end diagnostic). */
    public record JsonResult(boolean ok, String json, String error) {}

    /** {@code lang.info} takes nothing. */
    public record LangInfoRequest() {}

    /** The {@code lang} protocol, the model version, JOUST's version and the features, as JSON (ADR-0021 D3). */
    public record LangInfo(String info) {}

    public static void main(String[] args) {
        var api = new ApiRegistry();
        register(api);
        JsApi.install(api, new EngineInfo("joustToolchain", "joust-toolchain", VERSION, List.of("vm", "debug", "joust", "lang")));
    }

    /** The engine's entries (the Node-only Aiken engine, JoustToolchainAikenWasm, registers them too, then its own). */
    static void register(ApiRegistry api) {
        new VmApi().register(api);
        api.add("joust.build", BuildRequest.class, JoustToolchainWasm::build);
        api.add("joust.run", RunRequest.class, JoustToolchainWasm::run);
        // ADR-0021 (M5a): the language core's entries. The ADR's "joust.lang.*" are the engine's lang group, since an
        // engine operation is named group.operation (julc-wasm's ApiRegistry): lang.info and lang.analyze.
        api.add("lang.info", LangInfoRequest.class, JoustToolchainWasm::langInfo);
        api.add("lang.analyze", AnalyzeRequest.class, JoustToolchainWasm::analyze);
        // M5b: the catalogue hover and completion read, and the lowering the generated-Java view shows (on request only).
        api.add("lang.std", StdRequest.class, JoustToolchainWasm::std);
        api.add("lang.lower", LowerRequest.class, JoustToolchainWasm::lower);
        // M5c (ADR-0021 r8): the full model with the index, from the last diagnostics-only analysis of the same inputs.
        api.add("lang.index", AnalyzeRequest.class, JoustToolchainWasm::index);
        // The java: libraries' descriptions (JavaLibrariesJson), which the server caches by the SHA-256 of the sources.
        api.add("lang.javaLibraries", JavaLibrariesRequest.class, JoustToolchainWasm::javaLibraries);
        // M5d (ADR-0021 r9 §15): the formatter (JscLang.formatJson: the text, or the first error and no text).
        api.add("lang.format", FormatRequest.class, JoustToolchainWasm::format);
    }

    static ServiceResult<JsonResult> std(StdRequest request) {
        try {
            return ServiceResult.ok(new JsonResult(true, org.julclang.state.dsl.v2.JscLang.stdJson(), null));
        } catch (Throwable t) {
            return ServiceResult.ok(new JsonResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    static ServiceResult<JsonResult> lower(LowerRequest request) {
        try {
            String file = request.file() == null ? "File.jsc" : request.file();
            return ServiceResult.ok(new JsonResult(true, org.julclang.state.dsl.v2.JscLang.lowerJson(request.source(), file, request.id(),
                    request.files()), null));
        } catch (Throwable t) {
            return ServiceResult.ok(new JsonResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    static ServiceResult<JsonResult> format(FormatRequest request) {
        try {
            return ServiceResult.ok(new JsonResult(true, org.julclang.state.dsl.v2.JscLang.formatJson(request.source(), request.id(), request.files()), null));
        } catch (Throwable t) {
            return ServiceResult.ok(new JsonResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    static ServiceResult<LangInfo> langInfo(LangInfoRequest request) {
        return ServiceResult.ok(new LangInfo(org.julclang.state.dsl.v2.JscLang.infoJson(VERSION)));
    }

    /**
     * ADR-0021 D2: every lang entry catches any Throwable and returns it as one internal-error result, so a Java failure
     * never reaches the protocol layer as an unexplained TypeError (F7).
     */
    static ServiceResult<AnalyzeResult> analyze(AnalyzeRequest request) {
        try {
            String file = request.file() == null ? "File.jsc" : request.file();
            // ADR-0021 r8 (M5c): index false gives the diagnostics model alone (lang.info's "index"); lang.index the full one.
            String model = Boolean.FALSE.equals(request.index())
                    ? org.julclang.state.dsl.v2.JscLang.diagnosticsJson(request.source(), file, request.id(), request.files(), request.javaLibraries())
                    : request.files() == null && request.javaLibraries() == null ? org.julclang.state.dsl.v2.JscLang.analyzeJson(request.source(), file)
                    : org.julclang.state.dsl.v2.JscLang.analyzeJson(request.source(), file, request.id(), request.files(), request.javaLibraries());
            return ServiceResult.ok(new AnalyzeResult(true, model, null));
        } catch (Throwable t) {
            return ServiceResult.ok(new AnalyzeResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    static ServiceResult<JsonResult> javaLibraries(JavaLibrariesRequest request) {
        try {
            var sources = request.sources() == null ? Map.<String, String>of() : request.sources();
            var described = sources.isEmpty() ? Map.<String, org.julclang.state.dsl.v2.JavaLibraries.Library>of()
                    : org.julclang.state.toolchain.JavaLibraryCertifier.certify(sources);
            return ServiceResult.ok(new JsonResult(true, org.julclang.state.dsl.v2.JavaLibrariesJson.write(described), null));
        } catch (Throwable t) {
            return ServiceResult.ok(new JsonResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    static ServiceResult<AnalyzeResult> index(AnalyzeRequest request) {
        try {
            String file = request.file() == null ? "File.jsc" : request.file();
            return ServiceResult.ok(new AnalyzeResult(true, org.julclang.state.dsl.v2.JscLang.indexJson(request.source(), file, request.id(),
                    request.files(), request.javaLibraries()), null));
        } catch (Throwable t) {
            return ServiceResult.ok(new AnalyzeResult(false, null, t.getClass().getName() + ": " + t.getMessage()));
        }
    }

    private static final org.julclang.vm.JulcVm VM = org.julclang.vm.JulcVm.create();

    /** Runs a transition program (ADR-0015 D3) at the ledger's semantics (Plutus V3, PV11) and the ledger's per-tx budget. */
    static ServiceResult<RunResult> run(RunRequest request) {
        var hex = java.util.HexFormat.of();
        var program = org.julclang.clientlib.JulcScriptAdapter.toProgram(request.program());
        var args = new java.util.ArrayList<org.julclang.core.PlutusData>();
        for (String a : request.args()) args.add(org.julclang.state.runtime.PlutusBytes.decode(hex.parseHex(a)));
        var r = VM.evaluateWithArgs(program, org.julclang.vm.LedgerEvaluationTarget.pv11(org.julclang.vm.PlutusLanguage.PLUTUS_V3),
                args, new org.julclang.vm.ExBudget(10_000_000_000L, 14_000_000L), org.julclang.vm.EvalOptions.DEFAULT);
        if (r instanceof org.julclang.vm.EvalResult.Success s) {
            var data = org.julclang.vm.TermExtractor.extractData(s.resultTerm());
            return ServiceResult.ok(new RunResult(true, hex.formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(data)), null,
                    s.traces(), s.consumed().cpuSteps(), s.consumed().memoryUnits()));
        }
        if (r instanceof org.julclang.vm.EvalResult.Failure f) {
            return ServiceResult.ok(new RunResult(false, null, f.error(), f.traces(), f.consumed().cpuSteps(), f.consumed().memoryUnits()));
        }
        var b = (org.julclang.vm.EvalResult.BudgetExhausted) r;
        return ServiceResult.ok(new RunResult(false, null, "budget exhausted", b.traces(), b.consumed().cpuSteps(), b.consumed().memoryUnits()));
    }

    static ServiceResult<BuildResult> build(BuildRequest request) {
        var r = Toolchain.build(request.files() == null ? Map.of() : request.files(),
                request.options() == null ? Map.of() : request.options(),
                request.javaLibraries() == null ? Map.of() : request.javaLibraries(),
                request.packages() == null ? Map.of() : request.packages());
        return ServiceResult.ok(result(r));
    }

    /** A toolchain result as the engine returns it. */
    static BuildResult result(Toolchain.Result r) {
        return new BuildResult(r.ok(),
                r.contracts().stream().map(c -> new Contract(c.name(), c.packageName(), c.validatorName(), c.validatorSource(),
                        c.scriptCborHex(), c.scriptHash(), c.scriptSizeBytes(), c.descriptionJson(), c.transitionsSource(),
                        c.transitions(), c.manifestJson())).toList(),
                r.validators().stream().map(v -> new Validator(v.name(), v.packageName(), v.purpose(), v.scriptCborHex(),
                        v.scriptHash(), v.scriptSizeBytes(), v.params().stream().map(p -> new Param(p.name(), p.type())).toList())).toList(),
                r.diagnostics().stream().map(d -> new Diagnostic(d.severity().name().toLowerCase(), d.message(), d.file(), d.line(),
                        d.col(), d.source(), d.code())).toList(),
                r.generated().stream().map(g -> new Generated(g.jscFile(), g.javaFile(), g.java(), g.sourceMapJson(), g.abiJson(), g.irJson(),
                        g.libraries().stream().map(u -> new Library(u.kind(), u.name(), u.sha256(), u.external())).toList())).toList(),
                VERSION, JULC_VERSION,
                // Review r2 (#82 C7): the Java libraries hand-written Java contracts import, which joust.lock pins too.
                r.libraries().stream().map(u -> new Library(u.kind(), u.name(), u.sha256(), u.external())).toList());
    }
}
