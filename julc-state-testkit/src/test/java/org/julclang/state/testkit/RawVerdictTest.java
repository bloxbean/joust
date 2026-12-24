package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 C324, V1010, r4 C330: {@link RawVerdict}, the one verdict-and-trace decision (on RawI8's comparisons). A refuse-more is an
 * Aiken refusal at a D12 position that JuLC accepts, and only its entry failure: untraced at every class (V1010: class 4
 * too, whose typed decode of the ledger-built purpose argument refuses first), or for a read state its one entry key.
 */
class RawVerdictTest {
    static final RawI8.Position CLASS4 = new RawI8.Position("4", "D12 class 4: the Publishing purpose's certificate (field 1)", "certify0", null, -1);
    static final RawI8.Position CLASS2 = new RawI8.Position("2", "D12 class 2: the own state's typed decode", "spend0", null, -1);
    static final RawI8.Position READ = new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", "spend0", "#read:spend0.1", 1);

    static RawVerdict.Decision decide(boolean j, List<String> jt, boolean a, List<String> at, RawI8.Position p) {
        return RawVerdict.decide("edit", j, jt, a, at, p, null);
    }

    @Test
    void class4_isRefuseMore_onlyWhenTheAikenRefusalIsUntraced() {
        assertEquals(RawVerdict.Kind.REFUSE_MORE, decide(true, List.of(), false, List.of(), CLASS4).kind(), "the positive control");
        var traced = decide(true, List.of(), false, List.of("certify: authorized_0"), CLASS4);
        assertEquals(RawVerdict.Kind.PROBLEM, traced.kind(), "a class 4 refusal at a named check is no refuse-more (V1010)");
        assertTrue(traced.detail().contains("but traced"), traced.detail());
    }

    @Test
    void everyClass_needsTheEntryFailure() {
        assertEquals(RawVerdict.Kind.REFUSE_MORE, decide(true, List.of(), false, List.of(), CLASS2).kind());
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of("SetOpen: continues"), CLASS2).kind());
        assertEquals(RawVerdict.Kind.REFUSE_MORE, decide(true, List.of(), false, List.of("#read:spend0.1"), READ).kind(), "the read's entry key");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of("#read:spend0.2"), READ).kind(), "another read's key");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of(), null).kind(), "no position");
    }

    /**
     * #262 r4 C330: a read's entry failure is its exact entry key alone (RawI8.refuseMore, complete strings): a multiline
     * key or a whitespace-modified key is no entry failure, beside the exact singleton and the empty list.
     */
    @Test
    void aReadsEntryKey_isExact_notItsFirstLineOrTrimmed() {
        assertEquals(RawVerdict.Kind.REFUSE_MORE, decide(true, List.of(), false, List.of("#read:spend0.1"), READ).kind(), "the exact singleton");
        assertEquals(RawVerdict.Kind.REFUSE_MORE, decide(true, List.of(), false, List.of(), READ).kind(), "the empty list");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of("#read:spend0.1\nextra"), READ).kind(), "Codex r4's multiline key");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of(" #read:spend0.1"), READ).kind(), "a whitespace-modified key");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of("#read:spend0.1 "), READ).kind(), "a trailing space");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), false, List.of("#read:spend0.1", "#read:spend0.1"), READ).kind(), "the key twice");
        assertFalse(RawVerdict.atEntry(READ, List.of("#read:spend0.1\nextra")));
        assertFalse(RawVerdict.atEntry(CLASS2, List.of("#read:spend0.1")), "an entry key at another class");
    }

    @Test
    void acceptedPairs_needEqualCompleteTraceLists_andAikenAloneAccepting_isAProblem() {
        assertEquals(RawVerdict.Kind.AGREE, decide(true, List.of("a"), true, List.of("a"), null).kind());
        assertEquals(RawVerdict.Kind.PROBLEM, decide(true, List.of(), true, List.of("extra"), null).kind(), "Codex r3's C324 case");
        assertEquals(RawVerdict.Kind.PROBLEM, decide(false, List.of(), true, List.of(), CLASS4).kind(), "Aiken alone accepts");
    }
}
