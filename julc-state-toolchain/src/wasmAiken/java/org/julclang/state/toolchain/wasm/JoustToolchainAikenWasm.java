package org.julclang.state.toolchain.wasm;

import org.julclang.state.toolchain.AikenEngine;
import org.julclang.state.toolchain.AikenToolchain;
import org.julclang.tools.service.ServiceResult;
import org.julclang.wasm.ApiRegistry;
import org.julclang.wasm.EngineInfo;
import org.julclang.wasm.JsApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * JOUST's Node-only toolchain engine for the Aiken backend (ADR-0026 D11 r24), shipped in the optional npm package
 * {@code @julclang/joust-aiken}: the base engine's entries ({@link JoustToolchainWasm#register}) and the Aiken backend's two
 * phases around a compiler the caller runs ({@link AikenEngine}):
 * <ul>
 *   <li>{@code joust.aikenPhaseOne}: phase one; the result, a single-use handle and the Aiken project's files (base64);</li>
 *   <li>{@code joust.aikenAttach}: phase two for a handle, from the caller's report of its compiler run (the project's
 *   files before and after, the blueprint, {@code aiken --version}'s output and exit code, the binary's SHA-256), given as
 *   its JSON text ({@link AttachRequest}'s members): the handle is read and spent before anything else of it is decoded
 *   (#254 C162);</li>
 *   <li>{@code joust.aikenDiscard}: forgets a handle whose compile failed.</li>
 * </ul>
 * No process runs in this image ({@code java.lang.ProcessBuilder} and the JVM runner are unreachable: the image does not
 * build otherwise); the npm build runs the compiler in Node. The base engine ({@code joust-toolchain}) stays Aiken-free.
 */
public final class JoustToolchainAikenWasm {

    private JoustToolchainAikenWasm() {
    }

    private static final AikenEngine ENGINE = new AikenEngine();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Phase one's request: as {@code joust.build}'s. */
    public record PhaseOneRequest(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibraries,
                                  Map<String, String> packages) {}

    /**
     * Phase one's result; {@code handle} null when nothing waits for a script (a refused build, or no {@code .jsc}
     * contract); {@code projectFiles} by path, each base64; {@code traceLevel} the {@code -t} value to build with.
     */
    public record PhaseOneResult(JoustToolchainWasm.BuildResult result, String handle, String traceLevel, Map<String, String> projectFiles) {}

    /** The caller's report of its compiler run, as JSON text (joust.aikenAttach's argument); every file and the blueprint base64. */
    public record AttachRequest(String handle, String where, Map<String, String> before, Map<String, String> after, String blueprint,
                                int versionExit, String versionOutput, String binary, String compilerSha256) {}

    /**
     * Phase two's result; {@code resources} the hand-off files and build records ({@code META-INF/…}, path to text), as the
     * processor writes them; {@code sources} each script's pin ({@code <pkg>/<Holder>Aiken.java}).
     */
    public record AttachResult(JoustToolchainWasm.BuildResult result, Map<String, String> resources, Map<String, String> sources) {}

    public record DiscardRequest(String handle) {}

    public record DiscardResult(boolean ok) {}

    public static void main(String[] args) {
        var api = new ApiRegistry();
        JoustToolchainWasm.register(api);
        api.add("joust.aikenPhaseOne", PhaseOneRequest.class, JoustToolchainAikenWasm::phaseOne);
        api.add("joust.aikenAttach", String.class, JoustToolchainAikenWasm::attach);
        api.add("joust.aikenDiscard", DiscardRequest.class, JoustToolchainAikenWasm::discard);
        JsApi.install(api, new EngineInfo("joustToolchainAiken", "joust-toolchain-aiken", JoustToolchainWasm.VERSION,
                List.of("vm", "debug", "joust", "lang")));
    }

    static ServiceResult<PhaseOneResult> phaseOne(PhaseOneRequest request) {
        AikenEngine.PhaseOne p = ENGINE.phaseOne(request.files() == null ? Map.of() : request.files(),
                request.options() == null ? Map.of() : request.options(),
                request.javaLibraries() == null ? Map.of() : request.javaLibraries(),
                request.packages() == null ? Map.of() : request.packages());
        var files = new TreeMap<String, String>();
        p.projectFiles().forEach((path, bytes) -> files.put(path, Base64.getEncoder().encodeToString(bytes)));
        return ServiceResult.ok(new PhaseOneResult(JoustToolchainWasm.result(p.result()), p.handle(), p.traceLevel(), files));
    }

    static ServiceResult<AttachResult> attach(String report) {
        // #254 C149, C162: the handle is read from the report's JSON and consumed before anything else of it is decoded
        // (its members' types, the base64): a report that does not decode is JSC1404, and its handle is spent. A report
        // with no readable handle names none, so there is nothing to spend.
        JsonNode node;
        try {
            node = MAPPER.readTree(report == null ? "" : report);
        } catch (Exception e) {
            node = null;
        }
        JsonNode h = node == null ? null : node.get("handle");
        String handle = h != null && h.isTextual() ? h.asText() : null;
        JsonNode body = node;
        AikenToolchain.Attached a = ENGINE.attach(handle, () -> run(body));
        return ServiceResult.ok(new AttachResult(JoustToolchainWasm.result(a.result()), a.resources(), a.sources()));
    }

    /** The compiler run a report describes; throws when it does not decode. */
    private static AikenEngine.Run run(JsonNode report) {
        AttachRequest request;
        try {
            request = MAPPER.treeToValue(report, AttachRequest.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("not an attach report: " + e.getMessage(), e);
        }
        if (request == null) throw new IllegalArgumentException("not an attach report");
        return new AikenEngine.Run(request.where(), decode(request.before()), decode(request.after()),
                request.blueprint() == null ? new byte[0] : Base64.getDecoder().decode(request.blueprint()),
                request.versionExit(), request.versionOutput(), request.binary() == null ? "aiken" : request.binary(), request.compilerSha256());
    }

    static ServiceResult<DiscardResult> discard(DiscardRequest request) {
        ENGINE.discard(request.handle());
        return ServiceResult.ok(new DiscardResult(true));
    }

    private static Map<String, byte[]> decode(Map<String, String> files) {
        var out = new TreeMap<String, byte[]>();
        if (files != null) files.forEach((p, b64) -> out.put(p, Base64.getDecoder().decode(b64)));
        return out;
    }
}
