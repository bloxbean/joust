package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADR-0026 D12's refuse-more classes that a rule 8 edit ({@link RawContexts}, {@link RawContextsExtra},
 * {@link RawContextsMaps}) can reach: where the Aiken validator may refuse an edited context that the JuLC validator
 * accepts. Every rule 8 gate (the processor's, the examples' and the toolchain's legs) uses this one definition.
 * <ul>
 *   <li>Class 1/2: a read state's datum (a reference input), decoded at entry.</li>
 *   <li>Class 2: a datum at this script's address, decoded at entry.</li>
 *   <li>Class 4 (#244 r3 V105's positions): what the ledger builds for a Publish, Vote or Propose purpose, which the
 *   Aiken handler decodes at entry and JuLC reads only as far as its method reads it. That is the script info's argument
 *   (the certificate, the voter, the proposal procedure) and this voter's action ids.</li>
 * </ul>
 * Each edit that falls outside these classes must get equal verdicts. The edits inside the map verifier's MapClaims
 * redeemer are in no class.
 */
public final class RawContextsD12 {
    private RawContextsD12() {}

    static final Pattern SCRIPT_INFO = Pattern.compile("^script info \\(purpose ([345])\\): field (\\d+) with a field more$");
    static final Pattern ACTION_ID = Pattern.compile("^voter (\\d+)'s action id (\\d+) with a field more$");
    static final Pattern DATUM = Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag \\d+|inner constructor \\d+|field replaced by .*)$");

    /** The D12 class of the edit {@code v} of {@code context} (the context it edits), or null when it is in none. */
    public static String refuseMoreClass(RawContexts.Variant v, PlutusData context) {
        var sc = (PlutusData.ConstrData) context;
        Matcher si = SCRIPT_INFO.matcher(v.name());
        if (v.list().equals("script info") && si.matches()) {
            int purpose = Integer.parseInt(si.group(1)), field = Integer.parseInt(si.group(2));
            return field == (purpose == 4 ? 0 : 1) ? "D12 class 4: the script info's argument, decoded at entry" : null;
        }
        Matcher va = ACTION_ID.matcher(v.name());
        if (v.list().equals("votes") && va.matches()) {
            var info = (PlutusData.ConstrData) sc.fields().get(0);
            var votes = (PlutusData.MapData) info.fields().get(12);
            PlutusData voter = votes.entries().get(Integer.parseInt(va.group(1))).key();
            var scriptInfo = (PlutusData.ConstrData) sc.fields().get(2);
            boolean own = scriptInfo.tag() == 4 && scriptInfo.fields().get(0).equals(voter);
            return own ? "D12 class 4: this voter's action ids, decoded at entry" : null;
        }
        Matcher m = DATUM.matcher(v.name());
        if (!m.matches()) return null;
        if (m.group(1).equals("reference inputs")) return "D12 class 1/2: a read state decoded at entry";
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        PlutusData in = ((PlutusData.ListData) info.fields().get(0)).items().get(Integer.parseInt(m.group(2)));
        PlutusData credential = field(field(field(in, 1), 0), 0);
        return ownScript(sc).equals(credential) ? "D12 class 2: a datum at this script's address, decoded at entry" : null;
    }

    /** The own script's payment credential: the policy for a mint, else the spent input's credential. */
    private static PlutusData ownScript(PlutusData.ConstrData sc) {
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (purpose.tag() == 0) return new PlutusData.ConstrData(1, List.of(purpose.fields().get(0)));
        if (purpose.tag() == 1) {
            PlutusData ref = purpose.fields().get(0);
            var info = (PlutusData.ConstrData) sc.fields().get(0);
            for (PlutusData in : ((PlutusData.ListData) info.fields().get(0)).items()) {
                if (field(in, 0).equals(ref)) return field(field(field(in, 1), 0), 0);
            }
        }
        return new PlutusData.ConstrData(99, List.of());
    }

    private static PlutusData field(PlutusData d, int i) {
        return d instanceof PlutusData.ConstrData c && c.fields().size() > i ? c.fields().get(i) : new PlutusData.ConstrData(99, List.of());
    }
}
