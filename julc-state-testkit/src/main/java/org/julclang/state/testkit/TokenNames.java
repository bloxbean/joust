package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.MapData;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

/**
 * #245 r8 (Codex C233, C237; the coordinator's consolidation): the one place for what a token name of a contract's own
 * policy is, and for the exact token maps the generated validators match. Every leg, the testkit's position facts
 * ({@link RawArm}), the ledger shape of bases ({@link LedgerShape}) and the processor gate read it from here; two copies
 * that drifted apart (0x4B reserved everywhere in one, mintable on a fungible contract in the other) are why.
 * <ul>
 *   <li>Kinds by name (CLAUDE.md, ADR-0004, ADR-0012, ADR-0016): an instance token is 32 bytes; an owned object 29 bytes
 *   starting 0x4F; an intent 29 bytes starting 0x49; a keyed object 29 bytes starting 0x4B, a kind only in a keyed
 *   contract (0x4B is reserved only there).</li>
 *   <li>{@link #reserved}: the names {@code ValueAdapter.reserved} (both validators' twin) keeps from fungible mints.</li>
 *   <li>{@link #tokensOf}: the token map of a policy in a ledger value as both validators read it (the first entry under
 *   the policy; {@code ledgerTokensOf} / {@code ledger_tokens_data}); {@link #exactInstance}: that map is exactly one
 *   instance token, quantity 1 ({@code ValidatorGenerator.foreignState}, {@code reads.ak}).</li>
 * </ul>
 */
public final class TokenNames {
    private TokenNames() {
    }

    public static boolean instance(byte[] n) {
        return n.length == 32;
    }

    public static boolean object(byte[] n) {
        return n.length == 29 && n[0] == 0x4F;
    }

    public static boolean intent(byte[] n) {
        return n.length == 29 && n[0] == 0x49;
    }

    /** A 29-byte name starting 0x4B: a keyed object's in a keyed contract, an ordinary (fungible) name elsewhere. */
    public static boolean keyedPrefix(byte[] n) {
        return n.length == 29 && n[0] == 0x4B;
    }

    /**
     * Whether {@code n} is a reserved kind's name in a contract ({@code keyed}: whether it has a keyed type): an instance,
     * object or intent name always; a 0x4B name only in a keyed contract.
     */
    public static boolean reserved(byte[] n, boolean keyed) {
        return instance(n) || object(n) || intent(n) || keyed && keyedPrefix(n);
    }

    /**
     * Whether the policy of a contract of kinds {@code k} ({@link LedgerShape.Mintable#of}, its description) can mint a token named {@code n}: its instance; an object, intent
     * or keyed name where it has that type; by action (a fungible kind) any name {@code ValueAdapter.mintable} admits: at
     * most 32 bytes and not {@link #reserved} (so a 0x4B name in a fungible contract without a keyed type).
     */
    public static boolean mintable(byte[] n, LedgerShape.Mintable k) {
        if (instance(n)) return true;
        if (object(n)) return k.owned();
        if (intent(n)) return k.intents();
        if (keyedPrefix(n) && k.keyed()) return true;
        return k.fungible() && n.length <= 32 && !reserved(n, k.keyed());
    }

    /**
     * The token map of {@code policy} in a ledger value as both validators read it: the first entry under the policy (or
     * the empty map), as data, never decoded ({@code ledgerTokensOf}, {@code ledger_tokens_data}).
     */
    public static PlutusData tokensOf(PlutusData value, byte[] policy) {
        if (value instanceof MapData v) {
            for (var p : v.entries()) {
                if (p.key() instanceof BytesData k && Arrays.equals(k.value(), policy)) return p.value();
            }
        }
        return new MapData(List.of());
    }

    /**
     * The name of {@code txOut}'s instance token of {@code policy} where its token map under the policy is exactly that
     * token, quantity 1 (a 32-byte name; no other name, no other quantity: {@code foreignState}'s
     * {@code equalsData(ledgerTokensOf(..), one)}), else null.
     */
    public static byte[] exactInstance(ConstrData txOut, byte[] policy) {
        if (policy == null || txOut.fields().size() != 4) return null;
        if (!(tokensOf(txOut.fields().get(1), policy) instanceof MapData ts) || ts.entries().size() != 1) return null;
        var e = ts.entries().get(0);
        return e.key() instanceof BytesData n && instance(n.value()) && e.value() instanceof IntData q && q.value().equals(BigInteger.ONE)
                ? n.value() : null;
    }

    /** Whether {@code txOut}'s token map under {@code policy} is exactly {@code {name: 1}} ({@link #exactInstance}). */
    public static boolean holdsExactly(ConstrData txOut, byte[] policy, byte[] name) {
        byte[] n = exactInstance(txOut, policy);
        return n != null && Arrays.equals(n, name);
    }
}
