package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.Arrays;
import java.util.List;

/**
 * #253 r7 (the coordinator's ruling (A) on the processor gate): D12's datum positions an edit of an input's or reference
 * input's resolved datum can reach (Aiken refuses at its typed decode, JuLC reads fields on demand), established on the
 * evaluated arm, one decision for the toolchain's legs ({@code AikenLeg.refuseMoreClass}) and the processor's raw-context
 * gate ({@code AikenRawContextGate}). #245 r7 C231: every position is an edit inside the inline state payload only
 * ({@link RawArm#onlyInlinePayload}; the OutputDatum wrapper's edits are never one) at its input's identity
 * ({@link RawArm#ownStateAt}, {@link RawArm#readAt}, {@link RawArm#sharedAt}, {@link RawArm#migratedAt}); the own state's
 * inner constructor is {@link RawInner#position} (rulings 4 and B). Anything else: null.
 */
public final class RawPositions {
    private RawPositions() {
    }

    public static RawI8.Position datum(RawContexts.Variant v, PlutusData context, RawArm arm, LedgerShape.Mintable kinds) {
        if (arm == null || arm.word() == null) return null;
        var inner = RawInner.INNER.matcher(v.name());
        if (inner.matches()) return RawInner.position(v, context, arm, Integer.parseInt(inner.group(1)), kinds);
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum field replaced by .*$").matcher(v.name());
        if (!m.matches()) return null;
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        int at = Integer.parseInt(m.group(2));
        boolean reference = m.group(1).equals("reference inputs");
        if (!RawArm.onlyInlinePayload(context, v.edit().apply(context, k -> k), reference ? 1 : 0, at)) return null;
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        boolean spend = purpose.constructorTag().equals(java.math.BigInteger.ONE);
        List<PlutusData> ins = ((PlutusData.ListData) info.fields().get(0)).items();
        // The spent input's script hash: the own policy (a spend's: its instance and objects are under it).
        byte[] own = null;
        if (purpose.constructorTag().signum() == 0 && purpose.fields().get(0) instanceof PlutusData.BytesData pol) own = pol.value();   // a mint: its policy
        int spent = RawArm.spentAt(context);
        if (spend && spent >= 0) own = RawArm.scriptHash((PlutusData.ConstrData) ((PlutusData.ConstrData) ins.get(spent)).fields().get(1));
        if (reference) {
            var ri = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(1)).items().get(at);
            int n = RawArm.readAt(context, at, arm);
            if (n > 0) {
                return new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", arm.word(),
                        "#read:" + arm.word() + "." + n, n);
            }
            // #245 r4 (M3): an owned call's shared state (policies.shared; D12 class 2, "shared ... object state"). #253 r5
            // C196: only the reference input both validators read it from (RawArm.sharedAt: the first holding exactly one
            // token of the instance the held object names, at the state address), never another instance's or a duplicate.
            if (arm.shared() && spend && arm.sharedAt() == at) {
                return new RawI8.Position("2", "D12 class 2: an owned call's shared state (M3)", arm.word(), null, 0);
            }
            // #245 r4 (M3, coordinator r30 (a)): an owned or keyed creation's instance state: the reference input at the own
            // address holding the own instance token. Only init's and the instance's continuing outputs write that datum,
            // each deep-checked (inline datum == the result). Review F48: only a creation reading the instance
            // (recipe.shared), and only the instance its redeemer names.
            // #253 r5 C196: the reference input sharedState selects for that instance (RawArm.sharedAt), as for a shared call.
            if (arm.creation() && !spend && arm.sharedAt() == at) {
                return new RawI8.Position("2", "D12 class 2: a creation's instance state (M3)", arm.word(), null, 0);
            }
            return null;   // a reference input no read or shared state of this arm resolves to
        }
        // #253 (M3, D12 class 2: a migrate's prior state): the adopted instance's input, the one the redeemer's seed names, at
        // the script address of the instance the migrate's read names, holding its token (RawArm.migrated). The prior
        // state is written by the previous version's JOUST validator, whose outputs are deep-checked.
        // #253 r5 C192: only the input the seed selects (the last under its out-ref, RawArm.migratedAt).
        if (arm.migrated() != null && arm.migratedAt() == at) {
            return new RawI8.Position("2", "D12 class 2: a migrate's prior state (M3)", arm.word(), null, 0);
        }
        if (!spend) return null;
        // The own input's datum: the own state's typed decode (class 2). #253 r6 C215, #245 r7 C231: only the spent input as
        // both validators resolve it (the last under the out-ref), at a script, holding the own state's token by its own
        // policy (RawArm.ownTokenKind: one instance or object token, quantity 1; ruling A's fungible tokens beside an
        // instance). Any other input under the out-ref is no position.
        var in = (PlutusData.ConstrData) ins.get(at);
        if (DataKey.of(in.fields().get(0)).equals(DataKey.of(purpose.fields().get(0)))) {
            if (at != spent || RawArm.ownStateAt(context, at, kinds, arm) == null) return null;
            return new RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0);
        }
        // #245 r4 (M3): a move's destination (policies.into): the input at the own address holding the own instance token the
        // redeemer's field 0 names (D12 class 2, "a move's destination").
        var o = (PlutusData.ConstrData) in.fields().get(1);
        if (arm.into() && own != null && sc.fields().get(1) instanceof PlutusData.ConstrData r && !r.fields().isEmpty()
                && r.fields().get(0) instanceof PlutusData.BytesData into && Arrays.equals(RawArm.scriptHash(o), own)
                && Arrays.equals(RawArm.instanceName(o, own), into.value())) {
            return new RawI8.Position("2", "D12 class 2: a move's destination (M3)", arm.word(), null, 0);
        }
        // #245 r4 (M3, coordinator r30 (b)): an intent's datum on the batch arm: an input at the own address holding an own
        // 0x49 token. Only CreateIntent writes it: the output's datum == the MINT redeemer's intent, which JuLC's strict
        // boundary check (Lifecycle) and Aiken's typed redeemer check whole (PoolTest#createIntent_aMalformedIntent...).
        // Review F49: only an intent whose field 0 (its instance) is the instance being batched (the spent input's).
        byte[] batched = own == null || spent < 0 ? null
                : RawArm.instanceName((PlutusData.ConstrData) ((PlutusData.ConstrData) ins.get(spent)).fields().get(1), own);
        PlutusData intent = RawArm.inline(o);
        if (arm.batch() && own != null && batched != null && Arrays.equals(RawArm.scriptHash(o), own)
                && RawArm.holdsIntent(o, own)
                && intent instanceof PlutusData.ConstrData id && !id.fields().isEmpty() && id.fields().get(0) instanceof PlutusData.BytesData of
                && Arrays.equals(of.value(), batched)) {
            return new RawI8.Position("2", "D12 class 2: an intent on the batch (M3)", arm.word(), null, 0);
        }
        return null;   // another input's datum is no state this arm decodes in a D12 class
    }
}
