package org.julclang.state.dsl.v2;

import com.fasterxml.jackson.databind.JsonNode;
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
        if (npm) {
            cbor = Files.readString(root.resolve(name + ".plutus")).strip();
            var lock = ProofMain.JSON.readTree(root.resolve("joust.lock.json").toFile());
            require(lock.path("contracts").path(fq).isObject(), "contract missing from build lock");
            hash = lock.path("contracts").path(fq).path("scriptHash").asText("");
            int found = 0;
            for (var entry : ProofMain.JSON.readTree(root.resolve("contracts.json").toFile())) {
                if (ProofMain.JSON.readTree(entry.path("description").asText()).equals(doc)) {
                    require(cbor.equals(entry.path("script").asText()), "bundle script differs");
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
        }
        var bytes = HexFormat.of().parseHex(cbor);
        var identity = new TreeMap<String,String>();
        identity.put("validator", validator);
        identity.put("descriptionSha256", IrJson.sourceHash(ProofMain.JSON.writeValueAsString(doc)));
        identity.put("cborSha256", sha256(bytes));
        String computed = scriptHash(bytes);
        require(template || computed.equals(hash), "script hash mismatch");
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
