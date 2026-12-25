package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * #253 r5 ruling 4 and ruling B (D12 class 2, the inner constructor of the own state), shared by both legs and the
 * processor gate (#245 r8: one place for the position): the toolchain's {@code AikenLeg} and the processor's
 * {@code AikenRawContextGate} judge an inner-constructor edit by {@link #position} and {@link #whyNot} alone.
 */
public final class RawInner {
    private RawInner() {
    }

    /** The inner-constructor edits of an input's resolved datum ({@link RawContextsExtra}), its index in group 1. */
    public static final java.util.regex.Pattern INNER = java.util.regex.Pattern.compile("^inputs (\\d+): resolved datum inner constructor \\d+( \\((?:the spent input and its datum argument|the spent input only)\\))?$");

    /**
     * #253 r8 F70: the problem of a spent-input twin's label against what its edit did ({@code base} to {@code edited}), or
     * null: "(the spent input and its datum argument)" must change the script info's datum argument, "(the spent input
     * only)" must leave it as it was. Any other name: null.
     */
    public static String labelProblem(String name, PlutusData base, PlutusData edited) {
        var m = INNER.matcher(name);
        if (!m.matches() || m.group(2) == null) return null;
        boolean argument = name.endsWith("(" + RawContextsExtra.SPENT_AND_ARGUMENT + ")");
        boolean changed = !RawTranslation.same(((PlutusData.ConstrData) base).fields().get(2), ((PlutusData.ConstrData) edited).fields().get(2));
        return argument == changed ? null : name + ": the label says the datum argument is " + (argument ? "set" : "untouched") + ", the edit "
                + (changed ? "changed" : "left") + " it (F70)";
    }
    /**
     * #253 r5, the coordinator's ruling 4 (D12 class 2): the resolved datum under another constructor, admitted only at the
     * arm's own state as the validator resolves it: on a spend, the spent input (the script info's out-ref, at this index),
     * at the own script, holding the own state's token ({@link RawArm#ownTokenKind}: an instance's or an object's, quantity 1).
     * The edited context must be exactly the base with that input's inline datum {@code d} retagged to {@code r} (the same
     * fields, another constructor), the script info's datum argument with it, and (ruling B) at most one more position: the
     * arm's resolved continuing output ({@link RawArm#continuing}, the exact index) whose base
     * inline datum is {@code d} itself, retagged to {@code r} (the same retag at the same path: the own state carried
     * through by the method). Anything else: null ({@link #whyNot} says why).
     */
    public static RawI8.Position position(RawContexts.Variant v, PlutusData context, RawArm arm,
                                                                       int at, LedgerShape.Mintable kinds) {
        if (whyNot(v, context, arm, at, kinds) != null) return null;
        var o = spentOutput(context, at);
        String kind = RawArm.ownKind(o, kinds, arm);
        PlutusData edited = v.edit().apply(context, k -> k);
        boolean carried = !RawTranslation.same(edited, retagged(context, at, -1, inlineDatum(spentOutput(edited, at))));
        return new RawI8.Position("2", "D12 class 2: the inner constructor of the " + kind + " (the spent input"
                + (carried ? ", carried into the continuing output" : "") + ")", arm.word(), null, 0);
    }

    public static RawI8.Position position(RawContexts.Variant v, PlutusData context, RawArm arm, int at) {
        return position(v, context, arm, at, LedgerShape.Mintable.NONE);
    }

    private static PlutusData.ConstrData spentOutput(PlutusData context, int at) {
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
        return (PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(0)).items().get(at)).fields().get(1);
    }

    /** An output's inline datum, or null. */
    private static PlutusData inlineDatum(PlutusData.ConstrData o) {
        return o.fields().size() == 4 && o.fields().get(2) instanceof PlutusData.ConstrData od && od.constructorTag().equals(BigInteger.TWO)
                && od.fields().size() == 1 ? od.fields().get(0) : null;
    }

    private static PlutusData.ConstrData withInlineDatum(PlutusData.ConstrData o, PlutusData d) {
        var fs = new ArrayList<>(o.fields());
        fs.set(2, new PlutusData.ConstrData(2, List.of(d)));
        return new PlutusData.ConstrData(o.constructorTag(), fs);
    }

    /**
     * The base {@code context} with input {@code at}'s inline datum and the script info's datum argument as {@code r}, and
     * output {@code out}'s inline datum too when {@code out >= 0}. #253 r7 C341 (#272): every other constructor and field
     * of the base is kept as it is (the context's, the tx info's, the input's, the output's and the purpose's constructor
     * tags at their full width, every field beside the replaced ones), so the reconstruction differs from the base at the
     * permitted positions only.
     */
    public static PlutusData retagged(PlutusData context, int at, int out, PlutusData r) {
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var ins = new ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        var in = (PlutusData.ConstrData) ins.get(at);
        var o = (PlutusData.ConstrData) in.fields().get(1);
        PlutusData to = java.util.Objects.requireNonNull(r);
        var inFields = new ArrayList<>(in.fields());
        inFields.set(1, withInlineDatum(o, to));
        ins.set(at, new PlutusData.ConstrData(in.constructorTag(), inFields));
        var fs = new ArrayList<>(info.fields());
        fs.set(0, new PlutusData.ListData(ins));
        if (out >= 0) {
            var outs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
            outs.set(out, withInlineDatum((PlutusData.ConstrData) outs.get(out), to));
            fs.set(2, new PlutusData.ListData(outs));
        }
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        var pf = new ArrayList<>(purpose.fields());
        BigInteger some = pf.get(1) instanceof PlutusData.ConstrData sd && sd.fields().size() == 1 ? sd.constructorTag() : BigInteger.ZERO;
        pf.set(1, new PlutusData.ConstrData(some, List.of(to)));
        var scFields = new ArrayList<>(sc.fields());
        scFields.set(0, new PlutusData.ConstrData(info.constructorTag(), fs));
        scFields.set(2, new PlutusData.ConstrData(purpose.constructorTag(), pf));
        return new PlutusData.ConstrData(sc.constructorTag(), scFields);
    }

    /** Why ruling 4 does not admit the edit (null: it does); reported with an unclassified refusal. */
    public static String whyNot(RawContexts.Variant v, PlutusData context, RawArm arm, int at, LedgerShape.Mintable kinds) {
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (!purpose.constructorTag().equals(BigInteger.ONE)) return "not a spend";
        List<PlutusData> ins = ((PlutusData.ListData) info.fields().get(0)).items();
        if (at >= ins.size()) return "no input " + at;
        var in = (PlutusData.ConstrData) ins.get(at);
        if (!RawTranslation.same(in.fields().get(0), purpose.fields().get(0))) return "not the spent input";
        // #253 r6 C215: the spent input as both validators resolve it (the last under the out-ref), never an earlier duplicate.
        if (at != RawArm.spentAt(context)) return "not the spent input as resolved (an earlier input under the same out-ref)";
        var o = (PlutusData.ConstrData) in.fields().get(1);
        byte[] own = RawArm.scriptHash(o);
        if (own == null) return "not at a script";
        if (RawArm.ownTokenKind(o, own, kinds) == null) {
            return "the spent input holds not exactly one own instance or object token (quantity 1) beside only the contract's fungible tokens";
        }
        // #253 r7 C-kind: the token kind the arm's own call spends (an instance-kind arm the instance's, a Holding arm an
        // object's under its type's tag); a keyed or unresolved arm: none.
        if (RawArm.ownKind(o, kinds, arm) == null) return "the spent input's token kind is not the arm's own (" + arm.spentKind() + ")";
        PlutusData d = inlineDatum(o);
        if (!(d instanceof PlutusData.ConstrData dc)) return "the spent input has no inline constructor datum";
        if (!(purpose.fields().size() == 2 && purpose.fields().get(1) instanceof PlutusData.ConstrData sd && sd.constructorTag().equals(BigInteger.ZERO)
                && sd.fields().size() == 1 && RawTranslation.same(sd.fields().get(0), d))) return "the script info's datum is not the spent input's";
        PlutusData edited = v.edit().apply(context, k -> k);
        var ei = (PlutusData.ConstrData) ((PlutusData.ConstrData) edited).fields().get(0);
        var eo = (PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) ei.fields().get(0)).items().get(at)).fields().get(1);
        if (!(inlineDatum(eo) instanceof PlutusData.ConstrData r) || r.constructorTag().equals(dc.constructorTag())
                || !RawTranslation.same(new PlutusData.ListData(r.fields()), new PlutusData.ListData(dc.fields()))) return "the spent datum is not retagged";
        if (RawTranslation.same(edited, retagged(context, at, -1, r))) return null;
        // Ruling B: the only other position is the arm's resolved continuing output, whose base datum is d, retagged alike.
        int out = arm.continuing();
        if (out < 0) return "the edit changes another position too, and the arm resolves no continuing output (first: "
                + RawTranslation.difference(retagged(context, at, -1, r), edited, "") + ")";
        var outs = ((PlutusData.ListData) info.fields().get(2)).items();
        if (out >= outs.size() || !RawTranslation.same(inlineDatum((PlutusData.ConstrData) outs.get(out)), d)) {
            return "the edit changes another position too, not the continuing output's datum equal to the spent one (first: "
                    + RawTranslation.difference(retagged(context, at, -1, r), edited, "") + ")";
        }
        if (RawTranslation.same(edited, retagged(context, at, out, r))) return null;
        return "the edit changes a position besides the spent and continuing datums (first: "
                + RawTranslation.difference(retagged(context, at, out, r), edited, "") + ")";
    }

    public static String whyNot(RawContexts.Variant v, PlutusData context, int at) {
        return whyNot(v, context, RawArm.NONE, at, LedgerShape.Mintable.NONE);
    }
}
