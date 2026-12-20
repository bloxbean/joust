package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.ScriptHandOff;
import org.julclang.state.processor.AikenCheckIds;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D10/I7, "no surviving mutant", for the M1 contracts' Aiken validators. Each mutant is the kept generated
 * project ({@code build/aiken/project-<random>}, the one the processor built) with one check switched off, rebuilt with the pinned
 * compiler in a temporary copy:
 * <ul>
 *   <li><b>conjunct</b>: one validator check switched off where it is computed (its forced {@code let ok__N = <check>}
 *       becomes {@code = True}): every check of ValidatorGenerator's recorded list the generator emitted as a check, named
 *       by its identifier ({@code Vault spend:Close allocated:in+received}; {@link AikenCheckIds}), and the spend
 *       dispatch's kind test ({@code if instance.is_instance_token(id)} becomes {@code if True}). The arm's other
 *       recorded checks are its bindings ({@code ownInput}, {@code instanceId}, {@code inlineDatum}, {@code uniqueOutput},
 *       {@code run:*}, {@code payouts:result}: an {@code expect} or a failing {@code let}), not mutated here;</li>
 *   <li><b>support</b>: one check inside the support library ({@code lib/joust/{context,instance,payout,time}.ak}, #234
 *       review D1, C7): every conjunct of an {@code and { … }}, every operand of an {@code &&}, each branch of a
 *       conjunct {@code if}, a {@code when} arm's condition, the condition of an {@code if} comparing (==) inside a check,
 *       and a one-expression check's body, each replaced by {@code True}; and a few rewrites that weaken a check rather
 *       than drop it ({@link #REWRITES}, {@link #OWED}: a sum taken as one term, {@code ==} as {@code >=}, an exact list
 *       pattern as a prefix);</li>
 *   <li><b>require</b>: one {@code require} (or generated check, {@code #pay}, {@code #key}, …) of the emitted transitions
 *       whose condition is replaced by {@code True}.</li>
 * </ul>
 * The contract's scenarios ({@link Scenarios}: the copied tests, {@link M1VectorsAikenTest}, {@link M1RefusalsAikenTest}
 * and, for the test-only {@code Probe}, {@link ProbeAikenTest}) then run with the mutant as the Aiken leg. The mutant is
 * killed only by a verdict that differs from the JuLC validator's on that contract (#234 review C6). A scenario that
 * fails without one, or a contract none of whose transactions reached the legs, fails this test separately: it is a
 * broken run, not a kill. A mutant that survives fails this test unless it is listed in {@link #EQUIVALENT} with the
 * reason it cannot change a verdict on a ledger. In a traced run (-Pjoust.traces) the mutants are the traced validators
 * built at the traced level ({@code -t compact}), as the legs they replace (#234 review C3).
 * {@code -PaikenMutants=false} leaves this test out of a quick run.
 */
@Order(Integer.MAX_VALUE)
class AikenMutationTest {

    static final Path PROJECT = AikenLegs.keptProject();
    static final String PKG = "org.julclang.state.examples.dsl";

    /**
     * Mutants that cannot change a verdict on any transaction a ledger can hold, by the pattern of their id, with the
     * reason. Each was found by this test and checked by hand against the validator and the JuLC one.
     */
    static final List<Map.Entry<Pattern, String>> EQUIVALENT = List.of(
            Map.entry(Pattern.compile("(Counter2|Vectors|Guards|Branches) mint:CreateInstance datumFits"),
                    "the init takes no argument: its state is fixed but for the caller, which context.verify binds to a required"
                            + " signer (a 28-byte key hash on any ledger), so the initial datum is under 50 bytes, far under the limit"
                            + " (128 or 512); the inits with unbounded arguments are killed (M1RefusalsAikenTest), and on actions"
                            + " datum_fits is (ProbeAikenTest)"),
            Map.entry(Pattern.compile("\\w+ require \"#pay:[^\"]*\"( #\\d+)?"),
                    "a generated #pay check refuses a negative amount, which the call then adds as a payout (only 0 is skipped);"
                            + " the arm's payout.paid refuses every payout that is not positive (as the JuLC validator's"
                            + " payoutsTagged does), so whatever the #pay check refuses, paid refuses too"),
            Map.entry(Pattern.compile("(Counter2|Pledges|Vectors|Vault|Escrow|Oracle) spend:(Close|Distribute|Release|Refund) "
                            + Pattern.quote("allocated:in+received")),
                    "implied on this arm by the arm's own context.verify (ctx.balance == in_lovelace, and ctx.received == 0: a"
                            + " destroy is not payable), since every M1 destroy pays exactly ctx.balance in total (one pay(_, balance);"
                            + " Pledges: the shares' parts and the remainder, or balance): no transaction separates the mutant from"
                            + " the validator. The emitted check is decided on Probe spend:Split (1 lovelace unallocated), and each"
                            + " of those two verify conjuncts alone on Probe (ProbeAikenTest)"),
            Map.entry(Pattern.compile(Pattern.quote("payout.paid: p.lovelace > 0")),
                    "the transitions never return a payout that is not positive: pay skips 0 and #pay refuses a negative amount"),
            Map.entry(Pattern.compile(Pattern.quote("payout.paid: bytearray.length(p.to) == 28")),
                    "a payout's key is checked to be 28 bytes where it enters (Key at the redeemer and datum boundary, asKey), and"
                            + " on a ledger no output pays a key hash of another length, so received is 0 < owed for such a key"),
            Map.entry(Pattern.compile(Pattern.quote("instance.id_of: quantity == 1 -> quantity >= 1")),
                    "the thread token is minted once, with quantity 1 (mints_exactly_one): no UTxO holds 2 of it on a ledger"),
            Map.entry(Pattern.compile(Pattern.quote("instance.only_burns: q == -1 -> q < 0")),
                    "every token under the policy has a supply of 1 (mints_exactly_one), so the ledger lets a transaction burn"
                            + " -1 of it at most"),
            Map.entry(Pattern.compile(Pattern.quote("instance.unique_output_with: [output] -> [output, ..]")),
                    "two outputs carrying the thread token would hold 2 of a token whose supply is 1"),
            Map.entry(Pattern.compile("bytes\\.byte_at: guard .*"),
                    "builtin.index_bytearray refuses the same indices: i < 0 or i >= the length (and a byte string on a ledger is"
                            + " far under 2^31 bytes, so i >= 2^31 is past its end); the guard only names the refusal, which the traced"
                            + " runs compare (I8), and Vectors' at() vectors take each refused index (-1, the length, 2^31)"),
            Map.entry(Pattern.compile(Pattern.quote("instance.mints_exactly_one: dict.to_pairs(assets.tokens(mint, policy)) == [Pair(id, 1)]"
                    + " -> dict.keys(assets.tokens(mint, policy)) == [id]")),
                    "the mint arm's unique_output_with and exact_value put exactly 1 of the id in the outputs, in one output; the id is"
                            + " blake2b of the seed the create spends, so no input holds it, and the ledger's balance (mint = outputs -"
                            + " inputs) leaves a quantity of 1 the only one a transaction can carry"),
            Map.entry(Pattern.compile(Pattern.quote("instance.is_instance_token: bytearray.length(id) == 32 -> bytearray.length(id) >= 30")),
                    "the policy mints only 32-byte instance names (the mint arm), and an M1 contract has no other kind: no token of"
                            + " 30 or 31 bytes can exist under the policy on a ledger"),

            // ---- ADR-0026 M2: the toolchain contracts (AikenLegRun) and the M2 support modules
            Map.entry(Pattern.compile("(StdBytes|Pot|Ratio|StashReader|Tipper|Stall|Kiosk|Inbox|Tips) mint:CreateInstance datumFits .*"),
                    "the init takes no argument and reads no params into its state: the state is fixed but for the caller (a"
                            + " 28-byte required signer), so the initial datum is under 100 bytes, far under the limit (128 to 1024)"),
            Map.entry(Pattern.compile("(Coins|Wards) mint:CreateInstance datumFits .*"),
                    "the init's arguments are bounded: an Address is a checked input (28-byte hashes, no pointer: address_ok), a"
                            + " Credential too, the caller a 28-byte signer and Coins' label blake2b_224: the datum is under 200 bytes,"
                            + " under 512. Stash, whose initial state holds its params' Value, is killed (a 24-policy params vector)"),
            Map.entry(Pattern.compile(Pattern.quote("Ratio mint:CreateInstance invariant:ratio [transitions.invariant__ratio(initial)]")),
                    "the initial state is fixed, {total: 0, count: 1}, and 0 / 1 >= 0"),
            Map.entry(Pattern.compile("\\w+ require \"#funds:[^\"]*\" .*"),
                    "a #funds check (accepted == received) duplicates the settle's accepted_ok, which every arm of an asset-aware"
                            + " contract runs on the same two values (the method's accepted total and the transaction's assets in)"),
            Map.entry(Pattern.compile("(Coins|Dex|Tipper|Wards) require \"#accept:[^\"]*\" .*"),
                    "an #accept check (no lovelace, positive quantities, no reserved own name) is the settle's"
                            + " method_value(accepted, policy, 1) on the sum of the accepts, which every arm runs; each of these"
                            + " actions accepts one value, or (Coins.lodge) two parts of one asset that are non-negative once n > 0"
                            + " (\"lodge something\"), so no part the sum hides can be refused alone"),
            Map.entry(Pattern.compile("(Coins|Dex|Tipper|Tips|Wards) require \"#send:[^\"]*\" \\[jvalue\\.sendable\\(j__v\\d+, funds\\.policy\\)\\]"),
                    "a #send's sendable (positive quantities, no reserved own name) is the settle's per-send"
                            + " method_value(s.value, policy, 0) in sends_total, which refuses a negative quantity and a reserved own"
                            + " name; a canonical value holds no zero quantity, so the two agree on every value"),
            Map.entry(Pattern.compile("(Coins|Wards) require \"#send:[^\"]*\" \\[(jvalue\\.sendable\\(j__v\\d+, funds\\.policy\\) && )?"
                            + "jaddr\\.not_own_script\\(j__to\\d+, funds\\.policy\\)\\]"),
                    "sendable as above; not_own_script duplicates send_matches' fresh, which refuses a send to a script an input"
                            + " of the transaction sits at, and the own state input sits at the own script"),
            Map.entry(Pattern.compile("Coins require \"#mint:spend1\\.2\" .*"),
                    "redeem's mint(label, 1): the quantity is the constant 1 and label is 28 bytes (blake2b_224), so mintable"),
            Map.entry(Pattern.compile("(Coins require \"#mint:spend0\\.1\"|Coins require \"lodge something\"|Dex require \"#mint:spend0\\.1\""
                            + "|Dex require \"deposit too small\") .*"),
                    "mutual masks: lodge's \"lodge something\" (n > 0) and its mint(label, n)'s n > 0 refuse the same calls, as"
                            + " addLiquidity's \"deposit too small\" (minted > 0) and its mint(lpName, minted); the names are 28 bytes"
                            + " (blake2b_224), so mintable. Removing either check leaves the other to refuse"),
            Map.entry(Pattern.compile("(Coins require \"#mint:spend1\\.1\"|Dex require \"#mint:spend1\\.1\") .*"),
                    "redeem's burn(label, n + 1) and removeLiquidity's burn(lpName, lp): the quantity is positive once \"bad"
                            + " amount\" (n > 0) or \"bad LP amount\" (lp > 0) holds, and the names are 28 bytes"),
            Map.entry(Pattern.compile(Pattern.quote("Dex require \"bad LP amount\" [(lp > 0) && (lp <= state.lp_supply)]")),
                    "lp <= 0 is refused by the burn's lp > 0 (#mint), and lp > lp_supply cannot be supplied: LP tokens are minted"
                            + " only by addLiquidity, which adds them to lp_supply (the burn and the accept need lp of them); with"
                            + " lp_supply 0 the division by lp_supply fails"),
            Map.entry(Pattern.compile(Pattern.quote("Dex require \"add both ADA and tokens\" [(ctx.received > 0) && (token_in > 0)]")),
                    "received is never negative; with received 0 or token_in 0 the LP minted is 0 (received when the pool is"
                            + " empty, else a min with a zero term) and \"deposit too small\" refuses; a negative token_in is refused"
                            + " by the accept's positive quantity (the settle's method_value mode 1)"),
            Map.entry(Pattern.compile(Pattern.quote("Coins require \"not enough held\" [j__v13]")),
                    "redeem sends tokens(policy, name, n) from the state's held assets: with n > 0 (\"bad amount\") a held"
                            + " quantity under n makes the continuing value negative, which holds_exactly never matches (a ledger"
                            + " value has no negative quantity)"),
            Map.entry(Pattern.compile("Coins require \"(scale|withoutLovelace|isEmpty|covers)\" .*"),
                    "identities of the value library on a 28-byte policy (probe's check__key runs first, and is killed): scale,"
                            + " withoutLovelace and isEmpty of tokens(policy, name, n) + lovelace(n) hold for every n, and v covers"
                            + " none for every v; a name over 32 bytes or a quantity out of range fails in the value builtins on"
                            + " both validators before the requires"),
            Map.entry(Pattern.compile("(Coins require \"#input:spend[01]\\.0\"|Wards require \"#input:spend3\\.0\") \\[check__key\\(policy\\)\\]"),
                    "lodge's, redeem's and pair's policy is used only in a value the transaction must hold (lodge and pair: the"
                            + " accepted value equals the assets in; redeem: the held assets cover it): a ledger value's policies are"
                            + " lovelace's or 28 bytes, so another length is refused there (probe's, read back into the state, is"
                            + " killed)"),
            Map.entry(Pattern.compile("(Tipper require \"#input:spend1\\.0\" \\[check__key\\(to\\)\\]"
                            + "|Treasury require \"#input:spend1\\.0\" \\[check__key\\(to\\)\\])"),
                    "refund sends to wallet(to) and pay pays to, both a positive amount (\"refund out of range\", \"amount out of"
                            + " range\"): no output on a ledger is at a key hash of another length than 28, so the send or payout is"
                            + " unmatched (as payout.paid's length check, M1). Treasury.close's to, paid 0 when the balance is 0, is"
                            + " killed"),
            Map.entry(Pattern.compile(Pattern.quote("Tipper require \"#send:spend1.1\" [jvalue.sendable(j__v9, funds.policy)]")
                    + "|" + Pattern.quote("Tipper require \"#send:spend1.2\" [jvalue.sendable(j__v12, funds.policy)]")),
                    "lovelace only, positive (amount > 0, or 2 ADA): sendable holds"),
            Map.entry(Pattern.compile("(Tipper|Stall) require \"#deposit:spend0\\.1\" .*"),
                    "the deposited value is positive lovelace (Tipper: amount > 0, plus the received assets, positive on a"
                            + " ledger; Stall: fee >= 200, as below), so depositable holds"),
            Map.entry(Pattern.compile(Pattern.quote("Stall require \"the fee rounds to zero\" [fee >= 1]")),
                    "the init refuses feeBps outside (0, 10000) (killed), and the price is at least 2 ADA: fee = price * feeBps /"
                            + " 10000 >= 200"),
            Map.entry(Pattern.compile(Pattern.quote("Treasury require \"not enough funds\" [amount <= ctx.balance]")),
                    "balance is the state UTxO's lovelace (pay is not payable): paying more leaves the continuing output under"
                            + " min ADA (continues_value), so the arm refuses it anyway"),
            Map.entry(Pattern.compile("(Crowdfund spend:(Claim|Close)|Kiosk spend:Close|Treasury spend:Close|Council spend:Close) "
                            + Pattern.quote("allocated:in+received") + " .*"),
                    "as M1's destroys: context.verify binds ctx.balance to in_lovelace and ctx.received to 0, and each of these"
                            + " destroys pays exactly balance (one pay(_, balance))"),
            Map.entry(Pattern.compile("(Council spend:(SetMembers|Stamp)|Treasury spend:(Rotate|Freeze)) paid .*"),
                    "the action pays nothing: its payouts are always [], and paid of [] is True"),
            Map.entry(Pattern.compile("(Treasury mint:CreateInstance invariant:reachable|Treasury spend:Rotate invariant:reachable"
                            + "|Council mint:CreateInstance invariant:someone|Council spend:SetMembers invariant:someone) .*"),
                    "implied by the quorum shape checked on the same state (auth.quorum_well_formed: 1 <= threshold <= the"
                            + " number of keys), which is killed on these arms"),
            Map.entry(Pattern.compile("(Treasury spend:(Fund|Pay|Freeze) (invariant:reachable|quorumShape:council)"
                            + "|Council spend:(Spend|Stamp|Audit) (invariant:someone|quorumShape:members)) .*"),
                    "the action leaves the quorum's keys and threshold unchanged, so the shape and the invariant hold by"
                            + " induction: checked where they are made (the init, Rotate, SetMembers: killed)"),
            Map.entry(Pattern.compile("Council spend:(Stamp|SetMembers|Audit) invariant:withinCap .*"),
                    "stamp and setMembers leave spent unchanged (it held on the input, by induction from the init, killed); audit"
                            + " sets spent to 0, and 0 <= cap held at the init (spent 0 there) and the params never change"),
            Map.entry(Pattern.compile("(Council require \"#input:mint0\\.1\" \\[check__list__key\\(members\\)\\]"
                            + "|Council require \"#input:spend1\\.0\" \\[check__list__key\\(new_members\\)\\]"
                            + "|Treasury require \"#input:mint0\\.1\" \\[check__list__key\\(council\\)\\]"
                            + "|Treasury require \"#input:spend2\\.0\" \\[check__list__key\\(new_council\\)\\])"),
                    "the keys become the next state's quorum keys, whose shape the arm checks (quorum_well_formed: each key 28"
                            + " bytes, strictly ascending): a malformed key list is refused there"),
            Map.entry(Pattern.compile(Pattern.quote("auth.quorum_of: threshold >= 1")),
                    "every threshold quorum_of sees is a params' or a state's whose shape (threshold >= 1) is checked where it is"
                            + " made: the params' at the init, the state's on every output"),
            Map.entry(Pattern.compile("crypto\\.verify_ed25519: guard .*"),
                    "builtin.verify_ed25519_signature refuses a key that is not 32 bytes and a signature that is not 64 bytes; the"
                            + " guard only names the refusal (as bytes.byte_at's)"),
            Map.entry(Pattern.compile("bits\\.read_bit: guard .*"),
                    "builtin.read_bit refuses an index past the end; the guard only names the refusal"),
            Map.entry(Pattern.compile("bytes\\.as_hash: guard .*"),
                    "every call is asHash(paymentScript(a) ?? #00) behind paymentScript(a) == None ||, so it sees only a checked"
                            + " address's script hash, 28 bytes"),
            Map.entry(Pattern.compile("effects\\.seq(_bool)?: .*"),
                    "seq only keeps a binding from being dropped; its argument is evaluated before the call (strict), and every"
                            + " binding it forces is used later in the same branch, so a failure in it refuses either way"),
            Map.entry(Pattern.compile(Pattern.quote("effects.mint_matches: fail")),
                    "the ledger runs the policy (with its Mint redeemer) whenever the transaction mints under it, so the redeemer"
                            + " is always there when any is true"),
            Map.entry(Pattern.compile(Pattern.quote("effects.by_action: builtin.length_of_bytearray(tok) > 0")),
                    "lifecycle_token_of fails unless the input holds exactly one reserved name (29 or 32 bytes), so tok is never"
                            + " empty"),
            Map.entry(Pattern.compile("value\\.(acceptable|sendable): policies_ok\\(.*"),
                    "acceptable and sendable back the #accept and #send checks, which the settle duplicates (above)"),
            Map.entry(Pattern.compile(Pattern.quote("value.same: da == db")),
                    "same backs only the #funds checks, which the settle's accepted_ok duplicates (above)"),
            Map.entry(Pattern.compile(Pattern.quote("value.mintable: builtin.length_of_bytearray(name) <= 32")),
                    "a name over 32 bytes fails in the settle's mint value (insert_coin refuses a key over 32 bytes), and no ledger"
                            + " mints one"));

    static String equivalent(String id) {
        for (var e : EQUIVALENT) if (e.getKey().matcher(id).matches()) return e.getValue();
        return null;
    }

    enum Kind { CONJUNCT, SUPPORT, REQUIRE }

    /** One mutant: what it switches off, the file it rewrites, and the contracts whose validator it can change. */
    record Mutant(Kind kind, String id, String file, String source, List<String> contracts, String text) {
        Mutant withContracts(List<String> cs) {
            return new Mutant(kind, id, file, source, cs, text);
        }

        Mutant(Kind kind, String id, String file, String source, List<String> contracts) {
            this(kind, id, file, source, contracts, null);
        }
    }

    /** The recorded checks an arm emits as bindings (an expect or a failing let), not as conjuncts. */
    static final Pattern BINDINGS = Pattern.compile("ownInput|instanceId|inlineDatum|uniqueOutput|run:\\w+|payouts:result"
            // ADR-0026 M2: the asset path's bindings (the lifecycle token, the Funds record, what was offered or deposited,
            // a cross-contract read).
            + "|lifecycleToken|assets|funds:\\w+|reads:.+");
    /** The recorded checks one {@code j__settle(...)} conjunct of the asset path covers, after its {@code settle:} id. */
    static final Pattern SETTLED = Pattern.compile("(payouts|sends|mint|accepted|deposits|receives):.*");

    /** The ids with each {@code settle:} id and the ids it covers made one check ({@code settle:...+sends:...}). */
    static List<String> settled(List<String> ids) {
        var out = new ArrayList<String>();
        for (String id : ids) {
            int last = out.size() - 1;
            if (last >= 0 && out.get(last).startsWith("settle:") && SETTLED.matcher(id).matches()) out.set(last, out.get(last) + "+" + id);
            else out.add(id);
        }
        return out;
    }

    /** A check's forced binding (#230's I8 order): {@code let ok__N = <the check>}, then {@code expect j__seq(ok__N)}. */
    static final Pattern CHECK = Pattern.compile("^(\\s*let (ok__\\d+) = )(.+)$");
    /** The dispatch's kind test, once for every spend arm, before the datum is read. */
    static final Pattern KIND = Pattern.compile("^(\\s*if )instance\\.is_instance_token\\(id\\)( \\{)$");

    /** Per arm (as {@link #armOf} names them), each forced check's binding name and its trace name in a traced source. */
    static Map<String, Map<String, String>> traceNames(String traced) {
        var out = new LinkedHashMap<String, Map<String, String>>();
        // A forced check's name is keyed by its local (ok__N); a check in the conjunction as it is, by its expression.
        Pattern name = Pattern.compile("debug\\.check\\((.+), @\"([^\"]*)\"\\),?$");
        String[] where = {"?", "?"};
        for (String l : traced.split("\n", -1)) {
            armOf(l, where);
            Matcher m = name.matcher(l);
            if (m.find()) out.computeIfAbsent(where[1], k -> new LinkedHashMap<>()).put(m.group(1), m.group(2));
        }
        return out;
    }

    /**
     * A validator check: its line, its key in the traced names (the forced local, or the expression), the check's
     * expression, and the line with the check switched off.
     */
    record Site(int line, String key, String expr, String off) {}

    /** Arms whose checks do not pair with the recorded ones (all listed at once; the enumeration then fails). */
    static final List<String> SHAPE = java.util.Collections.synchronizedList(new ArrayList<>());

    static final Pattern FORCED = Pattern.compile("ok__\\d+");
    static final Pattern TRACED_CHECK = Pattern.compile("^(\\s*debug\\.check\\()(.+)(, @\"[^\"]*\"\\),?)$");

    /**
     * Each arm's checks, in the order of its result: a conjunction {@code and { ... }} or a single expression. A check
     * that can fail is a forced local ({@code let ok__N = e}, named in the conjunction), switched off where it is
     * computed; a check that cannot fail sits in the conjunction as it is (#230 V11), and is switched off there. Traced,
     * each entry is wrapped as {@code debug.check(e, @"name")}.
     */
    static Map<String, List<Site>> sites(String[] lines, String contract) {
        var out = new LinkedHashMap<String, List<Site>>();
        String[] where = {"?", "?"};
        var lets = new HashMap<String, Integer>();
        int armIndent = -1;
        // A contract with one call of no fields binds nothing: its arm is the spend dispatch's instance branch.
        var calls = new ArrayList<String>();
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].equals("pub type Calls {")) continue;
            for (int j = i + 1; j < lines.length && !lines[j].equals("}"); j++) calls.add(lines[j].strip().split("[ {]")[0]);
        }
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String before = where[1];
            armOf(line, where);
            int indent = line.length() - line.stripLeading().length();
            if (KIND.matcher(line).matches() && calls.size() == 1 && where[0].equals("spend")) {
                where[1] = "spend:" + calls.get(0).replaceFirst("^Call", "");
                armIndent = indent;
                lets.clear();
                continue;
            }
            if (!where[1].equals(before) || (ARM.matcher(line).find() && line.strip().endsWith("-> {"))) {
                // An arm `X { .. } -> {`; a single-call contract binds its one call (`let CallX { .. } = redeemer`) at the
                // arm body's indentation.
                armIndent = line.strip().endsWith("-> {") ? indent : line.strip().endsWith("= redeemer") ? indent - 2 : -1;
                lets.clear();
                continue;
            }
            if (armIndent < 0 || indent != armIndent + 2) continue;
            String t = line.strip();
            Matcher let = CHECK.matcher(line);
            if (let.matches()) {
                lets.put(let.group(2), i);
                continue;
            }
            if (t.startsWith("let ") || t.startsWith("expect ") || t.equals("}")) continue;
            var entries = new ArrayList<Integer>();
            if (t.equals("and {")) {
                int j = i + 1;
                for (; j < lines.length && !lines[j].strip().equals("}"); j++) entries.add(j);
                i = j;
            } else if (i + 1 < lines.length && lines[i + 1].strip().startsWith("}")
                    && lines[i + 1].length() - lines[i + 1].stripLeading().length() == armIndent) {
                entries.add(i);
            } else {
                continue;
            }
            var arm = out.computeIfAbsent(where[1], k -> new ArrayList<>());
            for (int j : entries) {
                String entry = lines[j];
                String lead = entry.substring(0, entry.length() - entry.stripLeading().length());
                String body = entry.strip();
                String tail = "";
                Matcher tr = TRACED_CHECK.matcher(entry);
                if (tr.matches()) {
                    lead = tr.group(1);
                    body = tr.group(2);
                    tail = tr.group(3);
                } else if (body.endsWith(",")) {
                    body = body.substring(0, body.length() - 1);
                    tail = ",";
                }
                if (body.equals("True")) continue;
                if (FORCED.matcher(body).matches()) {
                    Integer at = lets.get(body);
                    assertNotNull(at, contract + " " + where[1] + ": " + body + " is not computed in the arm");
                    Matcher m = CHECK.matcher(lines[at]);
                    assertTrue(m.matches());
                    arm.add(new Site(at, body, m.group(3), m.group(1) + "True"));
                } else {
                    arm.add(new Site(j, body, body, lead + "True" + tail));
                }
            }
            armIndent = -1;
        }
        return out;
    }

    static final Pattern ARM = Pattern.compile("^\\s*(?:(mint|spend)\\(|(?:let )?(\\w+)(?: \\{.*\\})?(?: -> \\{| = redeemer)$)");

    /** Tracks the section (where[0]) and the arm (where[1], {@code mint:CreateInstance}, {@code spend:Increment}). */
    static void armOf(String line, String[] where) {
        Matcher a = ARM.matcher(line);
        if (!a.find()) return;
        if (a.group(1) != null) where[0] = a.group(1);
        else where[1] = where[0] + ":" + (where[0].equals("spend") && a.group(2).startsWith("Call") ? a.group(2).substring(4) : a.group(2));
    }

    /**
     * #234 review D13: builds and scenario runs share the machine's cores (a 4-core runner: about 4 times the 2-compiler
     * sequential run), and the test has its own time limit, sized for the CI runner rather than the build's 10-minute
     * default for a hung test.
     */
    private static final Object STILLBORN = new Object();
    static final int PARALLEL = Math.max(2, Runtime.getRuntime().availableProcessors());

    @Test
    @org.junit.jupiter.api.Timeout(value = 120, unit = java.util.concurrent.TimeUnit.MINUTES)
    void everyAikenCheckIsKilledBySomeScenario() throws Exception {
        assumeTrue(Boolean.parseBoolean(System.getProperty("joust.aiken.mutants", "true")), "-PaikenMutants=false");
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        var contracts = new ArrayList<>(AikenParityTest.SCENARIOS);
        contracts.addAll(AikenLegs.PROBES);
        // ADR-0026 M2: the contracts whose scenarios are the toolchain's four-way tests (AikenLegMutants, in its own JVMs).
        var legContracts = M2 ? AikenParityTest.CONTRACTS.stream().filter(c -> !contracts.contains(c)).toList() : List.<String>of();
        var all = new ArrayList<>(contracts);
        all.addAll(legContracts);
        var mutants = enumerate(all);
        // The scope, for .github/ci/check-aiken-parity.py --m2 (the M2 run must not pass as an M1 one).
        System.out.println("[aiken mutants] scope: " + (M2 ? "M1+M2" : "M1") + ", " + all.size() + " contracts ("
                + legContracts.size() + " on the toolchain's four-way tests), " + SUPPORT_MODULES.size() + " support modules");
        System.out.println("[aiken mutants] " + mutants.size() + " mutants: " + count(mutants, Kind.CONJUNCT) + " validator checks, "
                + count(mutants, Kind.SUPPORT) + " support-library checks, " + count(mutants, Kind.REQUIRE) + " transition requires"
                + (AikenLegs.TRACES ? " (traced validators, -t compact)" : ""));

        // The unmutated scenarios pass on both legs (the baseline every kill is measured against).
        var baseline = Scenarios.run(contracts, true);   // the four-way tests' baseline runs in AikenLegMutants
        assertEquals(List.of(), baseline.failures(), "the scenarios fail without a mutant");
        assertEquals(List.of(), AikenLegs.ORDER_MISMATCHES, "the unmutated validators evaluate a context otherwise out of ledger order");

        // Each mutant is built (one compiler process per temporary project) and then run (its scenarios, on the thread that
        // built it: AikenLegs.MUTANT is per thread), PARALLEL at a time; the results are read in the mutants' order.
        var pool = Executors.newFixedThreadPool(PARALLEL);
        var results = new ArrayList<Future<Object[]>>();   // {by (or null), broken notes, order notes}, or a build failure
        PrintStream out = System.out;
        System.setOut(new PrintStream(java.io.OutputStream.nullOutputStream()));   // the scenarios' own output, once for all
        try {
            for (Mutant m : mutants) {
                results.add(pool.submit((Callable<Object[]>) () -> {
                    Map<String, String> scripts;
                    try {
                        scripts = build(cc, m);
                    } catch (Exception e) {   // did not compile: a stillborn mutant, never run
                        return new Object[]{STILLBORN, String.valueOf(e.getMessage()).lines().findFirst().orElse("")};
                    }
                    var broken = new ArrayList<String>();
                    var notes = new ArrayList<String>();
                    var here = m.contracts().stream().filter(contracts::contains).toList();
                    String by = here.isEmpty() ? null : kill(m.withContracts(here), scripts, broken, notes);
                    // Not killed here: the four-way tests try its other contracts (deferred, in AikenLegMutants).
                    var later = m.contracts().stream().filter(legContracts::contains).toList();
                    return new Object[]{by, broken, notes, by == null && !later.isEmpty() ? deferred(m, later, scripts) : null};
                }));
            }
            var survivors = new ArrayList<String>();
            var stillborn = new ArrayList<String>();
            var broken = new ArrayList<String>();
            var texts = new java.util.HashMap<String, String>();
            var killedBy = new TreeMap<String, Integer>();
            int killed = 0;
            var batch = new ArrayList<String>();
            var rows = new ArrayList<Object[]>();
            for (int i = 0; i < mutants.size(); i++) {
                Object[] r = results.get(i).get();   // a run that throws fails the test (its cause attached)
                rows.add(r);
                if (r[0] != STILLBORN && r[3] != null) batch.add((String) r[3]);
            }
            Map<String, Object[]> legResults = batch.isEmpty() ? Map.of() : AikenLegRun.run(batch, broken);
            if (!batch.isEmpty()) {
                var line = new StringBuilder("[aiken mutants] four-way scenarios (toolchain), unmutated: ");
                AikenLegRun.BASELINE.forEach((c, t) -> line.append(c).append(' ').append(t[0]).append(" tests/").append(t[1]).append(" evaluations; "));
                out.println(line);
                for (String c : legContracts) {
                    int[] t = AikenLegRun.BASELINE.get(c);
                    if (t == null || t[0] == 0 || t[1] == 0) broken.add(c + ": no four-way test reaches its Aiken leg unmutated");
                }
            }
            for (int i = 0; i < mutants.size(); i++) {
                Mutant m = mutants.get(i);
                Object[] r = rows.get(i);
                if (r[0] == STILLBORN) {
                    stillborn.add(m.id() + ": " + r[1]);
                    continue;
                }
                if (r[0] == null && r[3] != null) {
                    Object[] leg = legResults.get(m.id());
                    assertNotNull(leg, m.id() + ": no result from the four-way tests");
                    r = new Object[]{leg[0], concat((List<?>) r[1], (List<?>) leg[1]), r[2], null};
                }
                String by = (String) r[0];
                @SuppressWarnings("unchecked") var b = (List<String>) r[1];
                @SuppressWarnings("unchecked") var n = (List<String>) r[2];
                broken.addAll(b);
                ORDER_NOTED.addAll(n);
                if (by == null) {
                    survivors.add(m.id());
                    texts.put(m.id(), m.text());
                } else {
                    killed++;
                    killedBy.merge(m.kind() + " " + by + " (verdict)", 1, Integer::sum);
                }
            }
            System.setOut(out);
            var unexplained = survivors.stream().filter(s -> equivalent(s) == null).toList();
            System.out.println("[aiken mutants] " + mutants.size() + " mutants, " + killed + " killed, " + survivors.size() + " survived ("
                    + (survivors.size() - unexplained.size()) + " equivalent), " + stillborn.size() + " did not compile, " + broken.size()
                    + " broken runs");
            System.out.println("[aiken mutants] " + ORDER_NOTED.size() + " killed mutants also met out-of-order contexts that they evaluate"
                    + " otherwise as built (the mutant's own difference, on contexts no ledger admits; the kill is on the ordered context)");
            ORDER_NOTED.forEach(n -> System.out.println("[aiken mutants]   order: " + n));
            System.out.println("[aiken mutants] " + MULTILINE.size() + " support-library checks on lines of a construct over several"
                    + " lines (not rewritten line-wise): " + new java.util.TreeSet<>(MULTILINE));
            System.out.println("[aiken mutants] " + UNREACHED.size() + " adapter checks in functions no built contract calls (not run): " + UNREACHED);
            killedBy.forEach((k, n) -> System.out.println("[aiken mutants]   killed: " + k + " x" + n));
            survivors.forEach(s -> {
                String why = equivalent(s);
                System.out.println("[aiken mutants]   SURVIVED: " + s + (texts.get(s) == null ? "" : " [" + texts.get(s) + "]")
                        + (why != null ? " (equivalent: " + why + ")" : ""));
            });
            stillborn.forEach(s -> System.out.println("[aiken mutants]   did not compile: " + s));
            broken.forEach(s -> System.out.println("[aiken mutants]   BROKEN RUN: " + s));
            assertEquals(List.of(), stillborn, "every mutant compiles");
            assertEquals(List.of(), broken, "mutant runs that failed without a verdict difference, or evaluated nothing");
            assertEquals(List.of(), unexplained, "surviving mutants (no scenario refuses what the mutant accepts)");
        } finally {
            System.setOut(out);
            pool.shutdownNow();
        }
    }

    /**
     * #234 review D1, C7: the support-library mutants are the checks inside the functions (Fable's single-conjunct list,
     * among them), and the time predicates are among them.
     */
    @Test
    void supportMutants_areTheChecksInsideTheFunctions() {
        var ids = new java.util.TreeSet<String>();
        for (String module : SUPPORT_MODULES) {
            for (var sm : supportMutants(module, read(PROJECT.resolve("lib/joust/" + module + ".ak")))) ids.add(sm.id());
        }
        System.out.println("[aiken mutants] support-library mutants (" + ids.size() + "):");
        ids.forEach(id -> System.out.println("[aiken mutants]   " + id));
        for (String id : List.of("context.verify: signed_by(self, ctx.caller)", "context.verify: ctx.received >= 0",
                "context.verify: ctx.received == 0", "context.verify: ctx.balance == balance",
                "context.verify: ctx.valid_to - ctx.valid_from <= max_validity_ms", "context.starts_at: range.lower_bound.is_inclusive",
                "context.ends_at: !range.upper_bound.is_inclusive", "context.ends_at_or_before: to <= t",
                "instance.continues: datum_fits(next, max_datum_bytes)", "instance.continues: lovelace >= min_ada",
                "instance.only_burns: quantities != []", "payout.paid: received >= owed",
                "payout.paid: owed = the sum of the key's payouts -> this payout", "payout.paid: o.datum == InlineDatum(tag)",
                "time.after: ctx.valid_from >= t", "time.before: ctx.valid_to <= t", "instance.exact_value: actual == wanted",
                "instance.is_state_address: address == Address { payment_credential: Script(policy), stake_credential: None, }",
                // #234 review C12: the adapters' refusal guards.
                "bytes.as_key: guard builtin.length_of_bytearray(b) == 28", "bytes.slice: guard start < 0", "bytes.slice: guard start >= two_31",
                "bytes.slice: guard n < 0", "bytes.slice: guard n >= two_31", "math.pow: guard e < 0", "math.pow: guard e > 1024",
                "list.take: guard n < 0", "crypto.verify_ed25519: guard builtin.length_of_bytearray(key) != 32",
                // r2 D10, D11: the boundaries in both directions.
                "context.verify: ctx.received == 0 -> ctx.received <= 0", "context.starts_at_or_after: from >= t -> from > t",
                "time.after: ctx.valid_from >= t -> ctx.valid_from > t", "time.before: ctx.valid_to <= t -> ctx.valid_to < t",
                "instance.datum_fits: <= max_datum_bytes -> < max_datum_bytes",
                // r3 D14.
                "context.verify: ctx.received >= 0 -> ctx.received >= -1",
                "instance.seed_consumed: input.output_reference == seed -> input.output_reference.transaction_id == seed.transaction_id",
                "instance.mints_exactly_one: dict.to_pairs(assets.tokens(mint, policy)) == [Pair(id, 1)] -> dict.keys(assets.tokens(mint, policy)) == [id]")) {
            assertTrue(ids.contains(id), "no support mutant " + id);
        }
    }

    static long count(List<Mutant> ms, Kind k) {
        return ms.stream().filter(m -> m.kind() == k).count();
    }

    /**
     * The first contract on which {@code m} (with {@code scripts} as its Aiken leg) makes a verdict differ from the JuLC
     * validator's; null if none does. A contract whose scenarios fail without a verdict difference, or evaluate nothing on
     * the legs, is added to {@code broken} (#234 review C6).
     */
    /** A deferred mutant's line for AikenLegMutants: its id, its four-way contracts in order, and their mutated scripts. */
    static String deferred(Mutant m, List<String> later, Map<String, String> scripts) {
        var o = AikenLegs.JSON.createObjectNode().put("id", m.id());
        var cs = o.putArray("contracts");
        later.forEach(cs::add);
        var sc = o.putObject("scripts");
        for (String c : later) sc.put(c, scripts.get(c));
        return o.toString();
    }

    @SuppressWarnings("unchecked")
    static List<String> concat(List<?> a, List<?> b) {
        var out = new ArrayList<String>((List<String>) a);
        out.addAll((List<String>) b);
        return out;
    }

    static String kill(Mutant m, Map<String, String> scripts, List<String> broken, List<String> orderNoted) {
        for (String c : m.contracts()) {
            // The mutant's evaluations and mismatches are its own (a sink on this thread; the summary reads the unmutated ones).
            var sink = new AikenLegs.Sink();
            AikenLegs.MUTANT.set(new AikenLegs.Mutant(c, scripts.get(c), sink));
            Scenarios.Result r;
            try {
                r = Scenarios.run(List.of(c), false);
            } finally {
                AikenLegs.MUTANT.remove();
            }
            // #234 review C11: the kill is read from the runs themselves, a disagreement of the two legs on the targeted
            // contract's ledger-ordered context; an out-of-order context evaluating otherwise as built is a broken run.
            long evaluated = sink.runs().stream().filter(x -> x.contract().equals(c)).count();
            boolean verdict = sink.runs().stream().anyMatch(x -> x.contract().equals(c) && !x.agree());
            List<String> order = sink.orders();
            if (evaluated == 0) broken.add(m.id() + " on " + c + ": no transaction reached the legs (" + r.failures() + ")");
            // #234 review C23: recorded whether or not the mutant is killed. With a kill (an ordered disagreement) the
            // as-built difference is the mutant's own, on a context no ledger admits: listed; without one it breaks the run.
            if (!order.isEmpty()) {
                String note = m.id() + " on " + c + ": " + order.size() + " context(s) out of ledger order evaluate otherwise as built, first: "
                        + order.get(0);
                if (verdict) orderNoted.add(note);
                else broken.add(note);
            }
            if (verdict) return c;
            if (!r.failures().isEmpty()) {
                broken.add(m.id() + " on " + c + ": " + r.failures().size() + " scenario failures without a verdict difference, first: "
                        + r.failures().get(0));
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ enumeration

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Mutant> enumerate(List<String> contracts) {
        var out = new ArrayList<Mutant>();
        var validators = new LinkedHashMap<String, String>();
        for (String c : contracts) validators.put(c, read(PROJECT.resolve("validators/" + AikenParityTest.module(c) + ".ak")));

        // Validator checks, named by their check identifiers: each arm's forced `let ok__N = <check>` becomes `= True`
        // (the check switched off where it is computed), in the order of the arm's emitted identifiers less its bindings,
        // the dispatch's kind test and the empty conjunct (regenerated here from the generated Java and the binding, and
        // required to be the kept validator), cross-checked against the traced build's names; and the dispatch's kind
        // test, `if instance.is_instance_token(id)`, becomes `if True`.
        var generated = AikenCheckIds.generate(Path.of(AikenLegs.prop("joust.aiken.jsc")), Path.of(AikenLegs.prop("joust.aiken.emitted")));
        for (var e : validators.entrySet()) {
            String c = e.getKey(), file = "validators/" + AikenParityTest.module(c) + ".ak";
            var g = generated.get(c);
            assertNotNull(g, c + ": AikenCheckIds found no contract");
            assertEquals(e.getValue(), AikenLegs.TRACES ? g.traced() : g.source(), c + ": the regenerated validator is the kept one");
            String[] lines = e.getValue().split("\n", -1);
            int kindLine = -1;
            for (int i = 0; i < lines.length; i++) {
                if (KIND.matcher(lines[i]).matches()) {
                    assertEquals(-1, kindLine, c + ": one kind test");
                    kindLine = i;
                }
            }
            var checks = sites(lines, c);   // arm -> its checks, in the conjunction's order
            if (!g.emitted().keySet().equals(checks.keySet())) {
                SHAPE.add(c + ": the arms " + g.emitted().keySet() + ", with checks " + checks.keySet());
                continue;
            }
            var traced = traceNames(g.traced());
            boolean spends = false;
            for (var armLines : checks.entrySet()) {
                String arm = armLines.getKey();
                spends |= arm.startsWith("spend:");
                // The recorded checks emitted as checks: less the bindings, the dispatch's kind test and the empty conjunct.
                List<String> ids = settled(g.emitted().get(arm).stream()
                        .filter(id -> !BINDINGS.matcher(id).matches() && !id.equals("kind:instance") && !id.equals("true")).toList());
                if (ids.size() != armLines.getValue().size()) {
                    SHAPE.add(c + " " + arm + ": " + armLines.getValue().size() + " checks " + armLines.getValue().stream().map(Site::expr).toList()
                            + " for the recorded checks " + ids);
                    continue;
                }
                for (int k = 0; k < ids.size(); k++) {
                    Site site = armLines.getValue().get(k);
                    String id = c + " " + arm + " " + ids.get(k);
                    // The traced build names the same check (traces are per JuLC local, which may cover several checks).
                    String byName = traced.getOrDefault(arm, Map.of()).get(site.key());
                    if (byName != null) assertNotNull(g.idByTrace().get(arm).get(byName),
                            id + ": the traced build's name " + byName + " is not recorded for the arm");
                    out.add(new Mutant(Kind.CONJUNCT, id, file, replaceLine(lines, site.line(), site.off()), List.of(c), site.expr()));
                }
            }
            if (spends) {
                assertTrue(kindLine >= 0, c + ": the spend dispatch tests the kind");
                Matcher m = KIND.matcher(lines[kindLine]);
                assertTrue(m.matches());
                out.add(new Mutant(Kind.CONJUNCT, c + " spend kind:instance", file, replaceLine(lines, kindLine, m.group(1) + "True" + m.group(2)),
                        List.of(c), "instance.is_instance_token(id)"));
            }
        }

        assertEquals(List.of(), SHAPE, "validator arms whose checks do not pair with the recorded checks");
        // Support-library checks, inside each check function (#234 review D1, C7).
        var transitions = new LinkedHashMap<String, String>();
        for (String c : contracts) transitions.put(c, read(PROJECT.resolve(transitionsFile(c))));
        for (String module : SUPPORT_MODULES) {
            String file = "lib/joust/" + module + ".ak";
            String text = read(PROJECT.resolve(file));
            var users = new ArrayList<String>();
            for (String c : contracts) {
                if (validators.get(c).contains("use joust/" + module) || transitions.get(c).contains("use joust/" + module)) users.add(c);
            }
            if (!ADAPTERS.contains(module)) assertFalse(users.isEmpty(), module + " is used by no contract");
            for (var sm : supportMutants(module, text)) {
                if (ADAPTERS.contains(module)) {
                    // An adapter's check is tried on the contracts calling its function; one no contract calls is unreached.
                    var callers = users.stream().filter(c -> names(validators.get(c), transitions.get(c), module, sm.fn())).toList();
                    if (callers.isEmpty()) {
                        UNREACHED.add(sm.id());
                        continue;
                    }
                    out.add(new Mutant(Kind.SUPPORT, sm.id(), file, sm.source(), callers, null));
                    continue;
                }
                // A contract naming the function is tried first.
                var order = new ArrayList<>(users);
                order.sort((x, y) -> Boolean.compare(!names(validators.get(x), transitions.get(x), module, sm.fn()),
                        !names(validators.get(y), transitions.get(y), module, sm.fn())));
                out.add(new Mutant(Kind.SUPPORT, sm.id(), file, sm.source(), List.copyOf(order), null));
            }
        }

        // The emitted transitions' requires: expect or { <cond>, fail @"<key>", }.
        Pattern req = Pattern.compile("(?m)^(\\s*)expect or \\{\\n(\\s*)(.+),\\n(\\s*)fail @\"([^\"]*)\",");
        for (String c : contracts) {
            String file = transitionsFile(c);
            String text = read(PROJECT.resolve(file));
            Matcher m = req.matcher(text);
            // Named by the refusal key (I8: the key both validators trace), numbered only when a key repeats.
            var seen = new java.util.HashMap<String, Integer>();
            while (m.find()) {
                int n = seen.merge(m.group(5), 1, Integer::sum);
                String mutated = text.substring(0, m.start(3)) + "True" + text.substring(m.end(3));
                out.add(new Mutant(Kind.REQUIRE, c + " require \"" + m.group(5) + "\"" + (n > 1 ? " #" + n : ""), file, mutated, List.of(c),
                        m.group(3)));
            }
        }
        return out;
    }

    /**
     * The support modules whose checks are mutated: the validator's (context, instance, payout) for every contract using
     * them, and the .jsc adapters (time, bytes, math, crypto, list) for the contracts calling each function (#234 review
     * C12: their refusal guards are checks a transaction reaches).
     */
    /**
     * ADR-0026 M2: the M2 contracts' mutants (on the toolchain's four-way tests) and the M2 support modules, with
     * {@code -Pjoust.aiken.mutantsM2}. Off by default until every survivor is killed or explained (the M1 run is unchanged).
     */
    static final boolean M2 = Boolean.getBoolean("joust.aiken.mutants.m2");
    /** M1's support modules: every line-wise rewrite of theirs compiles (the review rounds of #234 checked them). */
    static final java.util.Set<String> M1_MODULES = java.util.Set.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list");
    static final List<String> SUPPORT_MODULES = M2 ? List.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list",
            // The asset path (effects, funds), authorisation and quorum (auth), cross-contract reads (reads), and the
            // transitions' Value, address, map and bit adapters.
            "effects", "funds", "auth", "reads", "value", "address", "map", "bits")
            : List.of("context", "instance", "payout", "time", "bytes", "math", "crypto", "list");
    static final java.util.Set<String> ADAPTERS = java.util.Set.of("time", "bytes", "math", "crypto", "list", "value", "address", "map", "bits");

    /** Killed mutants whose run also met out-of-order contexts evaluating otherwise as built (C23: listed, never lost). */
    static final List<String> ORDER_NOTED = new ArrayList<>();

    /** Adapter mutants in functions no M1 contract calls (listed, not run). */
    static final java.util.Set<String> UNREACHED = new java.util.TreeSet<>();

    /** A contract's emitted transitions module, relative to the project. */
    static String transitionsFile(String c) {
        try (Stream<Path> s = Files.walk(PROJECT.resolve("lib"))) {
            return s.filter(p -> p.endsWith(Path.of(AikenParityTest.module(c), "transitions.ak"))).findFirst()
                    .map(p -> PROJECT.relativize(p).toString().replace('\\', '/')).orElseThrow();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static boolean names(String validator, String transitions, String module, String fn) {
        String call = module + "." + fn + "(";
        return validator.contains(call) || transitions.contains(call);
    }

    /** A support-library mutant: the function it is in, its id ({@code module.fn: <what is switched off>}), the module's text. */
    record SupportMutant(String fn, String id, String source) {}

    /**
     * Rewrites that weaken a check instead of dropping it: module, function, the text and its replacement, named
     * {@code module.fn: <text> -> <replacement>}.
     */
    static final List<String[]> REWRITES = List.of(
            new String[]{"context", "verify", "ctx.valid_to - ctx.valid_from <= max_validity_ms", "ctx.valid_to - ctx.valid_from < max_validity_ms"},
            // #234 review r2 D10/D11: each boundary decided in both directions.
            new String[]{"context", "verify", "ctx.received == 0", "ctx.received <= 0"},
            new String[]{"context", "verify", "ctx.received >= 0", "ctx.received > 0"},
            // #234 review D14.
            new String[]{"context", "verify", "ctx.received >= 0", "ctx.received >= -1"},
            new String[]{"instance", "seed_consumed", "input.output_reference == seed",
                    "input.output_reference.transaction_id == seed.transaction_id"},
            new String[]{"instance", "mints_exactly_one", "dict.to_pairs(assets.tokens(mint, policy)) == [Pair(id, 1)]",
                    "dict.keys(assets.tokens(mint, policy)) == [id]"},
            new String[]{"context", "starts_at_or_after", "from >= t", "from > t"},
            new String[]{"context", "ends_at_or_before", "to <= t", "to < t"},
            new String[]{"time", "after", "ctx.valid_from >= t", "ctx.valid_from > t"},
            new String[]{"time", "before", "ctx.valid_to <= t", "ctx.valid_to < t"},
            new String[]{"instance", "datum_fits", "<= max_datum_bytes", "< max_datum_bytes"},
            new String[]{"instance", "is_instance_token", "bytearray.length(id) == 32", "bytearray.length(id) >= 30"},
            new String[]{"instance", "id_of", "quantity == 1", "quantity >= 1"},
            new String[]{"instance", "only_burns", "q == -1", "q < 0"},
            new String[]{"instance", "unique_output_with", "[output]", "[output, ..]"});
    /** A guard line: {@code if <cond> {} or {@code } else if <cond> {}. */
    static final Pattern GUARD = Pattern.compile("^(\\s*(?:\\} else )?if )(.+)( \\{)$");
    /** payout.paid: what a key is owed, taken as this payout instead of the sum of the key's payouts. */
    static final String OWED = "let owed = list.foldl(";

    /** The support-library mutants of {@code module} (its text {@code text}), in order. */
    /** Support-library checks on lines of a construct over several lines: not rewritten line-wise (listed in the summary). */
    static final java.util.Set<String> MULTILINE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static boolean balanced(String line) {
        String code = line.replaceAll("@?\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"");   // string literals out
        return count(code, '(') == count(code, ')') && count(code, '{') == count(code, '}') && count(code, '[') == count(code, ']');
    }

    static List<SupportMutant> supportMutants(String module, String text) {
        int end = text.indexOf("\n// ---- tests");
        if (end < 0) end = text.length();
        String[] lines = text.split("\n", -1);
        int codeLines = (int) text.substring(0, end).chars().filter(ch -> ch == '\n').count();
        var out = new ArrayList<SupportMutant>();
        var seen = new java.util.HashMap<String, Integer>();
        java.util.function.BiConsumer<String[], String> add = (copy, label) -> {
            // A line-wise rewrite of a line that is part of a construct over several lines (an unbalanced line) is not a
            // check switched off but a syntax error: listed, not made (ADR-0026 M2's support modules have such lines).
            for (int k = 0; k < lines.length && !M1_MODULES.contains(module); k++) {
                if (copy[k].equals(lines[k])) continue;
                if (!balanced(lines[k]) || !balanced(copy[k])) {
                    MULTILINE.add(label);
                    return;
                }
                break;
            }
            int n = seen.merge(label, 1, Integer::sum);
            out.add(new SupportMutant(label.substring(label.indexOf('.') + 1, label.indexOf(':')), label + (n > 1 ? " #" + n : ""),
                    String.join("\n", copy)));
        };
        Pattern header = Pattern.compile("^(?:pub )?fn (\\w+)\\(");
        // M2's modules also bind a conjunction (let shape = a && b) and match lists ([] -> ok && ..., [x, ..rest] -> ...): the
        // binding or the pattern is kept (M1's modules keep the pattern they were reviewed with).
        Pattern arm = M1_MODULES.contains(module) ? Pattern.compile("^(\\s*)(if |[A-Z]\\w*(?:\\(.*?\\))? -> |_ -> )?(.*?)( \\{)?(,?)$")
                : Pattern.compile("^(\\s*)(if |let \\w+ = |\\[[^\\]]*\\] -> |[A-Z]\\w*(?:\\(.*?\\))? -> |_ -> )?(.*?)( \\{)?(,?)$");
        for (int i = 0; i < codeLines; i++) {
            Matcher h = header.matcher(lines[i]);
            if (!h.find()) continue;
            String fn = h.group(1);
            // The signature may span lines: the body opens at the first line ending with "{" from here.
            int open = i;
            while (!lines[open].stripTrailing().endsWith("{")) open++;
            String signature = String.join(" ", java.util.Arrays.copyOfRange(lines, i, open + 1));
            int close = open, depth = 0;
            for (int k = open; k < lines.length; k++) {
                depth += count(lines[k], '{') - count(lines[k], '}');
                if (depth == 0) { close = k; break; }
            }
            String label = module + "." + fn + ": ";
            for (String[] r : REWRITES) {
                if (!r[0].equals(module) || !r[1].equals(fn)) continue;
                int at = -1;
                for (int k = open; k <= close; k++) {
                    if (lines[k].contains(r[2])) {
                        assertEquals(-1, at, label + r[2] + " twice");
                        at = k;
                    }
                }
                assertTrue(at >= 0, label + "no " + r[2]);
                String[] copy = lines.clone();
                copy[at] = lines[at].replace(r[2], r[3]);
                add.accept(copy, label + r[2] + " -> " + r[3]);
            }
            if (module.equals("payout") && fn.equals("paid")) {
                int at = -1;
                for (int k = open; k <= close; k++) if (lines[k].contains(OWED)) at = k;
                assertTrue(at >= 0, "payout.paid: no " + OWED);
                int stop = at, d = 0;
                for (int k = at; k <= close; k++) {
                    d += count(lines[k], '(') - count(lines[k], ')');
                    if (d == 0) { stop = k; break; }
                }
                String[] copy = lines.clone();
                copy[at] = lines[at].substring(0, lines[at].indexOf(OWED)) + "let owed = p.lovelace";
                for (int k = at + 1; k <= stop; k++) copy[k] = "";
                add.accept(copy, label + "owed = the sum of the key's payouts -> this payout");
            }
            // Refusal guards, in every function (#234 review C12): an `if <cond> {` (or `} else if`) whose branch is a fail:
            // each `||` operand of the condition as False; an `if <cond> {` whose else branch is the fail: the condition as
            // True (as_key, as_hash).
            for (int k = open + 1; k < close; k++) {
                Matcher g = GUARD.matcher(lines[k]);
                if (!g.matches()) continue;
                String cond = g.group(2);
                if (lines[k + 1].strip().startsWith("fail")) {
                    String[] ops = cond.split(" \\|\\| ");
                    for (int o = 0; o < ops.length; o++) {
                        String[] parts = ops.clone();
                        parts[o] = "False";
                        String[] copy = lines.clone();
                        copy[k] = g.group(1) + String.join(" || ", parts) + g.group(3);
                        add.accept(copy, label + "guard " + ops[o]);
                    }
                    continue;
                }
                int d = 1;
                for (int j = k + 1; j < close; j++) {
                    String st = lines[j].strip();
                    if (d == 1 && st.equals("} else {")) {
                        if (lines[j + 1].strip().startsWith("fail")) {
                            String[] copy = lines.clone();
                            copy[k] = g.group(1) + "True" + g.group(3);
                            add.accept(copy, label + "guard " + cond);
                        }
                        break;
                    }
                    d += count(lines[j], '{') - count(lines[j], '}');
                    if (d <= 0) break;
                }
            }
            if (!signature.matches(".*\\)\\s*->\\s*Bool\\s*\\{\\s*$")) {
                i = close;
                continue;
            }
            int mutantsBefore = out.size();
            var body = new ArrayList<Integer>();
            for (int k = open + 1; k < close; k++) if (!lines[k].isBlank() && !lines[k].strip().startsWith("//")) body.add(k);
            int andDepth = -1, d = 0;
            boolean branchy = false;
            for (int k = open + 1; k < close; k++) {
                String l = lines[k], st = l.strip();
                int before = d;
                d += count(l, '{') - count(l, '}');
                if (st.isEmpty() || st.startsWith("//")) continue;
                if (st.equals("and {")) { andDepth = d; continue; }
                if (andDepth >= 0 && d < andDepth) { andDepth = -1; continue; }
                String indent = l.substring(0, l.indexOf(st));
                if (andDepth >= 0 && before == andDepth) {
                    if (st.endsWith(",") && count(st, '{') == count(st, '}') && count(st, '(') == count(st, ')')) {
                        String[] copy = lines.clone();
                        copy[k] = indent + "True,";
                        add.accept(copy, label + st.substring(0, st.length() - 1));
                        continue;
                    }
                    if (st.startsWith("if ") && st.endsWith("{")) { branchy = true; continue; }
                }
                if (andDepth >= 0 && branchy && before == andDepth + 1 && !st.startsWith("}")) {
                    String[] copy = lines.clone();
                    copy[k] = indent + "True";
                    add.accept(copy, label + st);
                    continue;
                }
                if (st.startsWith("}")) {
                    if (d <= andDepth) branchy = false;
                    continue;
                }
                if (st.matches("[)\\]},]+")) continue;   // the end of a call or a list over several lines
                Matcher m = arm.matcher(l);
                if (!m.matches()) continue;
                String prefix = m.group(2) == null ? "" : m.group(2), core = m.group(3), suffix = m.group(4) == null ? "" : m.group(4);
                String comma = m.group(5);
                if (core.equals("False") || core.equals("True") || core.isEmpty()) continue;
                if (core.contains(" && ")) {
                    String[] ops = core.split(" && ");
                    for (int o = 0; o < ops.length; o++) {
                        String[] parts = ops.clone();
                        parts[o] = "True";
                        String[] copy = lines.clone();
                        copy[k] = m.group(1) + prefix + String.join(" && ", parts) + suffix + comma;
                        add.accept(copy, label + ops[o]);
                    }
                } else if (prefix.equals("if ") && core.contains(" == ")) {
                    String[] copy = lines.clone();
                    copy[k] = m.group(1) + prefix + "True" + suffix + comma;
                    add.accept(copy, label + core);
                } else if (prefix.endsWith("-> ") && !prefix.startsWith("_")) {
                    String[] copy = lines.clone();
                    copy[k] = m.group(1) + prefix + "True" + suffix + comma;
                    add.accept(copy, label + core);
                } else if (andDepth < 0 && before == 0 && k == body.get(body.size() - 1) && !st.startsWith("let ") && !st.startsWith("expect ")) {
                    // The body's result: its only line, or its last one after the lets.
                    String[] copy = lines.clone();
                    copy[k] = indent + "True";
                    add.accept(copy, label + st);
                }
            }
            if (out.size() == mutantsBefore) {
                // A one-expression body over several lines (is_state_address): the whole body.
                String[] copy = lines.clone();
                String all = String.join(" ", body.stream().map(x -> lines[x].strip()).toList());
                for (int k = open + 1; k < close; k++) copy[k] = "";
                copy[open + 1] = "  True";
                add.accept(copy, label + all);
            }
            i = close;
        }
        return out;
    }

    static int count(String s, char c) {
        return (int) s.chars().filter(x -> x == c).count();
    }

    static String replaceLine(String[] lines, int i, String with) {
        String[] copy = lines.clone();
        copy[i] = with;
        return String.join("\n", copy);
    }

    /** The index of the brace closing the one at {@code open}. */
    static int matching(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '{') depth++;
            else if (ch == '}' && --depth == 0) return i;
        }
        throw new IllegalStateException("unbalanced braces");
    }

    // ------------------------------------------------------------------ building

    /** Builds {@code m} in a fresh copy of the project; returns each affected contract's mutant script (CBOR hex). */
    static Map<String, String> build(AikenCompiler cc, Mutant m) throws IOException {
        Path dir = Files.createTempDirectory("joust-aiken-mutant-").resolve("project");
        AikenParityTest.copyProject(PROJECT, dir);
        // Only the validators the mutant can change are built.
        try (Stream<Path> s = Files.list(dir.resolve("validators"))) {
            for (Path p : s.toList()) {
                String name = p.getFileName().toString().replace(".ak", "");
                if (m.contracts().stream().noneMatch(c -> AikenParityTest.module(c).equals(name))) Files.delete(p);
            }
        }
        Files.writeString(dir.resolve(m.file()), m.source());
        // Without -D: a mutant may leave an argument unused (a warning), which is not what is being tested. At the legs'
        // trace level: a traced run's mutants trace as the validator they replace (#234 review C3).
        var run = cc.run(dir, List.of("build", "-t", AikenLegs.TRACES ? "compact" : "silent"));
        if (run.exitCode() != 0) throw new IllegalStateException("aiken build failed (exit " + run.exitCode() + ") in " + dir + "\n" + run.stderr());
        Blueprint bp = Blueprint.parse(Files.readString(dir.resolve("plutus.json")));
        var out = new LinkedHashMap<String, String>();
        for (String c : m.contracts()) {
            String mod = AikenParityTest.module(c);
            out.put(c, ScriptHandOff.of(PKG + "." + c + "Validator", bp.validator(mod + "." + mod)).cborHex());
        }
        deleteTree(dir.getParent());
        return out;
    }

    static void deleteTree(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
