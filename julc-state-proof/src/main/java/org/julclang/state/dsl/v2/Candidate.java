package org.julclang.state.dsl.v2;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenVersion;
import org.julclang.state.aiken.BuildRecord;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Inspect the build candidate independently. This never produces a JuLC verdict. */
record Candidate(JsonNode description, Map<String,String> identity) {
    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    static Candidate read(Path root, String name, String pkg, boolean template) throws IOException {
        return read(root, name, pkg, template, List.of());
    }

    static Candidate read(Path root, String name, String pkg, boolean template, List<Ir.Library> libraries) throws IOException {
        String fq = pkg + "." + name;
        String validator = fq + "Validator";
        boolean npm = Files.isRegularFile(root.resolve("contracts.json"));
        Path desc = root.resolve(npm ? name + ".json" : "META-INF/joust/" + fq + ".json");
        String description = Files.readString(desc);
        var doc = ProofMain.JSON.readTree(description);
        var schema = doc.path("x-joust");
        require(doc.at("/preamble/title").asText().equals(fq)
                && doc.at("/preamble/plutusVersion").asText().equals("v3")
                && schema.path("package").asText().equals(pkg) && schema.path("contract").asText().equals(name)
                && schema.path("validator").asText().equals(name + "Validator"), "wrong contract or language");
        require(schema.has("params") == template, "description parameter mismatch");
        String cbor, hash;
        JsonNode record;
        if (npm) {
            cbor = Files.readString(root.resolve(name + ".plutus")).strip();
            var lock = ProofMain.JSON.readTree(root.resolve("joust.lock.json").toFile());
            require(lock.path("contracts").path(fq).isObject(), "contract missing from build lock");
            var contract = lock.path("contracts").path(fq);
            hash = contract.path("scriptHash").asText("");
            record = contract.path("onchain");
            int found = 0;
            for (var entry : ProofMain.JSON.readTree(root.resolve("contracts.json").toFile())) {
                if (ProofMain.JSON.readTree(entry.path("description").asText()).equals(doc)) {
                    require(cbor.equals(entry.path("script").asText()), "bundle script differs");
                    require(record.equals(entry.path("built").path("onchain")), "bundle backend differs from build lock");
                    found++;
                }
            }
            require(found == 1, "ambiguous or missing bundle entry");
        } else {
            Path script = root.resolve("META-INF/plutus/" + validator.replace('.', '/') + ".plutus.json");
            var meta = ProofMain.JSON.readTree(script.toFile());
            require(meta.path("validator").asText().equals(validator)
                    && meta.path("type").asText().equals("PlutusScriptV3")
                    && meta.path("purpose").asText().equals("multi"), "wrong validator, purpose or language");
            require(template == !meta.path("params").asText().isEmpty(), "parameter mismatch");
            cbor = meta.path("cborHex").asText();
            hash = meta.path("hash").asText();
            var provenance = root.resolve("META-INF/joust/onchain/" + fq + ".json");
            record = Files.exists(provenance) ? ProofMain.JSON.readTree(provenance.toFile())
                    : com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        }
        var bytes = HexFormat.of().parseHex(cbor);
        var identity = new TreeMap<String,String>();
        identity.put("validator", validator);
        identity.put("descriptionSha256", IrJson.sourceHash(ProofMain.JSON.writeValueAsString(doc)));
        identity.put("cborSha256", sha256(bytes));
        String computed = scriptHash(bytes);
        require(template ? hash.isEmpty() : computed.equals(hash), "script hash mismatch");
        // ADR-0026 D6. An Aiken hand-off uses the same script envelope as JuLC.
        // Check its separate build record, including the unapplied hash for templates.
        var onchain = schema.path("onchain");
        if (onchain.isMissingNode() && record.isMissingNode()) {
            identity.put("backend", "julc");
        } else {
            require("aiken".equals(onchain.path("backend").asText()) && "aiken".equals(record.path("backend").asText()),
                    "missing or inconsistent Aiken build record");
            require(computed.equals(onchain.path("scriptHash").asText()) && computed.equals(record.path("scriptHash").asText()),
                    "Aiken build record or description script hash mismatch");
            String version = record.at("/compiler/version").asText();
            require(version.equals(AikenVersion.parse("aiken " + version))
                    && AikenPins.COMPILER_VERSION.equals(AikenVersion.release(version)), "unexpected Aiken compiler version");
            String compilerHash = record.at("/compiler/sha256").asText();
            require(compilerHash.matches("[a-f0-9]{64}"), "invalid Aiken compiler hash");
            String trace = record.path("traceLevel").asText();
            require(Arrays.stream(AikenCompiler.TraceLevel.values()).anyMatch(l -> l.flag().equals(trace)), "invalid trace level");
            var imports = new TreeMap<String,BuildRecord.Library>();
            for (var lib : libraries) imports.put(lib.qualified(), new BuildRecord.Library(lib.fileName(), lib.sourceSha256()));
            var expected = new BuildRecord(version, compilerHash, AikenPins.STDLIB_VERSION, AikenPins.STDLIB_TREE_HASH,
                    AikenPins.joustVersion(), AikenResources.supportTreeHash(), trace, computed, imports);
            require(record.equals(ProofMain.JSON.readTree(expected.json())), "Aiken provenance differs from the pinned build");
            identity.put("backend", "aiken");
            identity.put("compiler", version);
            identity.put("buildRecordSha256", IrJson.sourceHash(ProofMain.JSON.writeValueAsString(record)));
        }
        identity.put(template ? "templateHash" : "scriptHash", computed);
        return new Candidate(doc, identity);
    }

