package org.julclang.state.dsl.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Random {@code .jsc} contracts for the refusal-trace differential test (ADR-0026 I8; review r1 on #229, C1, C4, C5):
 * actions whose checks can fail in many places (requires, fns that require, divisions, std rows, negative payouts) and
 * in every position the evaluation order matters for: consts read zero, one or many times, only in a lazy arm, only as
 * an unused parameter of a fn; the right of {@code &&}/{@code ||}, arms of {@code ?:}, {@code if} and {@code match},
 * {@code ??} defaults; loops over ranges and lists, with payouts; comparisons, arithmetic and constructors with two
 * failing operands. Every require has its own message, so a check that runs early, late or not at all shows as another
 * refusal message than the interpreter's.
 * <p>
 * ADR-0026 M2 ({@link #programM2}): the same, with an inline {@code Map<Bytes, Int>} (keys of every length, so the
 * canonical order, shorter first, decides where {@code set} inserts; a key over 64 bytes refused) and a {@code Map}
 * argument that is a checked input; {@code Value} arithmetic and std/value (a quantity out of range, a negative one under
 * {@code covers}); a stored Value (its wire form); and the effects {@code emit}, {@code mint} and {@code send} beside
 * {@code pay}, in arms and loops, so that an arm threads several kinds at once.
 * <p>
 * ADR-0026 M3 ({@link #programM3}, the coordinator's decision 3): the same bodies in M3's methods. An owned type whose
 * methods read the shared state, a move's destination and an admitted object; an owned destroy; either a keyed type
 * (its init, action and retiring destroy) or a batched action (the two exclude each other, ADR-0016 D1); certify, vote
 * and propose handlers over the ledger's values, with divisions and std/certs. A third contract (init migrate is
 * refused beside owned objects, and a withdraw handler beside keyed types) adopts a predecessor's state (its own file,
 * the prior state read) and has a withdraw handler that sends.
 */
final class RandomJsc {

    private final Random r;
    private final boolean m2;
    private final StringBuilder out = new StringBuilder();
    private int counter;
    private int message;

    /** The names in scope, each with its type and whether something reads it yet. */
    private static final class Name {
        final String name;
        final boolean bool;
        boolean read;

        Name(String name, boolean bool, boolean read) {
            this.name = name;
            this.bool = bool;
            this.read = read;
        }
    }

    private final List<Name> scope = new ArrayList<>();

    private RandomJsc(Random r, boolean m2) {
        this.r = r;
        this.m2 = m2;
    }

    /** M3: how a statement's pay is written ("pay": pay(owner, …); "send": send to the handler's to; "none": a require). */
    private String payMode = "pay";

    /**
     * An M3 program from {@code seed}: the files {@code t/gen3/P<index>.jsc} (the predecessor) and {@code t/gen3/G<index>.jsc}
     * (keyed and a withdraw handler for an even index, batched for an odd one) and {@code t/gen3/M<index>.jsc} (its adoption), by module id.
     */
    static java.util.Map<String, String> programM3(long seed, int index) {
        var files = new java.util.LinkedHashMap<String, String>();
        files.put("t/gen3/P" + index + ".jsc", """
                jsc 1
                package t.gen3

                contract P%d {
                  state { owner: Key, successor: Bytes, n: Int, flag: Bool }
                  init(n: Int, flag: Bool) { return { owner: caller, successor: #, n, flag } }
                  action setSuccessor(next: Bytes) only owner { return { ...state, successor: next } }
                  destroy move() only owner migrates to successor { }
                }
                """.formatted(index));
        files.put("t/gen3/G" + index + ".jsc", new RandomJsc(new Random(seed), false).m3(index, index % 2 == 0));
        files.put("t/gen3/M" + index + ".jsc", new RandomJsc(new Random(seed ^ 0x5DEECE66DL), false).migrating(index));
        return files;
    }

    /** The contract {@code G<index>} of package {@code t.gen}, from {@code seed}. */
    static String program(long seed, int index) {
        return new RandomJsc(new Random(seed), false).contract(index);
    }

    /** An M2 contract {@code G<index>} of package {@code t.gen2}, from {@code seed}: maps, values and effects too. */
    static String programM2(long seed, int index) {
        return new RandomJsc(new Random(seed), true).contract(index);
    }

    /** The map and value consts in scope (M2), each read or not. */
    private final List<Name> maps = new ArrayList<>(), values = new ArrayList<>();
    /** Whether a view is being written (no funds there). */
    private boolean inView;

    private String contract(int index) {
        out.append(m2 ? "jsc 1\npackage t.gen2\n\nimport { scale, withoutLovelace, isEmpty } from \"std/value\"\n" : "jsc 1\npackage t.gen\n\n");
        out.append("""
                import { take, length } from "std/bytes"
                import { div } from "std/math"

                fn chkA(z: Int): Int {
                  require(z != 3, "fA")
                  return z + 1
                }
                fn chkB(z: Int): Int {
                  require(z > -5, "fB")
                  return z - 1
                }
                fn ignore(a: Int, b: Int): Int = 42
                fn first(a: Int, b: Int): Int = a
                fn pick(k: Bool, a: Int, b: Int): Int = k ? a : b

                """);
        out.append("contract G").append(index).append(" {\n");
        if (m2) {
            out.append("  state { owner: Key, n: Int, flag: Bool, tbl: Map<Bytes, Int>, stash: Value, pol: Hash }\n");
            out.append("  event Ev { i: Int }\n\n");
            // A Hash has no literal: the policy is the init's argument (checked: 28 bytes).
            out.append("  init(pol: Hash) {\n    return { owner: caller, n: 0, flag: false, tbl: Map.empty(), stash: Value.none(), pol: pol }\n  }\n");
        } else {
            out.append("  state { owner: Key, n: Int, flag: Bool }\n\n");
            out.append("  init() {\n    return { owner: caller, n: 0, flag: false }\n  }\n");
        }
        int actions = 3 + r.nextInt(3);
        for (int k = 0; k < actions; k++) action(k);
        int views = 1 + r.nextInt(2);
        for (int k = 0; k < views; k++) view(k);
        out.append("}\n");
        return out.toString();
    }

    private void params() {
        scope.clear();
        maps.clear();
        values.clear();
        if (m2) {
            maps.add(new Name("tbl", false, true));
            maps.add(new Name("t", false, true));
            values.add(new Name("funds.received", false, true));
            values.add(new Name("stash", false, true));
        }
        scope.add(new Name("x", false, true));
        scope.add(new Name("y", false, true));
        scope.add(new Name("c", true, true));
        scope.add(new Name("n", false, true));
        scope.add(new Name("flag", true, true));
    }

    private void action(int k) {
        params();
        inView = false;
        out.append("\n  action a").append(k).append("(x: Int, y: Int, c: Bool").append(m2 ? ", k: Bytes, t: Map<Bytes, Int>" : "")
                .append(") open {\n");
        // Every parameter read once up front, so that no check of an unused one gets in the way.
        out.append("    require(x != 1000003 || y != 1000003 || c, \"").append(msg()).append("\")\n");
        int mark = scope.size();
        int stmts = 2 + r.nextInt(5);
        for (int i = 0; i < stmts; i++) stmt("    ", 2);
        String uses = uses(mark);
        out.append("    return { ...state, n: ").append(intExpr(2)).append(uses).append(", flag: ").append(boolExpr(1));
        if (m2) out.append(", tbl: ").append(mapExpr(2)).append(", stash: ").append(valueExpr(2));
        out.append(" }\n  }\n");
    }

    private void view(int k) {
        params();
        inView = true;
        if (m2) maps.removeIf(n -> n.name.equals("t"));
        if (m2) values.removeIf(n -> n.name.equals("funds.received"));
        out.append("\n  view v").append(k).append("(x: Int, y: Int, c: Bool): Int = ").append("first(").append(intExpr(3))
                .append(", x + y + (c ? 1 : 0))\n");
    }

    private void payStmt(String ind, String amount) {
        switch (payMode) {
            case "send" -> out.append(ind).append("send(wallet(to), Value.lovelace(").append(amount).append("))\n");
            case "none" -> out.append(ind).append("require(").append(amount).append(" != 7777777, \"").append(msg()).append("\")\n");
            default -> out.append(ind).append("pay(owner, ").append(amount).append(")\n");
        }
    }

    // ------------------------------------------------------------------ M3

    /** The scope of an M3 body: x, y, c, then the extra names (Int names, then Bool names after a "|"). */
    private void scopeOf(String... extra) {
        scope.clear();
        scope.add(new Name("x", false, true));
        scope.add(new Name("y", false, true));
        scope.add(new Name("c", true, true));
        boolean bool = false;
        for (String e : extra) {
            if (e.equals("|")) {
                bool = true;
                continue;
            }
            scope.add(new Name(e, bool, false));
        }
    }

    /** A random body (its first line reads every argument), ending with the consts it declared read in {@code ret}'s Int. */
    private String m3body(String ind, String... extra) {
        scopeOf(extra);
        out.append(ind).append("require(x != 1000003 || y != 1000003 || c, \"").append(msg()).append("\")\n");
        int mark = 3;
        int stmts = 1 + r.nextInt(4);
        for (int i = 0; i < stmts; i++) stmt(ind, 2);
        return intExpr(2) + uses(mark);
    }

    private static final String ARGS = "x: Int, y: Int, c: Bool";

    private String m3(int index, boolean keyed) {
        out.append("""
                jsc 1
                package t.gen3

                import contract { P%d } from "./P%d.jsc"
                import { take, length } from "std/bytes"
                import { div } from "std/math"
                import { isRegistration, isDRepLifecycle, delegatesOnlyTo } from "std/certs"

                type Pt = { a: Int, b: Bool }

                fn chkA(z: Int): Int {
                  require(z != 3, "fA")
                  return z + 1
                }
                fn chkB(z: Int): Int {
                  require(z > -5, "fB")
                  return z - 1
                }
                fn ignore(a: Int, b: Int): Int = 42
                fn first(a: Int, b: Int): Int = a
                fn pick(k: Bool, a: Int, b: Int): Int = k ? a : b
                fn ancestor(a: GovernanceAction): Option<GovernanceActionId> = match a {
                  ParameterChange { id } => id,
                  HardForkInitiation { id } => id,
                  NoConfidence { id } => id,
                  UpdateCommittee { id } => id,
                  NewConstitution { id } => id,
                  _ => None
                }
                fn ids(o: Option<GovernanceActionId>): List<GovernanceActionId> = match o { Some(a) => [a], None => [] }
                fn recent(xs: List<GovernanceActionId>, bound: Int): Bool = xs.all(a => a.govActionIx < bound)

                """.formatted(index, index));
        out.append("contract G").append(index).append(keyed ? "(maxDatumBytes = 2048, maxValidityMs = 600000)" : "").append(" {\n");
        out.append("  params { previous: Hash, council: List<Key>, needed: Int, gov: Credential, pool: Key }\n");
        out.append("  state { owner: Key, n: Int, flag: Bool }\n");
        // Review R4 on #243: an owned type holding Bytes, an Option, a List and a record beside the M1 kinds.
        out.append("  owned Seat { owner: Key, n: Int, flag: Bool, tag: Bytes, best: Option<Int>, marks: List<Int>, pt: Pt }\n");
        if (keyed) out.append("  owned Tag keyed by code (linkCooldownMs = 0, linkWindowMs = 30000) { owner: Key, code: Bytes, n: Int, flag: Bool }\n");
        out.append("\n  init() {\n    return { owner: caller, n: 0, flag: false }\n  }\n");

        // A plain action and a view (the M1 kinds beside M3's), or a batched action (no params, no modifiers).
        payMode = "pay";
        out.append("\n  action a0(").append(ARGS).append(") open {\n");
        String v = m3body("    ", "n", "|", "flag");
        out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
        if (!keyed) {
            out.append("\n  action b0(").append(ARGS).append(") batched open {\n");
            v = m3body("    ", "n", "|", "flag");
            out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
        }

        // The owned type: an init reading the shared state, an action reading a move's destination (or not), an admitted
        // object's action, a destroy.
        // Review R4 on #243: the owned actions pay (an Outcome, an Exchanged for the move) and read and write every field.
        payMode = "none";
        out.append("\n  owned init Seat.issue(f: shared, ").append(ARGS).append(") {\n");
        v = m3body("    ", "f.n", "|", "f.flag");
        out.append("    return { owner: caller, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(", tag: f.flag ? #0a0b : #")
                .append(", best: c ? Some(x) : None, marks: [x, y], pt: Pt { a: y, b: c } }\n  }\n");
        payMode = "pay";
        out.append("\n  owned action Seat.s0(").append(ARGS).append(") only owner {\n");
        v = m3body("    ", "n", "length(tag)", "(best ?? 0)", "marks.length", "pt.a", "|", "flag", "pt.b");
        out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1))
                .append(", best: c ? Some(x) : best, marks: c ? marks : [x], pt: Pt { a: x, b: pt.b } }\n  }\n");
        out.append("\n  owned action Seat.s1(to: into, ").append(ARGS).append(") only owner {\n");
        // The destination (into) is the instance's State: its own fields; the object's new ones beside them.
        v = m3body("    ", "n", "to.n", "length(tag)", "(best ?? 0)", "pt.a", "|", "flag", "to.flag", "pt.b");
        out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1))
                .append(", tag: to.flag ? tag : #0c, marks: [to.n, ...marks] }\n  }\n");
        out.append("\n  action admitSeat(id: Bytes, s: Seat, ").append(ARGS).append(") admits Seat open {\n");
        v = m3body("    ", "n", "s.n", "length(s.tag)", "(s.best ?? 1)", "s.marks.length", "s.pt.a", "|", "flag", "s.flag", "s.pt.b");
        out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
        out.append("\n  owned destroy Seat.leave(").append(ARGS).append(") only owner {\n");
        v = m3body("    ", "n", "length(tag)", "|", "flag");
        // The escape hatch pays out the balance (JSC1216); the body's value is still computed, its checks with it.
        out.append("    pay(owner, balance + 0 * (").append(v).append("))\n  }\n");

        if (keyed) {
            payMode = "none";
            out.append("\n  owned init Tag.mk(code: Bytes, ").append(ARGS).append(") {\n");
            v = m3body("    ");
            out.append("    return { owner: caller, code, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
            out.append("\n  owned action Tag.t0(").append(ARGS).append(") only owner {\n");
            v = m3body("    ", "n", "|", "flag");
            out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
            out.append("\n  owned destroy Tag.drop() only owner retire {\n    pay(owner, balance)\n  }\n");
        }

        // The purposes' handlers (review R4 on #243): bodies generated over the ledger's values, every constructor's fields
        // bound (a Voter's too), LedgerMap's get, has, any, all, fold, size, isEmpty and keys, the helpers over nested
        // ledger types (C2), std/certs, and divisions by a constant or a ledger field that may be zero (a refusal path).
        out.append("\n  certify ce(cert: TxCert) authorized params.gov {\n    return ").append(r.nextBoolean() ? "isRegistration(cert) || " : "")
                .append(r.nextBoolean() ? "isDRepLifecycle(cert) || " : "").append(arms("cert", CERT_ARMS)).append("\n  }\n");
        out.append("\n  vote vo(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.needed {\n")
                .append("    return ").append(arms("voter", VOTER_ARMS)).append(r.nextBoolean() ? " && " : " || ")
                .append(fill(pickOf(List.of("action.govActionIx / <D> < <S>", "length(action.txId) == 32", "action.govActionIx >= <S>"))))
                .append(r.nextBoolean() ? " && " : " || ").append(arms("choice", VOTE_ARMS)).append("\n  }\n");
        out.append("\n  propose pr(p: ProposalProcedure) {\n    return ")
                .append(fill(pickOf(List.of("p.deposit / <D> > <S>", "p.returnAddress == params.gov", "p.returnAddress != params.gov",
                        "recent(ids(ancestor(p.governanceAction)), <S>)"))))
                .append(r.nextBoolean() ? " && " : " || ").append(arms("p.governanceAction", ACTION_ARMS)).append("\n  }\n");

        out.append("}\n");
        return out.toString();
    }

    /** A successor of P{@code index} (init migrate is refused beside owned objects, JSC1334): a plain action and the adoption. */
    private String migrating(int index) {
        out.append("""
                jsc 1
                package t.gen3

                import contract { P%d } from "./P%d.jsc"
                import { take, length } from "std/bytes"
                import { div } from "std/math"

                fn chkA(z: Int): Int {
                  require(z != 3, "fA")
                  return z + 1
                }
                fn chkB(z: Int): Int {
                  require(z > -5, "fB")
                  return z - 1
                }
                fn ignore(a: Int, b: Int): Int = 42
                fn first(a: Int, b: Int): Int = a
                fn pick(k: Bool, a: Int, b: Int): Int = k ? a : b

                contract M%d {
                  params { previous: Hash, gov: Credential }
                  state { owner: Key, n: Int, flag: Bool }

                  init() {
                    return { owner: caller, n: 0, flag: false }
                  }
                """.formatted(index, index, index));
        payMode = "pay";
        out.append("\n  action a0(").append(ARGS).append(") open {\n");
        String v = m3body("    ", "n", "|", "flag");
        out.append("    return { ...state, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
        // A withdrawal: its body sends to the handler's to (a negative amount refuses with #send:).
        payMode = "send";
        out.append("\n  withdraw w(amount: Int, to: Key, ").append(ARGS).append(") authorized params.gov {\n");
        v = m3body("    ");
        out.append("    send(wallet(to), Value.lovelace(amount + ").append(v).append(" * 0))\n  }\n");
        // The adoption: the prior state's fields read (a checked input, #old:).
        payMode = "none";
        out.append("\n  init migrate from params.previous(old: P").append(index).append(".State, ").append(ARGS).append(") {\n");
        v = m3body("    ", "old.n", "|", "old.flag");
        out.append("    return { owner: old.owner, n: ").append(v).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
        out.append("}\n");
        return out.toString();
    }

    /** A constructor arm: its name, then its terms, each a Bool over the fields it names ("term|field,field"). */
    private record Arm(String ctor, List<String> terms) {}

    private static Arm arm(String ctor, String... terms) {
        return new Arm(ctor, List.of(terms));
    }

    private static final List<Arm> CERT_ARMS = List.of(
            arm("RegStaking", "credential == params.gov|credential", "(deposit ?? <S>) / <D> == <S>|deposit", "deposit != None|deposit"),
            arm("UnRegStaking", "credential != params.gov|credential", "match refund { Some(rf) => rf > <S>, None => <B> }|refund"),
            arm("DelegStaking", "credential == params.gov|credential", "delegatesOnlyTo(cert, params.pool)|",
                    "match delegatee { Stake { poolId } => poolId == params.pool, Vote { dRep } => match dRep { DRepCredential { credential } => credential == params.gov, AlwaysAbstain => <B>, AlwaysNoConfidence => <B> }, StakeVote { poolId, dRep } => poolId != params.pool || match dRep { DRepCredential => <B>, _ => <B> } }|delegatee"),
            arm("RegDeleg", "deposit / <D> > <S>|deposit", "match delegatee { Stake => <B>, _ => <B> }|delegatee"),
            arm("RegDRep", "deposit > <S>|deposit", "isDRepLifecycle(cert)|"),
            arm("UpdateDRep", "credential == params.gov|credential"),
            arm("UnRegDRep", "refund >= <S>|refund", "!isRegistration(cert)|"),
            arm("PoolRegister", "poolId == params.pool|poolId", "poolVfr != params.pool|poolVfr"),
            arm("PoolRetire", "pubKeyHash == params.pool|pubKeyHash", "<S> / epoch > <S>|epoch"),
            arm("AuthHotCommittee", "cold == hot|cold,hot", "hot == params.gov|hot"),
            arm("ResignColdCommittee", "cold != params.gov|cold"));

    private static final List<Arm> VOTER_ARMS = List.of(
            arm("CommitteeVoter", "credential == params.gov|credential", "<B>|"),
            arm("DRepVoter", "credential != params.gov|credential", "<B>|"),
            arm("StakePoolVoter", "pubKeyHash == params.pool|pubKeyHash", "<B>|"));

    private static final List<Arm> VOTE_ARMS = List.of(arm("VoteNo", "<B>|"), arm("VoteYes", "<B>|"), arm("Abstain", "<B>|"));

    private static final List<Arm> ACTION_ARMS = List.of(
            arm("ParameterChange", "constitutionScript != None|constitutionScript", "match id { Some(a) => a.govActionIx > <S>, None => <B> }|id"),
            arm("HardForkInitiation", "protocolVersion.major / <D> > <S>|protocolVersion", "protocolVersion.minor >= <S>|protocolVersion",
                    "match id { None => <B>, _ => <B> }|id"),
            arm("TreasuryWithdrawals", "(withdrawals.get(params.gov) ?? <S>) > <S>|withdrawals", "withdrawals.has(params.gov)|withdrawals",
                    "withdrawals.any((k, v) => k == params.gov && v > <S>)|withdrawals", "withdrawals.all((k, v) => v / <D> > <S>)|withdrawals",
                    "withdrawals.fold(0, (acc, k, v) => acc + v / <D>) <= <S>|withdrawals", "withdrawals.size <= <S>|withdrawals",
                    "withdrawals.isEmpty|withdrawals", "withdrawals.keys.length > <S>|withdrawals"),
            arm("NoConfidence", "match id { None => <B>, Some(a) => a.govActionIx == <S> }|id", "recent(ids(id), <S>)|id"),
            arm("UpdateCommittee", "removedMembers.contains(params.gov)|removedMembers", "removedMembers.any(m => m == params.gov)|removedMembers",
                    "addedMembers.all((k, v) => <S> / v >= 0)|addedMembers", "newQuorum.numerator * <S> > newQuorum.denominator|newQuorum",
                    "(addedMembers.get(params.gov) ?? 0) > <S>|addedMembers", "recent(ids(id), <S>)|id"),
            arm("NewConstitution", "constitution.script == None|constitution", "recent(ids(id), <S>)|id"),
            arm("InfoAction", "<B>|"));

    /**
     * A match over {@code subject}: a random proper subset of the arms (all of them, without a wildcard, for a small sum),
     * in a random order, each binding only the fields its terms read, one or two terms joined by && or ||.
     */
    private String arms(String subject, List<Arm> all) {
        var order = new ArrayList<>(all);
        java.util.Collections.shuffle(order, r);
        boolean every = all.size() <= 3 && r.nextBoolean();
        int n = every ? all.size() : 1 + r.nextInt(Math.min(all.size() - 1, 5));
        var out = new ArrayList<String>();
        for (Arm a : order.subList(0, n)) {
            // DelegStaking's delegatee term binds a credential of its own: alone in its arm.
            int k = a.terms().size() > 1 && !a.ctor().equals("DelegStaking") && r.nextBoolean() ? 2 : 1;
            var terms = new ArrayList<>(a.terms());
            java.util.Collections.shuffle(terms, r);
            var fields = new java.util.LinkedHashSet<String>();
            var body = new ArrayList<String>();
            for (String t : terms.subList(0, k)) {
                // The fields after the last "|" (a term may hold "||").
                int bar = t.lastIndexOf('|');
                body.add(fill(t.substring(0, bar)));
                for (String f : t.substring(bar + 1).split(",")) if (!f.isEmpty()) fields.add(f);
            }
            String pattern = fields.isEmpty() ? a.ctor() : a.ctor() + " { " + String.join(", ", fields) + " }";
            out.add(pattern + " => " + String.join(r.nextBoolean() ? " && " : " || ", body));
        }
        if (!every) out.add("_ => " + bool());
        return "match " + subject + " { " + String.join(", ", out) + " }";
    }

    private String pickOf(List<String> options) {
        return options.get(r.nextInt(options.size()));
    }

    /** A term's placeholders filled: {@code <S>} a small Int, {@code <D>} a divisor (maybe 0), {@code <B>} a Bool. */
    private String fill(String term) {
        var sb = new StringBuilder();
        int i = 0;
        while (i < term.length()) {
            if (term.startsWith("<S>", i)) {
                sb.append(small());
                i += 3;
            } else if (term.startsWith("<D>", i)) {
                sb.append(divisor());
                i += 3;
            } else if (term.startsWith("<B>", i)) {
                sb.append(bool());
                i += 3;
            } else {
                sb.append(term.charAt(i++));
            }
        }
        return sb.toString();
    }

    private String small() {
        return String.valueOf(r.nextInt(9) - 2);
    }

    private String divisor() {
        return String.valueOf(r.nextInt(4) - 1);   // -1, 0 (a division by zero refuses), 1, 2
    }

    private String bool() {
        return r.nextBoolean() ? "true" : "false";
    }

    private String msg() {
        return "r" + (++message);
    }

    private String fresh(String base) {
        return base + (++counter);
    }

    /** Reads of the consts declared since {@code mark} that nothing read yet, each in a random position. */
    private String uses(int mark) {
        var s = new StringBuilder();
        for (int i = mark; i < scope.size(); i++) {
            Name n = scope.get(i);
            if (n.read) continue;
            n.read = true;
            String v = n.bool ? "(" + n.name + " ? 1 : 0)" : n.name;
            s.append(" + ").append(switch (r.nextInt(5)) {
                case 0 -> v;                                    // strict
                case 1 -> "(c ? " + v + " : 0)";                // only in a lazy arm
                case 2 -> "ignore(x, " + v + ")";               // only as an unused parameter
                case 3 -> "(x == 0 ? 4 : " + v + ") + ignore(y, " + v + ")";   // lazy and unused (C1)
                default -> "first(" + v + ", " + v + ")";       // many
            });
        }
        return s.toString();
    }

    private void pop(int mark) {
        while (scope.size() > mark) scope.remove(scope.size() - 1);
    }

    private void stmt(String ind, int depth) {
        if (m2 && r.nextInt(5) < 2) {
            m2stmt(ind);
            return;
        }
        int k = r.nextInt(depth > 0 ? 9 : 4);
        switch (k) {
            case 0, 1 -> {
                boolean bool = r.nextInt(4) == 0;
                String name = fresh("v");
                String value = bool ? boolExpr(2) : intExpr(2);
                out.append(ind).append("const ").append(name).append(" = ").append(value).append("\n");
                scope.add(new Name(name, bool, false));
            }
            case 2 -> out.append(ind).append("require(").append(boolExpr(2)).append(", \"").append(msg()).append("\")\n");
            case 3 -> payStmt(ind, intExpr(2));
            case 4, 5 -> {
                out.append(ind).append("if ").append(boolExpr(2)).append(" {\n");
                block(ind + "  ", depth - 1);
                if (r.nextBoolean()) {
                    out.append(ind).append("} else if ").append(boolExpr(2)).append(" {\n");
                    block(ind + "  ", depth - 1);
                }
                if (r.nextBoolean()) {
                    out.append(ind).append("} else {\n");
                    block(ind + "  ", depth - 1);
                }
                out.append(ind).append("}\n");
            }
            case 6 -> {
                String i = fresh("i");
                boolean list = r.nextBoolean();
                out.append(ind).append("for (const ").append(i).append(" of ")
                        .append(list ? "[" + intExpr(1) + ", " + intExpr(1) + "]" : "range(" + (r.nextInt(3) - 1) + ", " + r.nextInt(4) + ")")
                        .append(") {\n");
                int mark = scope.size();
                scope.add(new Name(i, false, false));
                String inner = ind + "  ";
                if (r.nextBoolean()) payStmt(inner, i + " + " + intExpr(1));
                else out.append(inner).append("require(chkA(").append(i).append(") != ").append(r.nextInt(6)).append(", \"").append(msg()).append("\")\n");
                scope.get(mark).read = true;
                block(inner, depth - 1);
                pop(mark);
                out.append(ind).append("}\n");
            }
            default -> {
                String s = fresh("s");
                out.append(ind).append("match (").append(boolExpr(1)).append(" ? Some(").append(intExpr(1)).append(") : None) {\n");
                out.append(ind).append("  Some(").append(s).append(") => {\n");
                int mark = scope.size();
                scope.add(new Name(s, false, false));
                out.append(ind).append("    require(").append(s).append(" != ").append(r.nextInt(5)).append(" || ").append(boolExpr(1))
                        .append(", \"").append(msg()).append("\")\n");
                scope.get(mark).read = true;
                block(ind + "    ", depth - 1);
                pop(mark);
                out.append(ind).append("  }\n").append(ind).append("  None => {\n");
                block(ind + "    ", depth - 1);
                out.append(ind).append("  }\n").append(ind).append("}\n");
            }
        }
    }

    /** An M2 statement: a map or value const (read at once, so no check of it is left unread), an effect, or a check. */
    private void m2stmt(String ind) {
        switch (r.nextInt(7)) {
            case 0 -> {
                String name = fresh("tm");
                out.append(ind).append("const ").append(name).append(": Map<Bytes, Int> = ").append(mapExpr(2)).append("\n");
                out.append(ind).append("require(").append(name).append(".size >= 0, \"").append(msg()).append("\")\n");
            }
            case 1 -> {
                String name = fresh("u");
                out.append(ind).append("const ").append(name).append(" = ").append(valueExpr(2)).append("\n");
                out.append(ind).append("require(").append(name).append(".lovelace != 7777777, \"").append(msg()).append("\")\n");
            }
            case 2 -> out.append(ind).append("emit(Ev { i: ").append(intExpr(2)).append(" })\n");
            case 3 -> out.append(ind).append(r.nextBoolean() ? "mint(" : "burn(").append(bytesExpr()).append(", ").append(intExpr(1)).append(")\n");
            case 4 -> out.append(ind).append("send(wallet(owner), ").append(r.nextBoolean() ? "Value.lovelace(" + intExpr(1) + ")" : valueExpr(2)).append(")\n");
            default -> out.append(ind).append("require(").append(m2bool(2)).append(", \"").append(msg()).append("\")\n");
        }
    }

    /** Map keys of every length (the canonical order puts a shorter key first), and now and then one over 64 bytes. */
    private static final String[] KEYS = {"#", "#00", "#01", "#ff", "#0001", "#00ff", "#0100", "#ff00", "#000000", "#0102030405060708"};

    private String bytesExpr() {
        int k = r.nextInt(12);
        if (k < 4 && !inView) return "k";
        if (k == 11) return "#" + "ab".repeat(65);
        return KEYS[r.nextInt(KEYS.length)];
    }

    private String mapExpr(int d) {
        Name base = maps.get(r.nextInt(maps.size()));
        String m = base.name;
        int ops = d <= 0 ? 0 : r.nextInt(3);
        for (int i = 0; i < ops; i++) {
            m = r.nextInt(3) == 0 ? m + ".delete(" + bytesExpr() + ")" : m + ".set(" + bytesExpr() + ", " + intExpr(1) + ")";
        }
        return m;
    }

    /** A policy: the state's, or (outside views) the contract's own. */
    private String policy() {
        return inView || r.nextBoolean() ? "pol" : "funds.policy";
    }

    private String valueExpr(int d) {
        if (d <= 0 || r.nextInt(10) < 3) {
            return switch (r.nextInt(5)) {
                case 0 -> "Value.none()";
                case 1 -> "Value.lovelace(" + intAtom() + ")";
                case 2 -> inView ? "Value.none()" : "funds.held";
                default -> values.get(r.nextInt(values.size())).name;
            };
        }
        int e = d - 1;
        return switch (r.nextInt(7)) {
            case 0 -> "(" + valueExpr(e) + " + " + valueExpr(e) + ")";
            case 1 -> "(" + valueExpr(e) + " - " + valueExpr(e) + ")";
            case 2 -> "scale(" + intAtom() + ", " + valueExpr(e) + ")";
            case 3 -> "withoutLovelace(" + valueExpr(e) + ")";
            case 4 -> "Value.asset(" + policy() + ", " + bytesExpr() + ", " + intExpr(e) + ")";
            case 5 -> "Value.lovelace(" + intExpr(e) + ")";
            default -> "(" + boolExpr(e) + " ? " + valueExpr(e) + " : " + valueExpr(e) + ")";
        };
    }

    /** An Int from maps and values (M2). */
    private String m2int(int d) {
        int e = Math.max(0, d - 1);
        return switch (r.nextInt(7)) {
            case 0 -> "(" + mapExpr(e) + ".get(" + bytesExpr() + ") ?? " + intExpr(e) + ")";
            case 1 -> mapExpr(e) + ".size";
            case 2 -> {
                String a = fresh("a"), kk = fresh("kk"), vv = fresh("vv");
                yield mapExpr(e) + ".fold(" + intAtom() + ", (" + a + ", " + kk + ", " + vv + ") => " + a + " + " + vv + " / " + intAtom() + ")";
            }
            case 3 -> valueExpr(e) + ".lovelace";
            case 4 -> valueExpr(e) + ".of(" + policy() + ", " + bytesExpr() + ")";
            case 5 -> mapExpr(e) + ".values.sum()";
            default -> mapExpr(e) + ".keys.length";
        };
    }

    /** A Bool from maps and values (M2). */
    private String m2bool(int d) {
        int e = Math.max(0, d - 1);
        return switch (r.nextInt(8)) {
            case 0 -> mapExpr(e) + ".has(" + bytesExpr() + ")";
            case 1 -> {
                String kk = fresh("kk"), vv = fresh("vv");
                yield mapExpr(e) + ".any((" + kk + ", " + vv + ") => " + vv + " > " + intAtom() + ")";
            }
            case 2 -> {
                String kk = fresh("kk"), vv = fresh("vv");
                yield mapExpr(e) + ".all((" + kk + ", " + vv + ") => " + vv + " / " + intAtom() + " >= 0)";
            }
            case 3 -> mapExpr(e) + ".isEmpty";
            case 4 -> valueExpr(e) + ".covers(" + valueExpr(e) + ")";
            case 5 -> "isEmpty(" + valueExpr(e) + ")";
            case 6 -> "(" + valueExpr(e) + " == " + valueExpr(e) + ")";
            default -> "(" + mapExpr(e) + " == " + mapExpr(e) + ")";
        };
    }

    /** A block's statements; its consts are read before it ends. */
    private void block(String ind, int depth) {
        int mark = scope.size();
        int n = r.nextInt(3);
        for (int i = 0; i < n; i++) stmt(ind, depth);
        String uses = uses(mark);
        if (!uses.isEmpty()) out.append(ind).append("require(0").append(uses).append(" != 7777777, \"").append(msg()).append("\")\n");
        pop(mark);
    }

    private String name(boolean bool) {
        var ns = scope.stream().filter(n -> n.bool == bool).toList();
        Name n = ns.get(r.nextInt(ns.size()));
        n.read = true;
        return n.name;
    }

    private String intAtom() {
        return switch (r.nextInt(5)) {
            case 0 -> String.valueOf(r.nextInt(7) - 2);
            case 1 -> "(x - " + r.nextInt(4) + ")";
            default -> name(false);
        };
    }

    private String intExpr(int d) {
        if (d <= 0 || r.nextInt(10) < 2) return intAtom();
        int e = d - 1;
        if (m2 && r.nextInt(6) == 0) return m2int(e);
        return switch (r.nextInt(19)) {
            case 0 -> "chkA(" + intExpr(e) + ")";
            case 1 -> "chkB(" + intExpr(e) + ")";
            case 2 -> "(" + intExpr(e) + " / " + intAtom() + ")";
            case 3 -> "(" + intExpr(e) + " % " + intAtom() + ")";
            case 4 -> "first(" + intExpr(e) + ", " + intExpr(e) + ")";
            case 5 -> "ignore(" + intExpr(e) + ", " + intExpr(e) + ")";
            case 6 -> "(" + intExpr(e) + " + " + intExpr(e) + ")";
            case 7 -> "(" + intExpr(e) + " - " + intExpr(e) + ")";
            case 8 -> "(" + intExpr(e) + " * " + intExpr(e) + ")";
            case 9 -> "(" + boolExpr(e) + " ? " + intExpr(e) + " : " + intExpr(e) + ")";
            case 10 -> "(if " + boolExpr(e) + " { " + intExpr(e) + " } else { " + intExpr(e) + " })";
            case 11 -> "[" + intExpr(e) + ", " + intExpr(e) + "].length";
            case 12 -> "[" + intExpr(e) + ", " + intExpr(e) + "].sum()";
            case 13 -> "([" + intExpr(e) + "].head ?? " + intExpr(e) + ")";
            case 14 -> {
                String acc = fresh("acc"), i = fresh("j");
                String init = intExpr(e), b = intExpr(e);
                yield "range(0, " + r.nextInt(4) + ").fold(" + init + ", (" + acc + ", " + i + ") => " + acc + " + chkB(" + i + " - " + b + "))";
            }
            case 15 -> {
                String v = fresh("w");
                String a = intExpr(e), b = intExpr(e);
                yield "[" + a + ", " + b + "].map(" + v + " => " + v + " / " + intAtom() + ").sum()";
            }
            case 16 -> "((" + boolExpr(e) + " ? Some(" + intExpr(e) + ") : None) ?? " + intExpr(e) + ")";
            case 17 -> "div(" + intExpr(e) + ", " + intExpr(e) + ")";
            default -> "length(take(#0102, " + intExpr(e) + "))";
        };
    }

    private String boolExpr(int d) {
        if (d <= 0 || r.nextInt(10) < 2) {
            return switch (r.nextInt(4)) {
                case 0 -> r.nextBoolean() ? "true" : "false";
                default -> name(true);
            };
        }
        int e = d - 1;
        if (m2 && r.nextInt(5) == 0) return m2bool(e);
        return switch (r.nextInt(12)) {
            case 0 -> "(" + intExpr(e) + " < " + intExpr(e) + ")";
            case 1 -> "(" + intExpr(e) + " > " + intExpr(e) + ")";
            case 2 -> "(" + intExpr(e) + " <= " + intExpr(e) + ")";
            case 3 -> "(" + intExpr(e) + " >= " + intExpr(e) + ")";
            case 4 -> "(" + intExpr(e) + " == " + intExpr(e) + ")";
            case 5 -> "(" + intExpr(e) + " != " + intExpr(e) + ")";
            case 6 -> "(" + boolExpr(e) + " && " + boolExpr(e) + ")";
            case 7 -> "(" + boolExpr(e) + " || " + boolExpr(e) + ")";
            case 8 -> "!" + boolExpr(e);
            case 9 -> {
                String v = fresh("w");
                String a = intExpr(e), b = intExpr(e);
                yield "[" + a + ", " + b + "].any(" + v + " => " + v + " / " + intAtom() + " > 0)";
            }
            case 10 -> "(pick(" + boolExpr(e) + ", " + intExpr(e) + ", " + intExpr(e) + ") > 0)";
            default -> name(true);
        };
    }
}
