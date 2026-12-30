package org.julclang.state.examples.dsl;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D10 rule 9 (r6, the static reader allow-list). Every call of a stdlib module that can read transaction data
 * ({@code aiken/collection/list}, {@code pairs}, {@code dict}, and the {@code cardano/*} modules), and every comparison
 * with {@code []}, in the support library ({@code lib/joust/*.ak}, tests left out) and in the generated modules
 * (validators and transitions) of the kept project, must be on {@link #ALLOW}, each entry with its reason. An entry for
 * a known early-exit or ordered reader ({@code list.any/all/find/has/count/at/is_empty}, {@code pairs.get_first/has_key},
 * {@code transaction.find_input}, {@code assets.tokens/quantity_of/lovelace_of/policies}, {@code dict.*}) and for a
 * comparison with {@code []} must cite the JuLC line that reads the same way ({@code <File>.java:<line>}), or say that
 * what it reads is not transaction data. An entry that matches nothing fails (stale).
 *
 * <p>Keys: {@code <file>|<function>|<module.call>} for the support library ({@code <file>} relative to the project);
 * {@code validators|<function or handler>|<call>} for the generated validators (any contract; the call site's top-level function or
 * validator handler, #262 C321) and {@code transitions|*|<call>} for the generated transitions (any contract, any function).
 * A comparison is {@code <file>|<function>|[]:<the compared expression>}.
 */
class AikenReaderAllowListTest {

    static final Pattern EARLY = Pattern.compile("aiken/collection/list\\.(any|all|find|has|count|at|is_empty)|aiken/collection/pairs\\.(get_first|has_key)"
            + "|cardano/transaction\\.find_input|cardano/assets\\.(tokens|quantity_of|lovelace_of|policies)|aiken/collection/dict\\..*|\\[\\]:.*");
    static final Pattern CITATION = Pattern.compile("\\w+\\.java:\\d+|not transaction data");

    static final String VG = "ValidatorGenerator.java:";
    static final String JE = "JavaEmitter.java:";
    static final String JSC = "not transaction data: a transition reads its state, arguments, params and Ctx (the .jsc semantics' values), never"
            + " the transaction; ";

    static final String FIXTURE = "not transaction data: a private test fixture, called only by its module's tests: ";

    static final Map<String, String> ALLOW = new LinkedHashMap<>();

    static void allow(String key, String why) {
        assertNull(ALLOW.put(key, why), "twice: " + key);
    }

    static {
        // auth.ak
        allow("lib/joust/auth.ak|approves|aiken/collection/list.foldl", VG + "1476 approves folds every approval of the governor's redeemer");
        allow("lib/joust/auth.ak|authorized|aiken/collection/list.has", "not transaction data: verifiers is the generated list of the"
                + " contract's verifier hashes (a constant)");
        allow("lib/joust/auth.ak|authorized|aiken/collection/pairs.get_first", VG + "1473 tx.redeemers().containsKey(purpose) / get(purpose):"
                + " JuLC's map get stops at the first matching key, as get_first does");
        allow("lib/joust/auth.ak|authorized|aiken/collection/pairs.has_key", VG + "1470 tx.withdrawals().containsKey(c): the first matching key,"
                + " as has_key");
        allow("lib/joust/auth.ak|quorum_of|aiken/collection/list.count", VG + "1425 for (var sig : tx.signatories()): every signatory read;"
                + " list.count reads every element too");
        allow("lib/joust/auth.ak|quorum_of|aiken/collection/list.foldl", VG + "1425 the inner loop compares every key with each signatory");
        allow("lib/joust/auth.ak|quorum_well_formed|aiken/collection/list.foldl", VG + "1441 quorumWellFormed's loop reads every key while"
                + " it accumulates ok (#244 C41); not transaction data either: the quorum keys of the params or state");
        // context.ak
        allow("lib/joust/context.ak|signed_by|aiken/collection/list.foldl", "ContextsLib.java:109 (julc-stdlib) signedBy reads every signatory; a fold");
        // effects.ak
        allow("lib/joust/effects.ak|by_action|aiken/collection/list.foldl", VG + "1657 for (var in : tx.inputs()): every input");
        allow("lib/joust/effects.ak|by_action|aiken/collection/list.has", "not transaction data: tags is the generated list of the"
                + " constructors of the methods that may mint (a constant)");
        allow("lib/joust/effects.ak|by_action|aiken/collection/pairs.get_first", VG + "1660 tx.redeemers().get(Spending(in.outRef())): the first"
                + " matching key");
        allow("lib/joust/effects.ak|claimed_all|aiken/collection/list.is_empty", "not transaction data: rest is the transition's sends");
        allow("lib/joust/effects.ak|deposits_into|aiken/collection/list.map", VG + "2169 ValueAdapter.claimsFromWire(keepAt(...)) maps every kept"
                + " claim");
        allow("lib/joust/effects.ak|deposits_made|aiken/collection/list.foldl", VG + "2222 depositsMade counts every claim of the registry");
        allow("lib/joust/effects.ak|deposits_made|aiken/collection/list.is_empty", "not transaction data: deposits is the transition's result");
        // #245 C89: the scan now takes every name a tuple binds from a call as a possible empty list; these compare Ints.
        allow("lib/joust/effects.ak|deposits_made|[]:ok && mine == made", VG + "2222 depositsMade's ok && mine == made: made is"
                + " made_all's count (an Int, bound from its tuple), no empty-list test");
        allow("lib/joust/effects.ak|index_with|[]:if count == 1 {", VG + "2143 indexWith's count == 1: an Int bound from the fold's"
                + " tuple, no empty-list test");
        allow("lib/joust/effects.ak|keep_at|[]:list.filter(ds, fn(d) { claim_output(d) == at })", VG + "2176 keepAt's claim output =="
                + " at: at is the Int index index_with returns, no empty-list test");
        allow("lib/joust/effects.ak|lifecycle_token_of|[]:if ok && entries == 1 {", VG + "1914 lifecycleTokenOf's entries == 1: an Int"
                + " bound from the fold's tuple, no empty-list test");
        allow("lib/joust/effects.ak|made_all|[]:let hit = claim_by(cl) == by && claim_output(cl) == at && value.data(", VG + "2222"
                + " depositsMade's claim match: claim_output(cl) == at compares the Int index index_with returns, no empty-list test");
        // #245 r3 C111: each operand now read whole (across lines, through brackets), so a possibly empty name inside a call
        // or a lambda in an operand makes a site; these compare byte strings and an Ordering, no empty-list test.
        allow("lib/joust/auth.ak|quorum_well_formed|[]:) != Less", VG + "1441 quorumWellFormed's ascending-keys test: previous (bound"
                + " from the fold's tuple) is a key, compared with bytearray.compare, no empty-list test");
        allow("lib/joust/effects.ak|made_all|[]:fn(e) { e.policy == d.policy && e.instance == d.instance },", VG + "2245 depositsMade's"
                + " distinct test: policies and instances (byte strings) of the transition's deposits, no empty-list test");
        allow("lib/joust/effects.ak|fold_policies|aiken/collection/list.is_empty", VG + "1982 foldPolicies' Builtins.nullList(unMapData(sndPair(pair))):"
                + " the same emptiness test of the same policy's token map, one element read, as list.is_empty; the value is a method value,"
                + " the transition's or (made_all, #245 C88) a registry claim's claim_value, decoded by a typed expect first");
        allow("lib/joust/effects.ak|index_with|aiken/collection/list.foldl", VG + "2143 indexWith reads every output");
        allow("lib/joust/effects.ak|keep_at|aiken/collection/list.filter", VG + "2176 keepAt recurses over every claim");
        allow("lib/joust/effects.ak|lifecycle_token_of|aiken/collection/list.foldl", VG + "1914 lifecycleTokenOf reads every token of the policy");
        allow("lib/joust/effects.ak|made_all|aiken/collection/list.any", VG + "2245 depositsMade's distinct loop (for e : rest) reads every"
                + " later deposit where list.any stops at the first duplicate (#245 C88): unobservable, since more is the rest of the"
                + " transition's own deposits (records it built, every field typed: the comparison cannot fail on any element), so the"
                + " Bool is the same and no later element can fail; duplicate deposits: the differential row"
                + " AikenProbeFourWayTest.booth_aFeeThatRoundsToZero_andADepositOfAnyAmount, the probe Booth's tip2 on a leg whose pot2 is the pot (equal verdicts and traces in both builds)");
        allow("lib/joust/effects.ak|made_all|aiken/collection/list.foldl", VG + "2222 depositsMade's loops read every input and every claim");
        allow("lib/joust/effects.ak|mint_matches|aiken/collection/list.is_empty", "not transaction data: declared is the method's mint value");
        allow("lib/joust/effects.ak|mint_matches|aiken/collection/pairs.get_first", VG + "2122 tx.redeemers().get(Minting(policy)): the first"
                + " matching key");
        allow("lib/joust/effects.ak|no_deposits_at|aiken/collection/list.is_empty", VG + "2192 keepAt(...).isEmpty(): keep_at has read every claim"
                + " (a filter) before the test");
        allow("lib/joust/effects.ak|only_burns_reserved|aiken/collection/list.foldl", VG + "2395 every token of the policy read");
        allow("lib/joust/effects.ak|output_at|aiken/collection/list.at", VG + "2038 outputAt walks the outputs to the index without decoding an"
                + " element (assigning one decodes nothing); list.at decodes none either: the element at the index is read by the caller on both");
        allow("lib/joust/effects.ak|registry|aiken/collection/pairs.get_first", VG + "2140 tx.redeemers().get(purpose): the first matching key");
        allow("lib/joust/effects.ak|send_matches|aiken/collection/list.foldl", VG + "2079 sendMatches reads every input (its for loop): a strict fold, an"
                + " input after a disqualifying one still read (#238 r8, C21)");
        // instance.ak
        allow("lib/joust/instance.ak|only_burns|aiken/collection/list.foldl", VG + "2403 onlyBurns reads every token of the policy");
        allow("lib/joust/instance.ak|only_burns|[]:tokens != [] && all_burn", VG + "2403 a decoded token list tested for emptiness and folded"
                + " (all_burn) by the same code: its decode cannot be dropped (D12)");
        allow("lib/joust/instance.ak|seed_consumed|aiken/collection/list.foldl", VG + "2376 seedConsumed reads every input");
        allow("lib/joust/instance.ak|unique_output_with|aiken/collection/list.filter", VG + "2445 uniqueOutputWith reads every output's value");
        // The scanner resolves `address.x` to the module alias `address` (cardano/address) and fails closed: here the
        // parameter `address` shadows it, and the reference is a field of the Address argument, not a module function.
        allow("lib/joust/instance.ak|is_script_address|cardano/address.payment_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        allow("lib/joust/instance.ak|has_no_stake_credential|cardano/address.stake_credential", "not transaction data: a field of the Address"
                + " argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        // M3 (stakeSelf, ADR-0010 I36): the same shadowing. Not a reader: the two fields of the Address argument, then
        // `credential_is_script && credential_hash == policy && stake == self_stake`, short-circuit in that order, as its
        // JuLC twin ValidatorGenerator.java:2462 `isStateAddress(address, policy)` with stakeSelf (AddressLib's switch, then
        // `Builtins.equalsData` on the stake credential).
        allow("lib/joust/instance.ak|is_staked_state_address|cardano/address.payment_credential", "not transaction data: a field of the"
                + " Address argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        allow("lib/joust/instance.ak|is_staked_state_address|cardano/address.stake_credential", "not transaction data: a field of the"
                + " Address argument (the parameter `address` shadows the module alias; cardano/address has no such function)");
        // bigmap.ak (M4, F42 on ADR r26): the one transaction reader, the map verifier's redeemer by its purpose.
        allow("lib/joust/bigmap.ak|claims|aiken/collection/pairs.get_first", VG + "2366 claims: `tx.redeemers().get(purpose)` with the"
                + " purpose Rewarding(the map verifier's script credential), MapType.get, which returns the first entry with an equal key,"
                + " as pairs.get_first; the redeemers map has one entry per purpose (ledger), so first and only agree on chain");
        // payout.ak
        allow("lib/joust/payout.ak|paid|aiken/collection/list.foldl", VG + "2563 payoutsTagged reads every payout and every output");
        allow("lib/joust/payout.ak|total|aiken/collection/list.foldl", "not transaction data: the transition's payouts");
        // reads.ak
        allow("lib/joust/reads.ak|foreign_state|aiken/collection/list.foldl", VG + "1210 foreignState reads every reference input (ref.resolved()"
                + " on each, C16/V11)");
        allow("lib/joust/reads.ak|foreign_state|aiken/collection/list.length", VG + "1219 the datum's fields counted in full");
        // address.ak, value.ak
        allow("lib/joust/address.ak|stake_data|[]:fields == []", "AddressAdapter.java:190 stakeData: Builtins.nullList(fields) for a"
                + " Constr 1: the same emptiness test of the same field list, no element decoded on either");
        allow("lib/joust/value.ak|wire_policies|[]:if ( first || builtin.less_than_bytearray(prev, p) ) && ts != [] {", "ValueAdapter.java:40"
                + " (on-chain) wirePolicies: (first || lessThanByteString(prev, p)) && !nullList(ts), the same test in the same order;"
                + " a policy's token list is non-empty and is folded by wire_tokens in the same branch (consumed)");
        // M3's support modules (#253, after the m3b merge): each reader against its JuLC twin; none decodes less.
        // intents.ak
        allow("lib/joust/intents.ak|in_batch|aiken/collection/list.foldl", VG + "840 inBatch: for (var in : tx.inputs()) reads every"
                + " input's resolved(), the ones after the match too (forced here by choose_data), as the fold");
        allow("lib/joust/intents.ak|intent_token_of|aiken/collection/list.foldl", VG + "732 intentTokenOf: every entry of"
                + " ValuesLib.flattenTyped read, its policy decoded, its name only under the policy (&&), the last kept; the inner fold"
                + " is flattenPolicy's loop (ValuesLib.java:286)");
        allow("lib/joust/intents.ak|intent_token_of|aiken/collection/list.map", "ValuesLib.java:286 (julc-stdlib) flattenPolicy:"
                + " Builtins.unMapData of every policy's token map, before the loop reads an entry, as the map");
        allow("lib/joust/intents.ak|paid_to|aiken/collection/list.foldl", VG + "861 paidTo: for (var o : outputs) reads every output,"
                + " the datum only at an output to `to` (&&), by its constructor");
        allow("lib/joust/intents.ak|redeemer_of|aiken/collection/pairs.get_first", VG + "844 inBatch's tx.redeemers().get(Spending("
                + "in.outRef())): JuLC's map get stops at the first matching key, as get_first does; no redeemer fails on both");
        allow("lib/joust/intents.ak|refund_out|cardano/assets.from_lovelace", FIXTURE + "a refund output for the paid_to tests");
        // keyed.ak
        allow("lib/joust/keyed.ak|mint_redeemer|aiken/collection/pairs.get_first", VG + "2777 onLink's (and 3035 removedBy's)"
                + " tx.redeemers().get(Minting(policy)): the first matching key, as get_first; no mint redeemer fails on both");
        allow("lib/joust/keyed.ak|neighbour|aiken/collection/pairs.get_first", VG + "2872 neighbour's tx.redeemers().get(Spending(ref)):"
                + " the first matching key, as get_first");
        allow("lib/joust/keyed.ak|no_output_with|aiken/collection/list.foldl", VG + "3049 noOutputWith: for (var o : outputs) reads"
                + " every output's quantity, never stopping at the first holder");
        allow("lib/joust/keyed.ak|ones_minted|aiken/collection/list.foldl", VG + "3062 onesMinted's while loop: every token entry"
                + " counted, each quantity decoded until the first that is not 1 (ok && ...), no name decoded");
        allow("lib/joust/keyed.ak|only_burns|aiken/collection/list.foldl", VG + "2399 onlyBurns' while loop: every token's quantity"
                + " decoded, its name only for a burn of one (q != -1 || isKeyToken(n))");
        // objects.ak
        allow("lib/joust/objects.ak|admitted_by|aiken/collection/list.foldl", VG + "1292 admittedBy_<T>: for (var in : tx.inputs())"
                + " reads every input's resolved() (forced here by choose_data), the redeemer only of a state input of `into` before"
                + " the match");
        allow("lib/joust/objects.ak|admitted_by|aiken/collection/list.has", "not transaction data: tags is the generated list of the"
                + " @Admits constructors for the owned type (a constant; JuLC's tag == a || tag == b)");
        allow("lib/joust/objects.ak|arrives_here|aiken/collection/list.foldl", VG + "1309 arrivesHere_<T>: for (var in : tx.inputs())"
                + " reads every input's resolved() (forced here by choose_data), the redeemer only of a state input holding the"
                + " object before the match");
        allow("lib/joust/objects.ak|arrives_here|aiken/collection/list.has", "not transaction data: tags is the generated list of the"
                + " move constructors for the owned type (a constant; JuLC's tag == a || tag == b)");
        allow("lib/joust/objects.ak|first_holding|aiken/collection/list.foldl", VG + "2313 sharedState: for (var ref :"
                + " tx.referenceInputs()) reads every reference input's resolved() (forced here by choose_data), the first holder kept");
        allow("lib/joust/objects.ak|spent_with|aiken/collection/pairs.get_first", VG + "1295 admittedBy's (and 1312 arrivesHere's)"
                + " tx.redeemers().get(Spending(in.outRef())): the first matching key, as get_first; no redeemer fails on both");
        allow("lib/joust/objects.ak|with_refs|cardano/assets.from_lovelace", FIXTURE + "the output of a Transaction for the"
                + " shared-state tests");
        allow("lib/joust/objects.ak|with_refs|cardano/transaction.placeholder", FIXTURE + "a Transaction with reference inputs for"
                + " the shared-state tests");
        // purposes.ak
        allow("lib/joust/purposes.ak|field_count|aiken/collection/list.length", VG + "1012 fieldCount's while loop: every field"
                + " counted, none decoded");
        allow("lib/joust/purposes.ak|seed_of_previous|aiken/collection/list.foldl", VG + "999 seedOfPrevious: for (var in : inputs)"
                + " compares every out-ref, the output read only at `seed`, the last there kept");
        allow("lib/joust/purposes.ak|spent_output|aiken/collection/list.foldl", VG + "982 spentOutput: for (var in : inputs) compares"
                + " every out-ref, the last at `ref` kept, after the first input's resolved() (inputs.head().resolved())");
        // Private test fixtures (#234 final pass D54: the scan reads every declaration but the tests): not pub, defined
        // among the module's tests, called only by them; each builds a transaction or a value and reads none.
        allow("lib/joust/context.ak|signed|cardano/transaction.placeholder", FIXTURE + "a Transaction for the signature and interval tests");
        allow("lib/joust/instance.ak|holding|cardano/assets.from_lovelace", FIXTURE + "the state output's value for the lifecycle tests");
        allow("lib/joust/instance.ak|holding|cardano/assets.add", FIXTURE + "the state output's value for the lifecycle tests");
        allow("lib/joust/instance.ak|spending|cardano/transaction.placeholder", FIXTURE + "a Transaction spending the state for the lifecycle tests");
        allow("lib/joust/payout.ak|paying|cardano/assets.from_lovelace", FIXTURE + "a payout output for the paid tests");
        allow("lib/joust/auth.ak|signed_by|cardano/transaction.placeholder", FIXTURE + "a Transaction for the quorum tests");
        allow("lib/joust/auth.ak|withdrawing|cardano/transaction.placeholder", FIXTURE + "a Transaction for the authorization tests");
        allow("lib/joust/reads.ak|at|aiken/collection/list.foldl", FIXTURE + "a reference input's value, folded from the test's literal tokens");
        allow("lib/joust/reads.ak|at|cardano/assets.from_lovelace", FIXTURE + "a reference input's value for the foreign-state tests");
        allow("lib/joust/reads.ak|at|cardano/assets.add", FIXTURE + "a reference input's value for the foreign-state tests");
        allow("lib/joust/reads.ak|reading|cardano/transaction.placeholder", FIXTURE + "a Transaction for the foreign-state tests");
        // generated validators
        allow("validators|spend|aiken/collection/list.foldl(self.inputs, None, fn…)", VG + "493 ContextsLib.findOwnInput (julc-stdlib ContextsLib.java:145): every input read, the last match kept, as the fold");
        allow("validators|mint|[]:let ok__N = instance.inline_datum(output) == initial_data && instance.datum_fits(initial, max_datum_bytes)",
                VG + "467 Builtins.equalsData(OutputLib.getInlineDatum(out), initial): no empty-list test but the init's whole datum"
                + " compared, as JuLC compares it; the scan counts initial_data as a possible empty list only because funds, an"
                + " argument of the init, has deposits: [] (#234 V211: a name whose right side holds an empty list is one)");
        // #262 C309: the M4 project's generated validators (examples:dsl-aiken-m4).
        // #262 C326: each keyed by its call (the receiver and the arguments): the vote-map lookup, the per-action lookup and the
        // loop over this voter's ballot, never another reader of the handler.
        allow("validators|vote|aiken/collection/pairs.get_first(self.votes, voter)", VG + "1136 a vote handler's `tx.votes().get(voter)`: MapType.get returns the"
                + " first entry with an equal key, as pairs.get_first; the ledger's votes map has one entry per voter");
        allow("validators|vote|aiken/collection/pairs.get_first(mine, p.1st)", VG + "1140 `mine.get(id)` for each action id of this voter's"
                + " ballot: MapType.get returns the first entry with an equal key, as pairs.get_first; p.1st is that entry's own key, so"
                + " the first entry with it is found in both");
        allow("validators|vote|[]:let ok__N = mine != []", VG + "1137 `!mine.isEmpty()`: this voter's votes, one at least");
        allow("validators|vote|aiken/collection/list.all(mine, fn…)", VG + "1139 the loop `all = all && decide(...)` over this voter's votes: after the first"
                + " false neither build evaluates a later vote's decide (JuLC's && skips it, list.all stops), and the keys of a map's pairs"
                + " are read alike");
        allow("validators|j__settle|[]:let paid = payouts == [] || payout.paid(self.outputs, own.output_reference, payouts)", VG + "1896 `payouts.isEmpty()"
                + " || payoutsPaid(...)`: the payouts are the transition's result, not transaction data; the outputs are read by payout.paid");
        // #262 (after #253's merge: its scanner binds a cast and a constructor pattern over a possibly empty name, and a
        // name bound to a call whose argument holds `deposits: []` is one): Safes' Value and datum equalities, none an
        // empty-list test of transaction data. Both sides are values the arm computes (the transition's result, the
        // redeemer's offered value, the Holding it builds) compared whole as Data, as JuLC compares them.
        allow("validators|mint|[]:let ok__N = value.data(accepted_v) == value.data(offered_in)", VG + "1522 acceptedLocal's"
                + " `Builtins.equalsData(Builtins.valueData(acceptedV), offered)`: an owned creation's accepted value against the"
                + " redeemer's offered value, both whole; accepted_v counts as possibly empty only through funds' deposits: []");
        allow("validators|mint|[]:let ok__N = instance.inline_datum(output) == held && instance.datum_fits(held, max_datum_bytes)",
                VG + "1639 `Builtins.equalsData(OutputLib.getInlineDatum(out), held) && datumFits(held)`: an owned creation's output"
                + " datum against the Holding it builds; held counts as possibly empty only through funds' deposits: []");
        allow("validators|j__settle|[]:let accepted_ok = !accepts || value.data(accepted_v) == value.data(assets_in)", VG + "1880"
                + " `!accepts || Builtins.equalsData(Builtins.valueData(acceptedV), assetsIn)`: the settle's accepted value against the"
                + " offered one (I31), both whole");
        allow("validators|j__settle|[]:value.data(expected) == value.data(value.asset(policy, id, 1)) && instance.ledger_quantity(",
                VG + "1893 a destroy's `Builtins.equalsData(Builtins.valueData(expected), Builtins.valueData(insertCoin(policy, id, 1)))"
                + " && assetOf(tx.mint(), policy, id) == -1`: the computed value against exactly the burned token, whole");
        // generated transitions (.jsc bodies)
        allow("transitions|*|aiken/collection/list.any", JSC + JE + "1816 any is `body || rec`, which stops at the first true, as list.any");
        allow("transitions|*|aiken/collection/list.all", JSC + JE + "1817 all is `body && rec`, which stops at the first false, as list.all");
        allow("transitions|*|aiken/collection/list.find", JSC + JE + "1818 find returns at the first match, as list.find");
        allow("transitions|*|aiken/collection/list.has", JSC + JE + "2172 has stops at the first equal element");
        // #262 C309: also a receiving action's deposits (MapInbox's credit): Funds, which the validator builds from its claims
        // before the transition.
        allow("transitions|*|aiken/collection/list.length", JSC + JE + "1722 length is size(), which walks every element, as list.length");
        allow("transitions|*|aiken/collection/list.is_empty", JSC + JE + "1723 isEmpty() (JulcList, a null test of the head), as list.is_empty");
        allow("transitions|*|aiken/collection/list.foldl", JSC + "a fold over a .jsc list reads every element on both");
        allow("transitions|*|aiken/collection/list.reverse", JSC + "a list built by a .jsc loop, reversed");
        allow("transitions|*|aiken/collection/list.map", JSC + "a .jsc map reads every element on both");
    }

    @Test
    void everyTransactionReader_isOnTheAllowList_withItsCitation() throws IOException {
        // #262 C309: the M1 kept project (examples:dsl-aiken) and the M4 one (examples:dsl-aiken-m4: its validators,
        // transitions and the .jsc library blocks they hold), each scanned, their modules asserted found.
        var m1 = sources(AikenLegs.keptProject());
        var m4 = sources(m4Project());
        for (String c : System.getProperty("joust.aiken.m4.contracts", "").split(",")) {
            if (c.isBlank()) continue;
            String dir = "org/julclang/state/examples/dsl/" + snake(c);
            assertTrue(m4.containsKey("validators/" + dir + "/script.ak"), "the M4 project's validator of " + c + " was scanned");
            assertTrue(m4.containsKey("lib/" + dir + "/transitions.ak"), "the M4 project's transitions of " + c + " were scanned");
        }
        assertTrue(m4.keySet().stream().filter(k -> k.startsWith("validators/")).count() >= 11, "the M4 validators: " + m4.keySet());
        // The library blocks: Shop's fees functions are in its transitions module.
        assertTrue(m4.getOrDefault("lib/org/julclang/state/examples/dsl/shop/transitions.ak", "").contains("pub fn lib__org_julclang_state_examples_dsl__fees__total("),
                "Shop's transitions hold the fees library block");
        // One support library for both: the M4 project's lib/joust is the M1 project's.
        m4.forEach((rel, text) -> {
            if (rel.startsWith("lib/joust/")) assertEquals(m1.get(rel), text, "the support module " + rel + " is the same in both projects");
        });
        // The M4 project's support modules are the M1 project's (asserted above): every one of them is scanned, joust/bigmap
        // and the M2/M3 modules (address, auth, effects, objects, purposes, reads, value) with m3c's entries (#245).
        var problems = audit(List.of(m1), List.of(m4), REPORT);
        assertEquals(List.of(), problems, "ADR-0026 D10 rule 9 (static reader allow-list)");
    }

    /** #262 C309: a generated reader not on the allow-list fails the audit (here an ordered reader in a validator). */
    @Test
    void anUncitedGeneratedReader_failsTheAudit() throws IOException {
        var m1 = sources(AikenLegs.keptProject());
        var bad = new TreeMap<>(m1);
        bad.put("validators/org/julclang/state/examples/dsl/uncited/script.ak", """
                use cardano/assets
                use cardano/transaction.{Transaction}

                validator uncited {
                  mint(_redeemer: Data, policy: ByteArray, self: Transaction) {
                    assets.policies(self.mint) != []
                  }
                }
                """);
        var problems = audit(List.of(m1), List.of(bad));
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|cardano/assets.policies")), problems.toString());
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|[]:")), problems.toString());
        assertEquals(List.of(), audit(List.of(m1), List.of()).stream().filter(x -> !x.startsWith("stale allow-list entry")).toList(),
                "the M1 project alone has no unlisted reader");
    }

    /**
     * #262 C321: a reader already cited for one generated call site (the vote handler's {@code list.all} over this voter's
     * votes, and the spend handler's {@code list.foldl} over the inputs) fails the audit in an unrelated arm: here
     * {@code list.all} over the transaction's inputs in a mint handler and {@code list.foldl} in a top-level function. The
     * citations name a generated operation, never a reader anywhere in a validator.
     */
    @Test
    void aCitedReaderInAnUnrelatedArm_failsTheAudit() throws IOException {
        var m1 = sources(AikenLegs.keptProject());
        var m4 = sources(m4Project());
        var bad = new TreeMap<>(m4);
        bad.put("validators/org/julclang/state/examples/dsl/unrelated/script.ak", """
                use aiken/collection/list
                use cardano/assets.{PolicyId}
                use cardano/transaction.{Transaction}

                fn count(self: Transaction) -> Int {
                  list.foldl(self.inputs, 0, fn(_i, n) { n + 1 })
                }

                validator unrelated {
                  mint(_redeemer: Data, policy: PolicyId, self: Transaction) {
                    list.all(self.inputs, fn(i) { i.output.address.payment_credential != policy }) && count(self) > 0
                  }
                }
                """);
        var problems = audit(List.of(m1), List.of(bad));
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|mint|aiken/collection/list.all(self.inputs, fn…) ")), problems.toString());
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|count|aiken/collection/list.foldl(self.inputs, 0, fn…) ")), problems.toString());
        // The control: the same projects without the unrelated validator pass.
        assertEquals(List.of(), audit(List.of(m1), List.of(m4)));
    }

    /**
     * #262 C326 (Codex r3): a cited reader is keyed by its call, its receiver and arguments, so an unrelated reader in the
     * cited handler itself fails the audit: MapVotes' vote handler with {@code list.all} over the transaction's inputs, and
     * {@code pairs.get_first} over the redeemers, beside the cited {@code list.all(mine, …)} and
     * {@code pairs.get_first(self.votes, voter)}. The control: the unchanged project passes.
     */
    @Test
    void anUnrelatedReaderInTheCitedVoteHandler_failsTheAudit() throws IOException {
        var m1 = sources(AikenLegs.keptProject());
        var m4 = sources(m4Project());
        String file = m4.keySet().stream().filter(k -> k.endsWith("/map_votes/script.ak")).findFirst().orElseThrow();
        String votes = m4.get(file);
        String cited = "    expect j__bool(ok__3)\n";
        assertTrue(votes.contains(cited), "MapVotes' vote handler has its loop over this voter's ballot");
        var bad = new TreeMap<>(m4);
        bad.put(file, votes.replace(cited, cited
                + "    let unrelated = list.all(self.inputs, fn(i) { i.output.datum != NoDatum })\n"
                + "    expect Some(_r) = pairs.get_first(self.redeemers, Voting(voter))\n"
                + "    expect unrelated\n"));
        var problems = audit(List.of(m1), List.of(bad));
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|vote|aiken/collection/list.all(self.inputs, fn…) ")), problems.toString());
        assertTrue(problems.stream().anyMatch(x -> x.startsWith("not on the allow-list: validators|vote|aiken/collection/pairs.get_first(self.redeemers, Voting(voter)) ")),
                problems.toString());
        assertEquals(List.of(), audit(List.of(m1), List.of(m4)), "the control: the cited calls alone");
    }

    static Path m4Project() {
        Path work = Path.of(AikenLegs.prop("joust.aiken.m4.work"));
        try (var s = Files.list(work)) {
            var dirs = s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("project-")).toList();
            if (dirs.size() != 1) throw new IllegalStateException("expected one kept M4 project in " + work + ", found " + dirs);
            return dirs.get(0);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String snake(String c) {
        return c.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    /** A kept project's {@code .ak} sources by path relative to it (its build directory left out). */
    static TreeMap<String, String> sources(Path project) throws IOException {
        var sources = new TreeMap<String, String>();
        try (Stream<Path> s = Files.walk(project)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".ak") && !project.relativize(x).startsWith("build")).sorted().toList()) {
                sources.put(project.relativize(p).toString().replace('\\', '/'), Files.readString(p));
            }
        }
        assertFalse(sources.isEmpty(), "no sources in " + project);
        return sources;
    }

    /** Rule 9 over the kept projects: every reader site on the allow-list, every entry used, the early readers cited. */
    static List<String> audit(List<? extends Map<String, String>> projects, List<? extends Map<String, String>> generatedOnly) {
        return audit(projects, generatedOnly, PROBE);
    }

    /**
     * #262 C313: the prefix of the authoritative audit's lines, the one CI's parser reads (check-aiken-parity.py RULE9),
     * and of a negative probe's, which the parser never reads: only the positive test reports as {@link #REPORT}.
     */
    static final String REPORT = "[aiken parity]", PROBE = "[aiken parity probe]";

    static List<String> audit(List<? extends Map<String, String>> projects, List<? extends Map<String, String>> generatedOnly, String prefix) {
        var found = new TreeMap<String, TreeSet<String>>();   // key -> where
        var problems = new java.util.ArrayList<String>();
        for (var sources : generatedOnly) {
            int n = 0;
            for (var e : sources.entrySet()) {
                String rel = e.getKey();
                if (rel.startsWith("lib/joust/")) continue;
                scan(rel.startsWith("validators/") ? "validators" : "transitions", rel, e.getValue(), found, problems);
                n++;
            }
            assertTrue(n > 0, "no generated module scanned");
            System.out.println(prefix + " rule 9: " + n + " generated modules scanned (validators, transitions with their library blocks, types)");
        }
        for (var sources : projects) {
            // The support modules the contracts reach: those their validators and transitions use, and what those use, in
            // turn (as m2c 2296c019 scopes it), asserted to include the core modules and joust/bigmap. Every support module is
            // scanned, reached or not (#245's list covers the M2 modules).
            var reached = new TreeSet<String>();
            var queue = new java.util.ArrayDeque<String>();
            sources.forEach((rel, text) -> {
                if (!rel.startsWith("lib/joust/")) queue.addAll(uses(text));
            });
            // M4 (F42 on ADR r26): joust/bigmap is in scope too, with what it uses.
            queue.add("bigmap");
            while (!queue.isEmpty()) {
                String m = queue.poll();
                String text = sources.get("lib/joust/" + m + ".ak");
                assertNotNull(text, "a used support module that is not in the project: joust/" + m);
                if (reached.add(m)) queue.addAll(uses(text));
            }
            assertTrue(reached.containsAll(List.of("context", "instance", "bigmap")), "the contracts reach the core modules: " + reached);
            System.out.println(prefix + " rule 9: support modules in scope " + reached);
            // m3c (#245): every support module is scanned, reached or not (the M2 modules' entries are on this list).
            sources.forEach((rel, text) -> {
                String file = rel.startsWith("validators/") ? "validators" : rel.startsWith("lib/joust/") ? rel : "transitions";
                scan(file, rel, text, found, problems);
            });
        }
        found.forEach((k, where) -> {
            String why = ALLOW.get(k);
            if (why == null) problems.add("not on the allow-list: " + k + " (" + where + ")");
        });
        ALLOW.forEach((k, why) -> {
            if (!found.containsKey(k)) problems.add("stale allow-list entry: " + k);
            String call = k.substring(k.lastIndexOf('|') + 1);
            if (EARLY.matcher(call).matches() && !CITATION.matcher(why).find()) {
                problems.add("an early-exit or ordered reader without a JuLC citation: " + k);
            }
        });
        System.out.println(prefix + " rule 9: " + (projects.size() + generatedOnly.size()) + " kept project(s) scanned");
        System.out.println(prefix + " rule 9: " + found.size() + " reader sites, " + ALLOW.size() + " allow-list entries, " + problems.size()
                + " problems");
        problems.forEach(x -> System.out.println(prefix + "   RULE 9: " + x));
        return problems;
    }

    /** A token of an Aiken source: an identifier, a number, a string, or an operator or punctuation. */
    /**
     * #262 C326: the call at {@code open} (its opening parenthesis), as its arguments in order, each its tokens' text
     * ({@code self.votes}, {@code p.1st}; an anonymous function {@code fn…}): {@code (self.votes, voter)}; {@code "(?)"}
     * when no call follows (a reader passed as a value: keyed apart from every call).
     */
    static String callSite(List<Tok> t, int open) {
        if (open >= t.size() || !t.get(open).is("(")) return "(?)";
        var args = new java.util.ArrayList<String>();
        var cur = new StringBuilder();
        boolean fn = false;
        int d = 0;
        for (int j = open + 1; j < t.size(); j++) {
            Tok x = t.get(j);
            if (x.kind() == 'p' && "([{".contains(x.text())) d++;
            if (x.kind() == 'p' && ")]}".contains(x.text())) {
                if (d == 0) {
                    if (cur.length() > 0 || fn) args.add(fn ? "fn…" : cur.toString());
                    return "(" + String.join(", ", args) + ")";
                }
                d--;
            }
            if (d == 0 && x.is(",")) {
                args.add(fn ? "fn…" : cur.toString());
                cur.setLength(0);
                fn = false;
                continue;
            }
            if (cur.length() == 0 && !fn && x.is("fn")) fn = true;
            if (!fn) cur.append(x.kind() == 's' ? "\"" + x.text() + "\"" : x.text());
        }
        return "(?)";
    }

    record Tok(String text, int line, char kind) {   // kind: 'i' identifier, 'n' number, 's' string, 'p' punctuation
        boolean is(String t) {
            return kind != 's' && text.equals(t);
        }
    }

    /** The support modules {@code text} uses ({@code use joust/<module>}, aliased or with an import list). */
    static List<String> uses(String text) {
        var out = new java.util.ArrayList<String>();
        Matcher m = Pattern.compile("(?m)^\\s*use\\s+joust/(\\w+)").matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    static final Pattern ITEM_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    static final Pattern MODULE_PART = Pattern.compile("[a-z][a-z0-9_]*");
    static final List<String> OPS = List.of("==", "!=", "|>", "->", "..", "<=", ">=", "&&", "||", "<-");

    /**
     * Aiken source as tokens (#234 final pass D54): line comments dropped, strings ({@code "…"}, {@code @"…"},
     * {@code #"…"}) kept whole, whitespace of any kind between tokens. An unterminated string is a problem.
     */
    static List<Tok> tokens(String rel, String text, List<String> problems) {
        var out = new java.util.ArrayList<Tok>();
        int line = 1, i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '"' || (c == '@' || c == '#') && i + 1 < n && text.charAt(i + 1) == '"') {
                int s = i, l = line;
                i += c == '"' ? 1 : 2;
                while (i < n && text.charAt(i) != '"') {
                    if (text.charAt(i) == '\\') i++;
                    else if (text.charAt(i) == '\n') line++;
                    i++;
                }
                if (i >= n) {
                    problems.add("rule 9: an unterminated string the scanner does not read: " + rel + ":" + l);
                    return out;
                }
                i++;
                out.add(new Tok(text.substring(s, i), l, 's'));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int s = i;
                while (i < n && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
                out.add(new Tok(text.substring(s, i), line, 'i'));
                continue;
            }
            if (Character.isDigit(c)) {
                int s = i;
                while (i < n && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
                out.add(new Tok(text.substring(s, i), line, 'n'));
                continue;
            }
            String two = i + 1 < n ? text.substring(i, i + 2) : "";
            if (OPS.contains(two)) {
                out.add(new Tok(two, line, 'p'));
                i += 2;
                continue;
            }
            out.add(new Tok(String.valueOf(c), line, 'p'));
            i++;
        }
        return out;
    }

    /**
     * The reader sites of one Aiken file (#234 final pass D45, D54). The file is read as tokens; its top-level
     * declarations are scanned wherever they stand (a {@code test} or {@code bench} declaration is skipped as a whole,
     * structurally; a comment marks nothing). Imports are resolved to canonical {@code module.function} identities (a
     * module alias, an unqualified import and its {@code as} alias, an import over several lines, any whitespace), and
     * every reference to a reading function counts, called or not (a function passed as a value is read through it as
     * well), as does every comparison with {@code []} in either operand order. A form the scanner does not understand (an
     * import it cannot parse, a {@code use} inside a declaration, unbalanced brackets, an unterminated string) is a
     * problem: the scan fails closed.
     */
    static void scan(String file, String rel, String text, Map<String, TreeSet<String>> found, List<String> problems) {
        List<Tok> t = tokens(rel, text, problems);
        String[] lines = text.split("\n", -1);
        var modules = new LinkedHashMap<String, String>();   // module alias -> module
        var values = new LinkedHashMap<String, String>();    // unqualified local name -> module.function
        var skip = new java.util.BitSet(t.size());           // imports and test declarations
        // Pass 1: the top-level structure (bracket depth), imports and test declarations.
        int depth = 0;
        for (int i = 0; i < t.size(); i++) {
            Tok k = t.get(i);
            if (k.kind() == 'p' && "{([".contains(k.text())) depth++;
            else if (k.kind() == 'p' && "})]".contains(k.text())) {
                if (--depth < 0) {
                    problems.add("rule 9: an unbalanced " + k.text() + " the scanner does not read: " + rel + ":" + k.line());
                    return;
                }
            } else if (k.is("use") && k.kind() == 'i') {
                if (depth != 0) {
                    problems.add("rule 9: a use inside a declaration the scanner does not read: " + rel + ":" + k.line());
                    continue;
                }
                int j = use(rel, t, i, modules, values, problems);
                if (j < 0) return;
                skip.set(i, j);
                i = j - 1;
            } else if (depth == 0 && k.kind() == 'i' && (k.is("test") || k.is("bench")) && (i == 0 || !t.get(i - 1).is("."))) {
                // The declaration's body: the first { outside its parentheses, to its matching }.
                int j = i + 1, paren = 0;
                while (j < t.size() && !(paren == 0 && t.get(j).is("{"))) {
                    if (t.get(j).is("(") || t.get(j).is("[")) paren++;
                    if (t.get(j).is(")") || t.get(j).is("]")) paren--;
                    j++;
                }
                int d = 0;
                for (; j < t.size(); j++) {
                    if (t.get(j).is("{")) d++;
                    if (t.get(j).is("}") && --d == 0) break;
                }
                if (j >= t.size()) {
                    problems.add("rule 9: a test declaration without its body's closing brace: " + rel + ":" + k.line());
                    return;
                }
                skip.set(i, j + 1);
                i = j;
            }
        }
        if (depth != 0) {
            problems.add("rule 9: unbalanced brackets the scanner does not read: " + rel);
            return;
        }
        // #234 D62: the names bound to the empty list (let/const name [: type] = [], or = another such name, to a fixed
        // point), so that a comparison with one is an empty-list test too. File-wide, whatever the scope: more sites, never fewer.
        // #234 D66, V211: a binding's right side is its whole expression (rhsEnd: across lines, through brackets, if/else and
        // operators). A plain name whose right side holds [] or such a name anywhere else (an if value, a call) may be the
        // empty list, so it is one too (more sites). A flat tuple of names binds element by element when its right side is a
        // tuple literal, and binds every name otherwise (a tuple from a call or a name, as a fold's accumulator: more sites).
        // Any other binding (a constructor, record or list pattern, a nested tuple, an expect) whose right side holds an empty
        // list is a problem, and so is a when whose subject holds one: the scanner fails closed.
        // Out of its reach, by construction: a when's patterns and a function's arguments (an empty list passed in).
        var empties = new java.util.HashSet<String>();
        var unread = new java.util.TreeSet<Integer>();
        var unreadWhen = new java.util.TreeSet<Integer>();
        for (boolean grew = true; grew; ) {
            grew = false;
            for (int i = 0; i + 1 < t.size(); i++) {
                if (skip.get(i)) continue;
                if (t.get(i).is("when") && t.get(i).kind() == 'i') {
                    int d = 0, k = i + 1;
                    for (; k < t.size() && !(d == 0 && t.get(k).is("is")); k++) {
                        if (t.get(k).kind() == 'p' && "([{".contains(t.get(k).text())) d++;
                        if (t.get(k).kind() == 'p' && ")]}".contains(t.get(k).text())) d--;
                        if (d < 0) break;
                    }
                    if (holdsEmpty(t, i + 1, k - 1, empties)) unreadWhen.add(t.get(i).line());
                    continue;
                }
                if (!(t.get(i).is("let") || t.get(i).is("const") || t.get(i).is("expect"))) continue;
                boolean plain = !t.get(i).is("expect") && t.get(i + 1).kind() == 'i'
                        && !(i + 2 < t.size() && (t.get(i + 2).is("(") || t.get(i + 2).is("{") || t.get(i + 2).is(".")));
                // #262 (M4): `expect name: Type = rhs` (a cast: the name is the right side's value) binds like a plain name.
                // JuLC reads the same value by a cast: ValidatorGenerator.java:526 `(Holding) (Object)
                // OutputLib.getInlineDatum(ownOut)` (Safes' `expect held: Holding = instance.inline_datum(own.output)`) and
                // ValidatorGenerator.java:1139 `for (var id : mine.keys())`, a GovernanceActionId (MapVotes' `expect action__:
                // GovernanceActionId = raw__action`).
                if (t.get(i).is("expect") && t.get(i + 1).kind() == 'i' && Character.isLowerCase(t.get(i + 1).text().charAt(0))
                        && i + 2 < t.size() && (t.get(i + 2).is(":") || t.get(i + 2).is("="))) plain = true;
                if (!plain) {
                    if (pattern(t, i + 1, empties, unread)) grew = true;
                    continue;
                }
                int j = i + 2;
                if (j < t.size() && t.get(j).is(":")) {
                    int d = 0;
                    for (j++; j < t.size() && !(d == 0 && t.get(j).is("=")); j++) {
                        if ("([{".contains(t.get(j).text()) && t.get(j).kind() == 'p') d++;
                        if (")]}".contains(t.get(j).text()) && t.get(j).kind() == 'p') d--;
                    }
                }
                if (j + 1 >= t.size() || !t.get(j).is("=")) continue;
                if (holdsEmpty(t, j + 1, rhsEnd(t, j + 1), empties) && empties.add(t.get(i + 1).text())) grew = true;
            }
        }
        for (int line : unread) problems.add("rule 9: a binding pattern the scanner does not read, with an empty list on its right: " + rel + ":" + line);
        for (int line : unreadWhen) problems.add("rule 9: a when the scanner does not read, with an empty list in its subject: " + rel + ":" + line);
        // Pass 2: the references in every declaration kept.
        String fn = "?";
        boolean inValidator = false;
        depth = 0;
        for (int i = 0; i < t.size(); i++) {
            if (skip.get(i)) continue;
            Tok k = t.get(i);
            if (k.kind() == 'p' && "{([".contains(k.text())) depth++;
            if (k.kind() == 'p' && "})]".contains(k.text())) depth--;
            if (depth == 0 && k.is("fn") && i + 1 < t.size() && t.get(i + 1).kind() == 'i') fn = t.get(i + 1).text();
            if (depth == 0 && k.is("validator")) inValidator = true;
            // #262 C321: a generated validator's readers are keyed by their call site, the top-level function or the
            // validator's handler (mint, spend, vote, ...) they stand in, so a citation covers that generated operation only.
            if (inValidator && depth == 1 && k.kind() == 'i' && i + 1 < t.size() && t.get(i + 1).is("(")) fn = k.text();
            String where = rel + ":" + k.line();
            String owner = file.startsWith("lib/joust/") || file.equals("validators") ? fn : "*";
            boolean afterDot = i > 0 && t.get(i - 1).is(".");
            if (k.kind() == 'i' && !afterDot && i + 2 < t.size() && t.get(i + 1).is(".") && t.get(i + 2).kind() == 'i') {
                String mod = modules.get(k.text());
                String member = t.get(i + 2).text();
                if (mod != null && reads(mod) && Character.isLowerCase(member.charAt(0)) || mod != null && reads(mod) && member.charAt(0) == '_') {
                    // #262 C326: a generated validator's reader is keyed by its call too (its receiver and arguments,
                    // callSite), so a citation covers that operation only, never another reader in the same handler.
                    String call = file.equals("validators") ? callSite(t, i + 3) : "";
                    found.computeIfAbsent(file + "|" + owner + "|" + mod + "." + member + call, x -> new TreeSet<>()).add(where);
                }
            }
            if (k.kind() == 'i' && !afterDot && values.containsKey(k.text()) && !(i + 1 < t.size() && t.get(i + 1).is(":"))) {
                String canonical = values.get(k.text());
                if (reads(canonical.substring(0, canonical.lastIndexOf('.')))) {
                    String call = file.equals("validators") ? callSite(t, i + 1) : "";
                    found.computeIfAbsent(file + "|" + owner + "|" + canonical + call, x -> new TreeSet<>()).add(where);
                }
            }
            boolean cmp = k.is("==") || k.is("!=");
            // #245 r3 C111: each operand of the comparison as a whole balanced span, across continued lines and through
            // brackets (xs ==\n  defaults().1st; xs == (empty)): a site when the span holds [], a name bound to the empty
            // list or a tuple projection, anywhere in it (more sites, never fewer).
            boolean operandEmpty = cmp && (holdsEmpty(t, operandSpan(t, i, 1), empties) || holdsEmpty(t, operandSpan(t, i, -1), empties));
            if (operandEmpty) {
                String code = k.line() - 1 < lines.length ? lines[k.line() - 1] : "";
                int comment = commentStart(code);
                // #245 V503: a generated check's local (ok__5) is keyed without its number, which a renumbering changes.
                String site = (comment < 0 ? code : code.substring(0, comment)).strip().replaceAll("\\bok__\\d+\\b", "ok__N");
                found.computeIfAbsent(file + "|" + owner + "|[]:" + site,
                        x -> new TreeSet<>()).add(where);
            }
        }
    }

    /**
     * #234 D66, V211: the binding pattern starting at {@code p} (after let, const or expect), up to its {@code =} at depth 0.
     * A flat tuple of names bound to a tuple of as many expressions adds each name whose expression holds {@code []} or an
     * empty name to {@code empties}; bound to anything else that holds one (a call, a name), it adds every name (true when
     * one was new). Any other pattern whose right side (its whole expression) holds one records its line in {@code unread}.
     */
    static boolean pattern(List<Tok> t, int p, java.util.Set<String> empties, java.util.Set<Integer> unread) {
        int eq = p, d = 0;
        for (; eq < t.size() && !(d == 0 && t.get(eq).is("=")); eq++) {
            if (t.get(eq).kind() == 'p' && "([{".contains(t.get(eq).text())) d++;
            if (t.get(eq).kind() == 'p' && ")]}".contains(t.get(eq).text())) d--;
            if (d < 0 || t.get(eq).is("let") || t.get(eq).is("const") || t.get(eq).is("expect")) return false;
        }
        if (eq + 1 >= t.size()) return false;
        // The right side: its whole expression (V211: across lines).
        int r = eq + 1, end = rhsEnd(t, r);
        // A flat tuple of names (or _) on both sides, as many elements each.
        var names = elements(t, p, eq - 1);
        if (names != null && names.stream().allMatch(x -> x.size() == 1 && t.get(x.get(0)).kind() == 'i')) {
            var values = elements(t, r, end);
            boolean grew = false;
            for (int k = 0; k < names.size(); k++) {
                String name = t.get(names.get(k).get(0)).text();
                // #245 C89: a tuple from anything but a literal (a call, a name, a fold) may hold an empty list in any
                // element, whether or not its expression shows one: every name it binds is taken as empty (more sites).
                boolean empty = values != null && values.size() == names.size()
                        ? holdsEmpty(t, values.get(k).get(0), values.get(k).get(values.get(k).size() - 1), empties)
                        : true;
                if (empty && !name.equals("_") && empties.add(name)) grew = true;
            }
            return grew;
        }
        // #262 (M4): a constructor or record pattern (`Some(x)`, `Holding { instance: i, value: v }`) over anything but a
        // literal empty list (a call, a name, a projection): as a tuple from a call (C89), every name it binds is taken as
        // empty (more sites). A field label (a name before `:`) binds nothing. With a literal [] on its right it stays a
        // problem (V211: the scanner does not place the literal). JuLC reads the same values by an accessor or a lookup:
        // ValidatorGenerator.java:1140 `mine.get(id)` (MapVotes' `expect Some(first__) = pairs.get_first(mine, p.1st)`) and
        // the owned arm's `held.value()` on the Holding cast at ValidatorGenerator.java:526 (Safes' `let Holding {
        // instance: _, value: current } = held`).
        if (t.get(p).kind() == 'i' && Character.isUpperCase(t.get(p).text().charAt(0)) && holdsEmpty(t, r, end, empties)
                && !holdsLiteralEmpty(t, r, end)) {
            boolean grew = false;
            for (int k = p + 1; k < eq; k++) {
                Tok x = t.get(k);
                if (x.kind() != 'i' || !Character.isLowerCase(x.text().charAt(0)) || x.text().equals("_")) continue;
                if (k + 1 < eq && t.get(k + 1).is(":")) continue;   // a field label
                if (empties.add(x.text())) grew = true;
            }
            return grew;
        }
        if (holdsEmpty(t, r, end, empties)) unread.add(t.get(r).line());
        return false;
    }

    /** Whether t[from..to] holds a literal {@code []}. */
    static boolean holdsLiteralEmpty(List<Tok> t, int from, int to) {
        for (int k = from; k < to && k + 1 < t.size(); k++) if (t.get(k).is("[") && t.get(k + 1).is("]")) return true;
        return false;
    }

    /** Tokens that, ending a line, continue the expression on the next one; or, starting a line, continue the one before. */
    static final java.util.Set<String> ENDS_OPEN = java.util.Set.of("=", ",", "->", "|>", "&&", "||", "==", "!=", "<", ">", "<=", ">=",
            "+", "-", "*", "/", "%", ".", "..", "is", "if", "else", "when", "fn", "and", "or", "expect", "trace", "!", ":");
    static final java.util.Set<String> STARTS_ON = java.util.Set.of("|>", "&&", "||", "==", "!=", "<", ">", "<=", ">=", "+", "-", "*",
            "/", "%", ".", "..", "else", "is", "->");

    /**
     * #234 V211: the last token of the expression starting at {@code r} (a binding's right side): through balanced brackets,
     * and onto the next line while a line ends open (an operator, a comma, if, else, ...) or the next starts with an operator
     * or else; it ends before a closing bracket of an enclosing expression. Reading too far only adds empties or problems.
     */
    static int rhsEnd(List<Tok> t, int r) {
        int d = 0;
        for (int k = r; k < t.size(); k++) {
            Tok x = t.get(k);
            if (k > r && d == 0 && x.line() != t.get(k - 1).line()) {
                Tok prev = t.get(k - 1);
                if (!(prev.kind() != 's' && ENDS_OPEN.contains(prev.text())) && !(x.kind() != 's' && STARTS_ON.contains(x.text()))) return k - 1;
            }
            if (x.kind() == 'p' && "([{".contains(x.text())) d++;
            if (x.kind() == 'p' && ")]}".contains(x.text()) && --d < 0) return k - 1;
        }
        return t.size() - 1;
    }

    /** The elements of a parenthesised tuple t[from..to] (token indices per element), or null if it is not one. */
    static List<List<Integer>> elements(List<Tok> t, int from, int to) {
        if (to <= from || !t.get(from).is("(") || !t.get(to).is(")")) return null;
        var out = new java.util.ArrayList<List<Integer>>();
        var cur = new java.util.ArrayList<Integer>();
        int d = 0;
        for (int k = from + 1; k < to; k++) {
            Tok x = t.get(k);
            if (x.kind() == 'p' && "([{".contains(x.text())) d++;
            if (x.kind() == 'p' && ")]}".contains(x.text())) d--;
            if (d < 0) return null;
            if (d == 0 && x.is(",")) {
                if (cur.isEmpty()) return null;
                out.add(cur);
                cur = new java.util.ArrayList<>();
            } else cur.add(k);
        }
        if (d != 0) return null;
        if (!cur.isEmpty()) out.add(cur);
        return out.size() >= 2 ? out : null;
    }

    /** Tokens that end a comparison's operand at its own depth. */
    static final java.util.Set<String> OPERAND_ENDS = java.util.Set.of("==", "!=", "&&", "||", ",", "->", "=", "{", "}", "if", "else",
            "let", "expect", "when", "is", "and", "or", "<", ">", "<=", ">=");

    /**
     * #245 r2 C98: whether the operand of the comparison at {@code i}, on its right ({@code dir} 1) or its left (-1), holds a
     * tuple projection ({@code .} then an ordinal) at any depth inside it: the operand runs to the first token at its own
     * depth that ends it (an operator of lower precedence, a separator, a brace) or to a bracket closing outside it.
     */
    static boolean operandProjects(List<Tok> t, int i, int dir) {
        int d = 0;
        for (int k = i + dir; k >= 0 && k < t.size(); k += dir) {
            Tok x = t.get(k);
            boolean open = x.kind() == 'p' && (dir > 0 ? "([" : ")]").contains(x.text());
            boolean close = x.kind() == 'p' && (dir > 0 ? ")]" : "([").contains(x.text());
            if (open) d++;
            else if (close) {
                if (d == 0) return false;
                d--;
            } else if (d == 0 && OPERAND_ENDS.contains(x.text())) {
                return false;
            }
            if (x.is(".") && k + 1 < t.size() && ordinal(t.get(k + 1))) return true;
            if (d == 0 && k != i + dir && x.line() != t.get(i).line()) return false;
        }
        return false;
    }

    /**
     * #245 r3 C111: the token span {from, to} of the operand of the comparison at {@code i}, on its right ({@code dir} 1) or
     * its left (-1): through balanced brackets, onto another line while the line ends open or the next starts with an
     * operator (as {@link #rhsEnd} reads), up to the first token at its own depth that ends it ({@link #OPERAND_ENDS}) or a
     * bracket closing outside it. Empty (from > to) when nothing is there.
     */
    static int[] operandSpan(List<Tok> t, int i, int dir) {
        int d = 0, last = i;
        for (int k = i + dir; k >= 0 && k < t.size(); k += dir) {
            Tok x = t.get(k);
            if (d == 0 && x.line() != t.get(k - dir).line()) {
                Tok before = dir > 0 ? t.get(k - 1) : x, after = dir > 0 ? x : t.get(k + 1);
                if (!(before.kind() != 's' && ENDS_OPEN.contains(before.text())) && !(after.kind() != 's' && STARTS_ON.contains(after.text()))) break;
            }
            boolean open = x.kind() == 'p' && (dir > 0 ? "([" : ")]").contains(x.text());
            boolean close = x.kind() == 'p' && (dir > 0 ? ")]" : "([").contains(x.text());
            if (open) d++;
            else if (close) {
                if (d == 0) break;
                d--;
            } else if (d == 0 && x.kind() != 's' && OPERAND_ENDS.contains(x.text())) {
                break;
            }
            last = k;
        }
        return dir > 0 ? new int[]{i + 1, last} : new int[]{last, i - 1};
    }

    static boolean holdsEmpty(List<Tok> t, int[] span, java.util.Set<String> empties) {
        return span[0] <= span[1] && holdsEmpty(t, span[0], span[1], empties);
    }

    /** A tuple projection's ordinal ({@code 1st}, {@code 2nd}, {@code 3rd}, {@code 4th}, ...). */
    static boolean ordinal(Tok x) {
        return x.kind() == 'n' && x.text().matches("\\d+(st|nd|rd|th)");
    }

    /** Whether t[from..to] holds {@code []} or a name bound to the empty list. */
    static boolean holdsEmpty(List<Tok> t, int from, int to, java.util.Set<String> empties) {
        for (int k = from; k <= to && k < t.size(); k++) {
            if (t.get(k).is("[") && k + 1 < t.size() && t.get(k + 1).is("]")) return true;
            // #245 r2 C98: a tuple projection (of a name, a call or a grouped expression) may be an empty list whatever the
            // tuple was bound to: a binding whose value holds one is a possibly empty name.
            if (t.get(k).is(".") && k + 1 <= to && k + 1 < t.size() && ordinal(t.get(k + 1))) return true;
            if (t.get(k).kind() == 'i' && empties.contains(t.get(k).text()) && !(k > 0 && t.get(k - 1).is("."))) return true;
        }
        return false;
    }

    /** The column a line comment starts at in {@code line}, outside strings, or -1. */
    static int commentStart(String line) {
        boolean str = false;
        for (int i = 0; i + 1 < line.length(); i++) {
            char c = line.charAt(i);
            if (str && c == '\\') i++;
            else if (c == '"') str = !str;
            else if (!str && c == '/' && line.charAt(i + 1) == '/') return i;
        }
        return -1;
    }

    /**
     * One {@code use} at token {@code i}: {@code use a/b/c}, then {@code .{items}} and {@code as alias}, each optional;
     * an item is {@code name} or {@code name as alias}, a trailing comma allowed. Returns the index after the statement,
     * or -1 (a problem recorded) when the form is not one of these.
     */
    static int use(String rel, List<Tok> t, int i, Map<String, String> modules, Map<String, String> values, List<String> problems) {
        int line = t.get(i).line(), j = i + 1;
        var mod = new StringBuilder();
        while (true) {
            if (j >= t.size() || !MODULE_PART.matcher(t.get(j).text()).matches() || t.get(j).kind() != 'i') return fail(rel, line, "a module path", problems);
            mod.append(t.get(j++).text());
            if (j < t.size() && t.get(j).is("/")) {
                mod.append('/');
                j++;
            } else break;
        }
        String module = mod.toString();
        var items = new java.util.ArrayList<String[]>();
        if (j < t.size() && t.get(j).is(".")) {
            if (j + 1 >= t.size() || !t.get(j + 1).is("{")) return fail(rel, line, "an import list", problems);
            j += 2;
            while (true) {
                if (j >= t.size()) return fail(rel, line, "an import list without its closing brace", problems);
                if (t.get(j).is("}")) { j++; break; }
                Tok name = t.get(j);
                if (name.kind() != 'i' || !ITEM_NAME.matcher(name.text()).matches()) return fail(rel, line, "an imported name", problems);
                String alias = null;
                j++;
                if (j < t.size() && t.get(j).is("as")) {
                    if (j + 1 >= t.size() || t.get(j + 1).kind() != 'i') return fail(rel, line, "an imported name's alias", problems);
                    alias = t.get(j + 1).text();
                    j += 2;
                }
                items.add(new String[]{name.text(), alias});
                if (j < t.size() && t.get(j).is(",")) j++;
                else if (!(j < t.size() && t.get(j).is("}"))) return fail(rel, line, "a separator in an import list", problems);
            }
        }
        String alias = module.substring(module.lastIndexOf('/') + 1);
        if (j < t.size() && t.get(j).is("as")) {
            if (j + 1 >= t.size() || t.get(j + 1).kind() != 'i' || !MODULE_PART.matcher(t.get(j + 1).text()).matches()) {
                return fail(rel, line, "a module alias", problems);
            }
            alias = t.get(j + 1).text();
            j += 2;
        }
        // The statement ends here: the next token starts another declaration, on a later line.
        if (j < t.size() && t.get(j).line() == t.get(j - 1).line()) return fail(rel, line, "the end of the import", problems);
        modules.put(alias, module);
        for (String[] it : items) {
            if (Character.isLowerCase(it[0].charAt(0)) || it[0].charAt(0) == '_') values.put(it[1] != null ? it[1] : it[0], module + "." + it[0]);
        }
        return j;
    }

    static int fail(String rel, int line, String what, List<String> problems) {
        problems.add("rule 9: an import form the scanner does not read (" + what + "): " + rel + ":" + line);
        return -1;
    }

    // ---- the scanner's own cases (#234 final pass D45): aliases, multiline imports, indirect references, fail closed

    static Map<String, TreeSet<String>> scanned(String text, List<String> problems) {
        var found = new TreeMap<String, TreeSet<String>>();
        scan("lib/joust/instance.ak", "lib/joust/instance.ak", text, found, problems);
        return found;
    }

    @Test
    void anAliasedUnqualifiedImport_isResolvedToItsFunction() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list.{any as some}

                pub fn check(xs: List<Int>) -> Bool {
                  some(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void aMultilineImport_isRead() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list.{
                  any,
                  foldl,
                }

                pub fn check(xs: List<Int>) -> Bool {
                  any(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void indirectReferences_andAModuleAlias_areReaderSites() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list as l
                use aiken/collection/pairs.{get_first as first}

                pub fn check(xs: List<Int>, ps: Pairs<Int, Int>) -> Bool {
                  let f = l.any
                  apply(first, ps) && f(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any",
                "lib/joust/instance.ak|check|aiken/collection/pairs.get_first"), found.keySet());
    }

    @Test
    void importFormsTheScannerDoesNotRead_failClosed() {
        for (String text : List.of("use aiken/collection/list.{any as}\n", "use aiken/collection/list.{any all}\n",
                "use aiken/collection/list.{\n  any,\n", "use aiken/collection/list.{any}.{all}\n", "use Aiken/List\n")) {
            var problems = new java.util.ArrayList<String>();
            scanned(text, problems);
            assertFalse(problems.isEmpty(), "not refused: " + text);
        }
    }

    @Test
    void aFunctionAfterTheTests_isScanned_andEachTestIsSkippedWhole() {
        // #234 final pass D54: no comment ends the scan; test declarations are skipped structurally, wherever they stand.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list

                // ---- tests

                test reads_in_a_test() {
                  list.any([1], fn(x) { x > 0 })
                }

                test fails_with_braces() fail {
                  let f = fn(x) { list.all(x, fn(y) { y > 0 }) }
                  f([])
                }

                pub fn good(xs: List<Int>) -> Bool {
                  list.any(xs, fn(x) { x > 0 })
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|good|aiken/collection/list.any"), found.keySet());
    }

    @Test
    void anEmptyListComparison_isASite_inEitherOperandOrder() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn left(xs: List<Int>) -> Bool {
                  [] == xs
                }

                pub fn right(xs: List<Int>) -> Bool {
                  xs != [] // a comment
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|left|[]:[] == xs", "lib/joust/instance.ak|right|[]:xs != []"), found.keySet());
    }

    @Test
    void anEmptyListComparison_throughALocalBinding_isASite_inEitherOperandOrder() {
        // #234 D62 (Codex): Aiken's formatter keeps these; each tests a list for emptiness as `xs == []` does.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn left(xs: List<Int>) -> Bool {
                  let empty: List<Int> = []
                  xs == empty
                }

                pub fn right(xs: List<Int>) -> Bool {
                  let none = []
                  none != xs
                }

                pub fn twice(xs: List<Int>) -> Bool {
                  let e = []
                  let f = e
                  xs == f
                }

                pub fn other(xs: List<Int>, ys: List<Int>) -> Bool {
                  let zs = [1]
                  xs == ys && xs != zs
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|left|[]:xs == empty", "lib/joust/instance.ak|right|[]:none != xs",
                "lib/joust/instance.ak|twice|[]:xs == f"), found.keySet());
    }

    @Test
    void anEmptyListComparison_throughATupleBinding_isASite_inEitherOperandOrder() {
        // #234 D66 (Codex): a tuple pattern binds element by element; Aiken's formatter keeps these.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn good(xs: List<Int>) -> Bool {
                  let (empty, other) = ([], [1])
                  xs == empty || other == [2]
                }

                pub fn swapped(xs: List<Int>) -> Bool {
                  let (other, none) = ([1], [])
                  none != xs && other != xs
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|good|[]:xs == empty || other == [2]", "lib/joust/instance.ak|swapped|[]:none != xs && other != xs"),
                found.keySet());
    }

    @Test
    void aBindingPatternTheScannerDoesNotRead_withAnEmptyList_isAProblem() {
        // #234 D66: fail closed on any other pattern whose right side holds an empty list (a list pattern, a nested tuple, an
        // expect), whatever the comparison's operand order; a pattern without one is no problem.
        var problems = new java.util.ArrayList<String>();
        scanned("""
                pub fn listed(xs: List<Int>) -> Bool {
                  let [empty, ..] = [[], [1]]
                  xs == empty
                }

                pub fn nested(xs: List<Int>) -> Bool {
                  let ((none, _), _) = (([], 1), 2)
                  none != xs
                }

                pub fn expected(xs: List<Int>) -> Bool {
                  expect [a, b] = [xs, []]
                  a == b
                }

                pub fn fine(xs: List<Int>) -> Bool {
                  let (a, b) = (xs, [1])
                  a == b
                }
                """, problems);
        assertEquals(3, problems.size(), problems.toString());
        assertTrue(problems.stream().allMatch(p -> p.startsWith("rule 9: a binding pattern the scanner does not read")), problems.toString());
        assertTrue(problems.get(0).endsWith(":2") && problems.get(1).endsWith(":7") && problems.get(2).endsWith(":12"), problems.toString());
    }

    @Test
    void aConstructorPattern_withAnEmptyListOnItsRight_isAProblem() {
        // #234 V211 (Fable): a pattern that starts with a name (a constructor) is a pattern, never a plain binding.
        var problems = new java.util.ArrayList<String>();
        scanned("""
                pub fn f(xs: List<Int>) -> Bool {
                  let Pair(empty, _) = Pair([], 1)
                  xs == empty
                }
                """, problems);
        assertEquals(List.of("rule 9: a binding pattern the scanner does not read, with an empty list on its right: lib/joust/instance.ak:2"),
                problems);
    }

    /**
     * #262 (M4's generated validators): a typed expect of one name binds like a plain name, and a constructor or record
     * pattern over a possibly empty name or projection binds each of its names as empty (not its field labels); every
     * comparison with them is then a site. With a literal [] on its right a constructor pattern stays a problem (V211).
     */
    @Test
    void aCastAndAConstructorPatternOverAName_bindTheirNamesAsEmpty() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn f(xs: List<Int>, p: (Data, Data)) -> Bool {
                  let raw = p.1st
                  expect cast: List<Int> = raw
                  xs == cast
                }

                pub fn g(xs: List<Int>, p: (Data, Data)) -> Bool {
                  expect Some(first) = lookup(xs, p.1st)
                  first != xs
                }

                pub fn h(xs: List<Int>, p: (Data, Data)) -> Bool {
                  expect held: Holding = p.2nd
                  let Holding { instance: _, value: current } = held
                  let label_only = instance == xs
                  current == xs && label_only
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|f|[]:xs == cast", "lib/joust/instance.ak|g|[]:first != xs",
                "lib/joust/instance.ak|h|[]:current == xs && label_only"), found.keySet());
    }

    @Test
    void aMultilineRightSide_isReadWhole() {
        // #234 V211: the right side runs past its first line (an open call), so its empty list is seen: each name of a tuple
        // bound to a call, and a plain name bound across lines, is an empty name.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn f(xs: List<Int>) -> Bool {
                  let (empty, _) =
                    pair(
                      [],
                      1,
                    )
                  xs == empty
                }

                pub fn g(xs: List<Int>) -> Bool {
                  let none =
                    []
                  xs == none
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|f|[]:xs == empty", "lib/joust/instance.ak|g|[]:xs == none"), found.keySet());
    }

    @Test
    void aTupleReboundFromAName_holdingAnEmptyList_bindsEveryName() {
        // #234 V211: let t = ([], 1) makes t a name that may hold the empty list; destructuring t binds each of its names as
        // one (the emitted transitions destructure a fold's accumulator so: let (payouts, events) = fx), so the comparison
        // is a site, in either operand order.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn f(xs: List<Int>) -> Bool {
                  let t = ([], 1)
                  let (empty, _) = t
                  xs == empty
                }

                pub fn g(xs: List<Int>) -> Bool {
                  let fx = list.foldl(xs, ([], []), fn(x, acc) { acc })
                  let (a, b) = fx
                  a != xs && b == [1]
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|f|[]:xs == empty", "lib/joust/instance.ak|g|[]:a != xs && b == [1]"), found.keySet());
    }

    @Test
    void aTupleFromACall_andAProjection_areSites() {
        // #245 C89 (Codex): a tuple from a call whose body is elsewhere binds every name as possibly empty, and a projection
        // compared with anything is a site, whatever the tuple was bound to.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                fn defaults() -> (List<Int>, Int) {
                  ([], 1)
                }

                pub fn f(xs: List<Int>) -> Bool {
                  let (empty, _) = defaults()
                  xs == empty
                }

                pub fn g(xs: List<Int>) -> Bool {
                  let t = (xs, 1)
                  xs == t.1st
                }

                pub fn h(xs: List<Int>, t: (List<Int>, Int)) -> Bool {
                  t.1st != xs
                }

                pub fn i(xs: List<Int>) -> Bool {
                  let t = defaults()
                  let empty = t.1st
                  xs == empty
                }

                pub fn j(xs: List<Int>) -> Bool {
                  xs == defaults().1st
                }

                pub fn k(xs: List<Int>) -> Bool {
                  (xs, 1).1st != xs
                }
                """, problems);
        assertEquals(List.of(), problems);
        // #245 r2 C98: a name bound to a projection (i), and a projection of a call (j) or of a grouped expression (k).
        assertEquals(java.util.Set.of("lib/joust/instance.ak|f|[]:xs == empty", "lib/joust/instance.ak|g|[]:xs == t.1st",
                "lib/joust/instance.ak|h|[]:t.1st != xs", "lib/joust/instance.ak|i|[]:xs == empty",
                "lib/joust/instance.ak|j|[]:xs == defaults().1st", "lib/joust/instance.ak|k|[]:(xs, 1).1st != xs"), found.keySet());
    }

    /**
     * #245 r3 C111 (Codex): a comparison's operand read whole, across a line break and through parentheses: a projection on
     * the next line, and an empty name in parentheses, each in both operand orders. A comparison of neither stays no site.
     */
    @Test
    void anOperandAcrossALineOrInParentheses_isReadWhole() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                fn defaults() -> (List<Int>, Int) {
                  ([], 1)
                }

                pub fn a(xs: List<Int>) -> Bool {
                  xs ==
                    defaults().1st
                }

                pub fn b(xs: List<Int>) -> Bool {
                  defaults().1st
                    == xs
                }

                pub fn c(xs: List<Int>) -> Bool {
                  let empty = defaults().1st
                  xs == (empty)
                }

                pub fn d(xs: List<Int>) -> Bool {
                  let empty = defaults().1st
                  (empty) != xs
                }

                pub fn e(xs: List<Int>, n: Int) -> Bool {
                  n ==
                    list.length(xs)
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|a|[]:xs ==", "lib/joust/instance.ak|b|[]:== xs",
                "lib/joust/instance.ak|c|[]:xs == (empty)", "lib/joust/instance.ak|d|[]:(empty) != xs"), found.keySet());
    }

    @Test
    void aNameBoundToAnIfValue_holdingAnEmptyList_isAnEmptyName() {
        // #234 V211: a plain name whose value holds [] anywhere (an if, across lines too) may be the empty list: its
        // comparisons are sites, in either operand order.
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                pub fn f(xs: List<Int>, c: Bool) -> Bool {
                  let empty = if c { [] } else { [] }
                  xs == empty
                }

                pub fn g(xs: List<Int>, c: Bool) -> Bool {
                  let maybe =
                    if c {
                      xs
                    } else {
                      []
                    }
                  maybe != xs
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|f|[]:xs == empty", "lib/joust/instance.ak|g|[]:maybe != xs"), found.keySet());
    }

    @Test
    void aWhenWhoseSubjectHoldsAnEmptyList_isAProblem() {
        // #234 V211: a when's patterns are out of the scanner's reach, so a subject holding an empty list (or an empty name)
        // fails closed; a when over other values is read as before.
        var problems = new java.util.ArrayList<String>();
        scanned("""
                pub fn f(xs: List<Int>) -> Bool {
                  when ([], 1) is {
                    (empty, _) -> xs == empty
                  }
                }

                pub fn g(xs: List<Int>) -> Bool {
                  let none = []
                  when none is {
                    _ -> True
                  }
                }

                pub fn h(xs: List<Int>) -> Bool {
                  when xs is {
                    [] -> True
                    _ -> False
                  }
                }
                """, problems);
        assertEquals(List.of("rule 9: a when the scanner does not read, with an empty list in its subject: lib/joust/instance.ak:2",
                "rule 9: a when the scanner does not read, with an empty list in its subject: lib/joust/instance.ak:9"), problems);
    }

    @Test
    void importsAndReferences_areReadWhateverTheirWhitespace() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("use\taiken/collection/list\nuse aiken/collection/pairs . { get_first }\n\n"
                + "pub fn check(xs: List<Int>, ps: Pairs<Int, Int>) -> Bool {\n  list .any(xs, fn(x) { x > 0 }) && list.\n    all(xs, fn(x) { x > 0 })"
                + " && get_first(ps, 1) == Some(1)\n}\n", problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of("lib/joust/instance.ak|check|aiken/collection/list.any", "lib/joust/instance.ak|check|aiken/collection/list.all",
                "lib/joust/instance.ak|check|aiken/collection/pairs.get_first"), found.keySet());
    }

    @Test
    void aStringOrACommentHoldsNoSite() {
        var problems = new java.util.ArrayList<String>();
        var found = scanned("""
                use aiken/collection/list

                pub fn check() -> ByteArray {
                  // list.any(xs, f)
                  @"list.any [] == x // not code"
                }
                """, problems);
        assertEquals(List.of(), problems);
        assertEquals(java.util.Set.of(), found.keySet());
    }

    @Test
    void unbalancedSourceAndAnUnterminatedString_failClosed() {
        for (String text : List.of("pub fn f() {\n  [1, 2\n}\n", "pub fn f() {\n  @\"open\n}\n", "pub fn f() {\n  use aiken/collection/list\n}\n",
                "test t() {\n  True\n")) {
            var problems = new java.util.ArrayList<String>();
            scanned(text, problems);
            assertFalse(problems.isEmpty(), "not refused: " + text);
        }
    }

    /** A stdlib module whose functions can read transaction data. */
    static boolean reads(String module) {
        return module.equals("aiken/collection/list") || module.equals("aiken/collection/pairs") || module.equals("aiken/collection/dict")
                || module.startsWith("cardano/");
    }
}