    private static String sha256(byte[] input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Plutus V3 script ID hashes the language tag and singly wrapped bytes.
    static String scriptHash(byte[] bytes) {
        int start = payload(bytes, 0);
        payload(bytes, start);
        var digest = new Blake2bDigest(224);
        digest.update((byte)3);
        digest.update(bytes, start, bytes.length - start);
        byte[] result = new byte[28];
        digest.doFinal(result, 0);
        return HexFormat.of().formatHex(result);
    }

    private static int payload(byte[] bytes, int offset) {
        require(offset < bytes.length, "empty CBOR");
        int tag = bytes[offset++] & 255;
        require(tag >= 0x40 && tag <= 0x5a, "expected a definite CBOR byte string");
        int extra = tag < 0x58 ? 0 : 1 << (tag - 0x58);
        long size = extra == 0 ? tag - 0x40 : 0;
        require(offset + extra < bytes.length, "empty or truncated script");
        for (int i = 0; i < extra; i++) size = (size << 8) | (bytes[offset++] & 255);
        require(bytes.length - offset == size, "CBOR length mismatch");
        return offset;
    }

    void dispatch(Map<String,Object> result, String method, boolean mint) {
        String purpose = mint ? "mint" : "spend";
        String title = description.at("/x-joust/validator").asText() + "." + purpose;
        result.put("purpose", purpose);
        int entries = 0;
        for (var v : description.path("validators")) if (title.equals(v.path("title").asText())) entries++;
        require(entries == 1, "missing or ambiguous validator entry " + title);
        int routes = 0;
        var indices = new HashSet<Integer>();
        for (var entry : description.at(mint ? "/x-joust/creations" : "/x-joust/actions")) {
            var redeemer = entry.path("redeemer");
            if (purpose.equals(redeemer.path("purpose").asText()))
                require(redeemer.path("index").asInt(-1) >= 0 && indices.add(redeemer.path("index").asInt()),
                        "invalid or duplicate dispatch index");
            if (!entry.path("name").asText().equals(method)) continue;
            require(purpose.equals(redeemer.path("purpose").asText()) && redeemer.path("index").isInt()
                    && !redeemer.path("constructor").asText().isBlank(), "wrong redeemer");
            result.put("dispatch", redeemer);
            routes++;
        }
        require(routes == 1, "missing or ambiguous dispatch for " + method);
    }
}
