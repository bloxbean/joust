#!/usr/bin/env python3
"""ADR-0026 D10, no silent skip (#234 review D3, D7, C13, C18): the checks after the aiken and aiken-legs jobs' test runs.

After `:examples:dsl-aiken:test`: every parity class ran at least one test, none failed or was skipped (but the mutants
in a run that leaves them out), and the Aiken legs evaluated a non-zero number of transactions with no mismatch. The
mutation summary must be consistent (killed + survived + did not compile = mutants, every survivor equivalent, none that
did not compile, no broken run). In both builds (--traced or not), refusals were compared by trace class and tied to
their .jsc sites: the default build traces the transition `require` keys, the traced one also names each failing check.

With --m2 (a run with -Pjoust.aiken.mutantsM2, ADR-0026 M2): the mutants cover the M2 contracts and support modules too,
and the four-way tests the M2 contracts' mutants run on reached every M2 contract (tests and evaluations, unmutated).
With --leg: `:julc-state-toolchain:aikenLegTest` ran its tests with no failure or skip (the four-way tests, the
toolchain's parity with examples:dsl-aiken, AikenSpreadOrderTest and AikenLegPairingTest), and the four-way tests ran with the Aiken leg on (none aborted or skipped),
reaching it with a non-zero number of contexts.

With --five-way (#242 review C2/C3/R2): `:julc-state-toolchain:test` ran FiveWayFuzzTest (and, #242 r11 C170,
FiveWayRegressionTest, its C167 regression run and only its control writer skipped) with the compiler required and
the Aiken leg on: generated programs reached the Aiken validator (contexts on both validators, some accepted), ill-typed
vectors ran, with no mismatch and no I2 violation; and the toolchain's corpus parity (M1 and M2, both trace levels) and
its phase tests ran with no failure or skip.

With mutants, ADR-0026 D10 as tightened by #226 F21/F22: the D10 line is there (kills by a verdict, by a trace class and by a
support-library unit test reported apart; every group mutant killed by a verdict) and no D10 problem was printed (a kind with no kill, a citation
of a check not killed by a verdict, a stale entry or exemption, a group not killed).

ADR-0026 D10 rule 8 (r6, the raw-context differential): the run's "raw:" line is there, with edited contexts on every
list a helper reads (RAW_LISTS), none accepted by the Aiken validator alone and no RAW PROBLEM; its coverage line (#234
final pass D44) has every arm of the inventory (read from the contracts' descriptions) covered, the edited arms and
contracts equal to the inventory's, and edits on every list under each arm kind (MINT, SPEND); with --leg, the same for
the four-way leg's lines. Rule 9 (the static reader allow-list): its line is there with no problem.

With --m3 or --m4 [--traced] (#262 V1011): the M3 or M4 leg's two Gradle tasks (aikenLegM3Test and aikenLegM3NativeTest,
or the M4 pair) ran their classes with no failure or skip (an assumption that fails is a skip: no evidence), and their
summary lines are there, once each, for the build asked for: the four-way tests passed with none failed, aborted or
skipped; every contract row has contexts and no mismatch; rule 8's line (RULE 8 mX) has bases, edits and pairs and no
untranslated edit, its totals line no acceptance by Aiken alone (M3) or no problem (M4), and no problem line is printed;
the native pass's tests passed with none failed, aborted or skipped, and its total line has evaluations and no mismatch.

With --m4-mutants --traced (#262 r12, ADR-0026 D10 on M4; --traced is required: the traced run is M4's D10 gate, as for
M2, since trace kills count only in a traced run): `:examples:dsl-aiken:aikenMutantsM4`'s report has its one case
run and passed, in scope M4 alone; the mutation summary and the D10 line hold as above; the four-way baseline reached
every M4 contract; and every M4 contract and bigmap.ak has a row whose mutants are all killed or listed equivalent.

With --milestone-exit (F22): no pending list (`d10-pending*.txt`, anywhere but build and node_modules) has an entry.

    check-aiken-parity.py [--traced] [--no-mutants] [--m2 | --m1] [--root DIR]
    check-aiken-parity.py --leg [--traced] [--root DIR]   (aikenLegTest; --traced: the -Pjoust.traces run)
    check-aiken-parity.py --milestone-exit [--root DIR]
    check-aiken-parity.py --leg [--root DIR]
    check-aiken-parity.py --five-way [--root DIR]
    check-aiken-parity.py --m3 | --m4 [--traced] [--root DIR]
    check-aiken-parity.py --m4-mutants --traced [--root DIR]   (:examples:dsl-aiken:aikenMutantsM4, the traced run)

Its tests: scripts/test/aiken_parity_test.py.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

NEED = {'AikenParityTest', 'AikenHashFixtureTest', 'AikenMutationTest', 'M1VectorsAikenTest', 'M1RefusalsAikenTest', 'ProbeAikenTest', 'Dsl2AikenTest',
        'GuardsAikenTest', 'VaultAikenTest', 'EscrowAikenTest', 'VaultDescriptionAikenTest', 'EscrowDescriptionAikenTest',
        'AikenReaderAllowListTest'}
# The whole summary line AikenMutationTest prints, every count present (#234 review C26: a truncated line is no evidence).
# #253: since the pinned M3-only mutants (V608, C137), the survivors are split: equivalent, deferred to aikenLegM3NativeTest
# (a pinned M3-only mutant no M1 contract reaches, killed there) and unexplained; the split is optional (older lines).
MUTATION = re.compile(r'^\s*\[aiken mutants\] (\d+) mutants, (\d+) killed, (\d+) survived \((\d+) equivalent'
                      r'(?:, (\d+) deferred to aikenLegM3NativeTest as pinned M3-only, (\d+) unexplained)?\), (\d+) did not compile,'
                      r' (\d+) broken runs\s*$', re.M)
# #253 r6 C220: the summary's prefix up to 'mutants' and a word boundary, whatever follows (a truncated '300 mutants,'),
# but not the inventory line AikenMutationTest prints first ('332 mutants: 165 validator checks, ...'), the one form with a
# colon after 'mutants'.
MUTATION_START = re.compile(r'\[aiken mutants\] \d+ mutants\b(?!:)')
# #253 r5 C198: a deferred survivor's line (AikenMutationTest: "(deferred: pinned M3-only, <reason>)"), reconciled against the
# pinned list, the one file both runs read.
DEFERRED_SURVIVOR = re.compile(r'^\s*\[aiken mutants\]   SURVIVED: (.*) \(deferred: pinned M3-only, (.*)\)\s*$', re.M)
PINNED_M3 = 'examples/dsl-aiken/src/test/resources/pinned-m3-only-mutants.tsv'
# #253 r7 C338 (b', the coordinator's ruling): the jointly accepted contexts that are no rule-8 base (the renaming not one
# to one over the base pair's byte strings), on their own line with one pin row each, exactly the pinned set of the build;
# a mutation run counts the ones it skipped on its own line (never a broken run).
NON_INJECTIVE = re.compile(r'^\s*\[aiken parity\] non-injective bases: (\d+) jointly accepted contexts no rule-8 base', re.M)
NON_INJECTIVE_PIN = re.compile(r'^\s*\[aiken parity\]   NON-INJECTIVE PIN\t(.*?)\s*$', re.M)
MUTANT_NON_INJECTIVE = re.compile(r'^\s*\[aiken mutants\] non-injective bases: (\d+) contexts skipped in the mutant runs', re.M)
PINNED_NON_INJECTIVE = 'examples/dsl-aiken/src/test/resources/aiken-raw-non-injective.tsv'


def pinned_m3(root):
    """The pinned M3-only mutants (id -> reason) of the tree at root, or None without the file."""
    try:
        with open(os.path.join(root, PINNED_M3)) as f:
            rows = [l.rstrip('\n').split('\t') for l in f if l.strip() and not l.startswith('#')]
    except FileNotFoundError:
        return None
    return {r[0]: r[1] if len(r) > 1 else '' for r in rows}


def check_deferred(root, out, deferred):
    """#253 r5 C198: the deferred survivors, each a SURVIVED line naming a pinned M3-only mutant with its pinned reason,
    as many as the summary's count, none twice, never more than the pins."""
    problems = []
    lines = DEFERRED_SURVIVOR.findall(out)
    if len(lines) != deferred:
        problems.append(f"mutants: {deferred} deferred in the summary, {len(lines)} deferred survivor lines")
    if not deferred and not lines:
        return problems
    pins = pinned_m3(root)
    if pins is None:
        return problems + [f"mutants: {deferred} deferred, and no pinned list ({PINNED_M3})"]
    if deferred > len(pins):
        problems.append(f"mutants: {deferred} deferred, more than the {len(pins)} pinned M3-only mutants")
    seen = set()
    for rest, reason in lines:
        ids = [p for p in pins if rest == p or rest.startswith(p + ' [')]
        if len(ids) != 1:
            problems.append(f"mutants: a deferred survivor that is not one pinned M3-only mutant: {rest}")
            continue
        if ids[0] in seen:
            problems.append(f"mutants: a deferred survivor listed twice: {ids[0]}")
        seen.add(ids[0])
        if reason != pins[ids[0]]:
            problems.append(f"mutants: a deferred survivor's reason is not its pin's: {ids[0]} ({reason})")
    return problems
# The contracts the four-way Aiken leg must reach, each with accepted and refused contexts and no mismatch (C21).
LEG_CONTRACTS = {'Branches', 'Counter2', 'Escrow', 'Oracle', 'Pledges', 'Vault', 'Vectors'}
# ADR-0026 M2: the contracts whose mutants run on the toolchain's four-way tests (-Pjoust.aiken.mutantsM2), each reached.
M2_CONTRACTS = {'Crowdfund', 'StdBytes', 'Coins', 'Wards', 'Dex', 'Pot', 'Council', 'Ratio', 'Stash', 'StashReader', 'Tips',
                'Tipper', 'Stall', 'Kiosk', 'Inbox', 'Treasury'}
D10 = re.compile(r'\[aiken mutants\] D10: (\d+) killed by a verdict, (\d+) by a trace class alone \(I8\), (\d+) by a support-library'
                 r' unit test alone \(F21 boundary\); (\d+) group mutants, (\d+) killed by a verdict')
D10_PROBLEM = re.compile(r'D10 PROBLEM: (.*)')
SCOPE = re.compile(r'\[aiken mutants\] scope: (M1\+M2|M1)\b')
# #262 r12 (ADR-0026 D10 on M4): the M4 run's scope line, and its rows (one per M4 contract and support module).
M4_SCOPE = re.compile(r'\[aiken mutants\] scope: (M4), (\d+) contracts \((\d+) on the toolchain\'s four-way tests\), (\d+) support modules')
M4_ROW = re.compile(r'^\s*\[aiken mutants\] M4 row (\S+): (\d+) mutants, (\d+) killed \((\d+) by a verdict, (\d+) by a trace, (\d+) by a unit'
                    r' test\), (\d+) equivalent, (\d+) of an exempt kind, (\d+) did not compile\s*$', re.M)
M4_CONTRACTS = ('Points', 'Token', 'Ledger', 'Shelf', 'Bounds', 'Locker', 'Safes', 'Armory', 'MapInbox', 'MapVotes', 'Shop')
# #262 r13 C403 (TEST ONLY): the M4 probe (examples:dsl-aiken-m4's src/probe/jsc), on the M4 legs and mutated as the M4
# contracts are: a row of its own, reached by the four-way tests.
M4_PROBES = ('Drawers',)
M4_RUN_CONTRACTS = M4_CONTRACTS + M4_PROBES
M4_SUPPORT = ('bigmap.ak',)
# #262 r13 V718/C406: the reviewed identity points (point TAB row TAB contracts, comma-separated TAB reason): an identity the
# run reports must be listed, with exactly its contracts, and a listed one must be reported (no operator stops mutating unseen).
M4_IDENTITIES = 'examples/dsl-aiken/src/test/resources/d10-m4-identities.tsv'
M4_RESULTS = 'examples/dsl-aiken/build/test-results/aikenMutantsM4'
# #262 r12 (ruling 1): identity mutants. Each unmutated script's hashes, both builds (the run's -t compact; -t silent).
M4_UNMUTATED = re.compile(r'^\s*\[aiken mutants\] unmutated script (\w+): compact ([0-9a-f]{56}) silent ([0-9a-f]{56})\s*$', re.M)
# A mutant not made because its scripts are byte-identical to the unmutated ones: the hashes (joined with '+'), its row and
# point, then per contract (tab-separated) both builds' mutant and unmutated hashes. Any line with the prefix must match.
M4_IDENTITY_START = re.compile(r'^\s*\[aiken mutants\] not made: identical script', re.M)
M4_IDENTITY = re.compile(r'^\s*\[aiken mutants\] not made: identical script ([0-9a-f+]+): (\S+) ([^\t\n]+)((?:\t[^\t\n]+)+)\s*$')
M4_IDENTITY_PART = re.compile(r'^(\w+) compact ([0-9a-f]{56}) unmutated ([0-9a-f]{56}) silent ([0-9a-f]{56}) unmutated ([0-9a-f]{56})$')
M4_IDENTITY_COUNT = re.compile(r'^\s*\[aiken mutants\] (\d+) identical scripts, not counted as mutants', re.M)
M4_OUTCOME = re.compile(r'^\s*\[aiken mutants\]\s+outcome [a-z ]+: (.+)$', re.M)


def read_identities(path):
    """#262 r13 V718: the reviewed identity list, {point: (row, (contracts...), reason)}, and its problems (a malformed row, a
    point twice, no reason, a contract twice)."""
    listed, problems = {}, []
    try:
        lines = open(path, encoding='utf-8').read().split('\n')
    except OSError:
        return {}, [f"M4 mutants: no identity list {M4_IDENTITIES}"]
    for n, line in enumerate(lines, 1):
        if not line.strip() or line == '#' or line.startswith('# '):
            continue
        cols = line.split('\t')
        if len(cols) != 4 or not all(c.strip() for c in cols):
            problems.append(f"M4 mutants: {M4_IDENTITIES}:{n}: not point, row, contracts and reason")
            continue
        point, row, contracts, reason = cols
        cs = tuple(c.strip() for c in contracts.split(','))
        if len(set(cs)) != len(cs):
            problems.append(f"M4 mutants: {M4_IDENTITIES}:{n}: a contract twice in {contracts}")
        if point in listed:
            problems.append(f"M4 mutants: {M4_IDENTITIES}:{n}: {point} listed twice")
        listed[point] = (row, cs, reason)
    return listed, problems


def outcome_point(rest):
    """The mutant id of an outcome line's text: before ' on <contract>' (verdict, trace), ' by <test>' (boundary) or ';', else
    the whole text (survived)."""
    cut = len(rest)
    for sep in (' on ', ' by ', ';'):
        i = rest.find(sep)
        if i >= 0:
            cut = min(cut, i)
    return rest[:cut]


def check_identities(out, listed=None):
    """#262 r12 (ruling 1), r13 (V718, C406): the M4 run's identity lines. Each names a listed point (the reviewed list,
    `listed`, {point: (row, contracts, reason)}) of its listed row, over exactly its listed contracts, each once, never also
    run as a mutant (any outcome format), once; and is backed by the hashes: for each contract, the mutant's hash equals the
    unmutated one in both builds, the unmutated ones are the run's own (one 'unmutated script' line per contract of the run,
    no other), and the leading hash is the mutant's. Every listed point is reported. The count line equals the lines.
    Returns (problems, identities: {point: row})."""
    problems = []
    listed = {} if listed is None else listed
    unmutated = {}
    for m in M4_UNMUTATED.finditer(out):
        if m.group(1) in unmutated:
            problems.append(f"M4 mutants: the unmutated script line of {m.group(1)} twice")
        unmutated[m.group(1)] = (m.group(2), m.group(3))
    rows = {r.group(1) for r in M4_ROW.finditer(out)}
    outcomes = [outcome_point(o.group(1)) for o in M4_OUTCOME.finditer(out)]
    identities = {}
    starts = [m.start() for m in M4_IDENTITY_START.finditer(out)]
    for start in starts:
        line = out[start:].split('\n', 1)[0]
        m = M4_IDENTITY.match(line)
        if not m:
            problems.append(f"M4 mutants: a malformed identity line: {line.strip()[:200]}")
            continue
        heads, row, point, rest = m.group(1), m.group(2), m.group(3), m.group(4)
        if row not in rows or not (row in M4_RUN_CONTRACTS or row.endswith('.ak')):
            problems.append(f"M4 mutants: an identity line names no row of the run: {row} {point}")
            continue
        own = point.startswith(row + ' ') if row in M4_RUN_CONTRACTS else point.startswith(row[:-len('.ak')] + '.')
        if not own:
            problems.append(f"M4 mutants: an identity line names no point of its row {row}: {point}")
            continue
        if point in identities:
            problems.append(f"M4 mutants: the identity of {point} twice")
        if point in outcomes:
            problems.append(f"M4 mutants: {point} is both an identity and a mutant run")
        if point not in listed:
            problems.append(f"M4 mutants: {point} is an identity not on the reviewed list ({M4_IDENTITIES}): a mutation that"
                            " changes no script is reviewed, never silently uncounted")
        elif listed[point][0] != row:
            problems.append(f"M4 mutants: the identity of {point} is in row {row}, listed in {listed[point][0]}")
        parts = rest.split('\t')[1:]
        mutant_hashes = []
        contracts = []
        for part in parts:
            pm = M4_IDENTITY_PART.match(part.strip())
            if not pm:
                problems.append(f"M4 mutants: a malformed identity part of {point}: {part.strip()[:160]}")
                mutant_hashes = None
                break
            c, mc, uc, ms, us = pm.groups()
            contracts.append(c)
            mutant_hashes.append(mc)
            if mc != uc or ms != us:
                problems.append(f"M4 mutants: {point} is listed as an identity, but its script on {c} differs"
                                f" (compact {mc} vs {uc}, silent {ms} vs {us})")
            if c not in unmutated:
                problems.append(f"M4 mutants: {point}: {c} has no unmutated script line")
            elif unmutated[c] != (uc, us):
                problems.append(f"M4 mutants: {point}: the unmutated hashes of {c} are not the run's ({uc}, {us} vs {unmutated[c]})")
        if mutant_hashes is None:
            continue
        if not parts:
            problems.append(f"M4 mutants: the identity of {point} names no contract")
        if len(set(contracts)) != len(contracts):
            problems.append(f"M4 mutants: the identity of {point} names a contract twice: {contracts}")
        if point in listed and sorted(contracts) != sorted(listed[point][1]):
            problems.append(f"M4 mutants: the identity of {point} is over {sorted(contracts)}, listed over {sorted(listed[point][1])}")
        if row in M4_RUN_CONTRACTS and contracts != [row]:
            problems.append(f"M4 mutants: the identity of {point} (row {row}) is over {contracts}, not its contract alone")
        if heads != '+'.join(mutant_hashes):
            problems.append(f"M4 mutants: the identity of {point}: its hash {heads} is not its scripts' ({'+'.join(mutant_hashes)})")
        identities[point] = row
    counts = M4_IDENTITY_COUNT.findall(out)
    if len(counts) != 1:
        problems.append(f"M4 mutants: {len(counts)} identity count lines (one expected)")
    elif int(counts[0]) != len(starts):
        problems.append(f"M4 mutants: {counts[0]} identical scripts counted, {len(starts)} identity lines")
    missing = sorted(c for c in M4_RUN_CONTRACTS if c not in unmutated)
    if missing:
        problems.append(f"M4 mutants: no unmutated script line for {missing}")
    stray = sorted(c for c in unmutated if c not in M4_RUN_CONTRACTS)
    if stray:
        problems.append(f"M4 mutants: unmutated script lines of contracts outside the run: {stray}")
    gone = sorted(p for p in listed if p not in identities)
    if gone:
        problems.append(f"M4 mutants: listed identities the run did not report (stale, or no longer identical): {gone}")
    return problems, identities

# #245 r7 C232: the mutation test, and in the M1-only run (no -Pjoust.aiken.mutantsM2) the only tests that may skip: the
# two that check what only the M2 corpus reaches (each assumes M2).
MUTATION_TEST = 'org.julclang.state.examples.dsl.AikenMutationTest'
MUTATION_CASE = 'everyAikenCheckIsKilledBySomeScenario()'
M1_MAY_SKIP = {'AikenMutationTest.typedOnlyAddressHelpers_takeOnlyDecodedInputs()', 'AikenMutationTest.adapterReachability_crossesSupportModules()'}
BASELINE = re.compile(r'\[aiken mutants\] four-way scenarios \(toolchain\), unmutated: (.*)$', re.M)
BASELINE_ROW = re.compile(r'(\w+) (\d+) tests/(\d+) evaluations')
# ADR-0026 D10 rule 8 (r6): the raw-context differential's summary, per list, and its problems.
RAW_LISTS = ('inputs', 'reference inputs', 'outputs', 'signatories', 'mint', 'withdrawals', 'certificates', 'redeemers', 'votes',
             'proposal procedures', 'datums')
RAW = re.compile(r'\[aiken (parity|leg)\] raw: (\d+) edited contexts over (\d+) arms of (\d+) contracts; (\d+) accepted by the Aiken'
                 r' validator alone; (\d+) refused by it alone in a D12 refuse-more class; (\d+) problems')
RAW_LIST = re.compile(r'\[aiken (parity|leg)\]\s+raw list ([a-z ]+): (\d+) edits, (\d+) equal, (\d+) accepted by Aiken alone,'
                      r' (\d+) refused by Aiken alone')
RAW_PROBLEM = re.compile(r'\[aiken (parity|leg)\]\s+RAW PROBLEM: (.*)')
# #234 final pass D44: the arm inventory (from the contracts' descriptions, not the run) and edits per arm kind and list.
RAW_COVERAGE = re.compile(r'\[aiken (parity|leg)\] raw coverage: (\d+) expected arms of (\d+) contracts \(from their descriptions\),'
                          r' (\d+) covered, (\d+) excluded, (\d+) missing')
RAW_KIND = re.compile(r'\[aiken (parity|leg)\]\s+raw arm kind ([A-Z]+) list ([a-z ]+): (\d+) edits')
RAW_KINDS = ('MINT', 'SPEND')
# #245 r2 C97: the leg's nested redeemer lists (approvals and registry claims), each with malformed elements after the first.
# #245 r4 C120: outgoing claims (sends, deposits made) and incoming deposits (a receiving call's) counted apart.
RAW_NESTED = re.compile(r'\[aiken leg\] raw nested: approvals (\d+) edits \((\d+) malformed after the match\), sends (\d+) \((\d+)\),'
                        r' deposits out (\d+) \((\d+)\), deposits in (\d+) \((\d+)\)')
RAW_COVERAGE_PROBLEM = re.compile(r'\[aiken (parity|leg)\]\s+RAW COVERAGE: (.*)')
# Rule 9's one authoritative summary (#262 C313): AikenReaderAllowListTest's positive audit prints it, whole, on its own line;
# a negative probe prints '[aiken parity probe] ...', which this never reads. Exactly one, from that suite only.
RULE9 = re.compile(r'^\s*\[aiken parity\] rule 9: (\d+) reader sites, (\d+) allow-list entries, (\d+) problems\s*$', re.M)
RULE9_SUITE = 'AikenReaderAllowListTest'
LEG_ROW = re.compile(r'\[aiken leg\]\s+(\w+): (\d+) contexts, each on both validators \((\d+) accepted, (\d+) refused;[^)]*\), mismatches (\d+)')


def suites(directory):
    """Per fully qualified class: (tests, failed, skipped test names, system-out). A class reported twice is an error
    (#234 review C25: a later report must never hide an earlier one)."""
    out = {}
    for f in sorted(glob.glob(os.path.join(directory, '*.xml'))):
        root = ET.parse(f).getroot()
        name = root.get('name')
        if name in out:
            raise ValueError(f"{name} is reported twice ({f})")
        cases = list(root.iter('testcase'))
        skipped = [case.get('name') for case in cases if case.find('skipped') is not None]
        failing = [case for case in cases if case.find('failure') is not None or case.find('error') is not None]
        tests, failures = int(root.get('tests')), int(root.get('failures')) + int(root.get('errors'))
        # #253 r8 C348: the suite's counters are the testcase elements' (a report whose counts and cases disagree is
        # never trusted): tests, skipped, failures and errors.
        if tests != len(cases) or int(root.get('skipped') or 0) != len(skipped) or failures != len(failing):
            raise ValueError(f"{name}: the counters (tests {tests}, skipped {root.get('skipped')}, failed {failures}) are not its"
                             f" {len(cases)} testcase elements ({len(skipped)} skipped, {len(failing)} failed) ({f})")
        out[name] = (tests, failures, skipped, ''.join(e.text or '' for e in root.iter('system-out')))
        CASES[name] = [case.get('name') for case in cases]
    return out


# #253 r8 C348: each suite's testcase names, in report order (filled by suites()).
CASES = {}


def simple(fqcn):
    return fqcn.rsplit('.', 1)[-1]


def check_raw(out, who):
    """D10 rule 8's problems in one run's output (`who`: parity or leg), and a summary fragment."""
    m = next((x for x in RAW.finditer(out) if x.group(1) == who), None)
    if not m:
        return [f"rule 8: the raw-context differential's line is missing ([aiken {who}] raw:)"], "rule 8: no line"
    edits, arms, contracts, aiken_only, refuse_more, problems_n = (int(m.group(i)) for i in range(2, 8))
    problems = []
    if edits == 0:
        problems.append("rule 8: no edited context")
    if aiken_only:
        problems.append(f"rule 8: {aiken_only} edited contexts accepted by the Aiken validator alone")
    lists = {x.group(2): int(x.group(3)) for x in RAW_LIST.finditer(out) if x.group(1) == who}
    unreached = [l for l in RAW_LISTS if lists.get(l, 0) == 0]
    if unreached:
        problems.append(f"rule 8: no edited context for {unreached}")
    if who == 'leg':
        # #245 r2 C97, r4 C120: the M2 arms' nested redeemer lists: approvals, outgoing claims and incoming deposits apart.
        if lists.get('redeemer values', 0) == 0:
            problems.append("rule 8: no edited context for ['redeemer values']")
        nested = RAW_NESTED.search(out)
        if not nested:
            problems.append("rule 8: the nested-list line is missing ([aiken leg] raw nested:)")
        else:
            approvals, approvals_after, sends, sends_after, made, made_after, into, into_after = (int(nested.group(i)) for i in range(1, 9))
            if approvals == 0 or approvals_after == 0:
                problems.append(f"rule 8: approvals {approvals} edits, {approvals_after} malformed after the match")
            if sends + made == 0 or sends_after + made_after == 0:
                problems.append(f"rule 8: outgoing registry claims {sends + made} edits, {sends_after + made_after} malformed after the match")
            if into == 0 or into_after == 0:
                problems.append(f"rule 8: incoming deposits {into} edits, {into_after} malformed after the match")
    cov = next((x for x in RAW_COVERAGE.finditer(out) if x.group(1) == who), None)
    if not cov:
        problems.append(f"rule 8: the coverage line is missing ([aiken {who}] raw coverage:)")
    else:
        expected, inventory, covered, excluded, missing = (int(cov.group(i)) for i in range(2, 7))
        if expected == 0 or inventory == 0:
            problems.append(f"rule 8: an empty arm inventory ({expected} arms of {inventory} contracts)")
        # #253 r5 (C197): only the M3 leg may pin an arm without an edit (RAW_EXCLUDED, gated there); these runs have none.
        if excluded:
            problems.append(f"rule 8: {excluded} arms excluded from coverage (no exclusion is allowed here)")
        if missing or covered != expected:
            problems.append(f"rule 8: {covered} of {expected} expected arms covered ({missing} missing)")
        if arms != expected:
            problems.append(f"rule 8: {arms} edited arms, the inventory has {expected}")
        if contracts != inventory:
            problems.append(f"rule 8: edits on {contracts} contracts, the inventory has {inventory}")
    kinds = {(x.group(2), x.group(3).strip()): int(x.group(4)) for x in RAW_KIND.finditer(out) if x.group(1) == who}
    bare = [f"{k}/{l}" for k in RAW_KINDS for l in RAW_LISTS if kinds.get((k, l), 0) == 0]
    if bare:
        problems.append(f"rule 8: no edited context per arm kind and list for {bare}")
    gaps = [x.group(2).strip() for x in RAW_COVERAGE_PROBLEM.finditer(out) if x.group(1) == who]
    if gaps:
        problems.append(f"rule 8: {len(gaps)} coverage problems ({'; '.join(gaps[:5])})")
    listed = [x.group(2).strip() for x in RAW_PROBLEM.finditer(out) if x.group(1) == who]
    if problems_n or listed:
        problems.append(f"rule 8: {max(problems_n, len(listed))} problems" + (f" ({'; '.join(listed[:5])})" if listed else ""))
    return problems, (f"rule 8: {edits} edited contexts over {arms} arms of {contracts} contracts, {aiken_only} accepted by Aiken alone,"
                      f" {refuse_more} refused by it alone in a refuse-more class")


BASELINE_UNTRANSLATED = re.compile(r'\[aiken mutants\] baseline untranslated: (\d+) contexts skipped')
UNTRANSLATED = re.compile(r'\[(aiken parity|aiken leg|aiken mutants|five-way aiken)\] untranslated: (\d+) contexts skipped')
# #234 r11 C180: the contexts a leg may skip because the retargeting refuses them, by summary ({who}: stable identities, as
# Untranslated.Skip.stable() prints them). None at M1: any skip fails the gate, whatever the remaining coverage.
EXPECTED_UNTRANSLATED = {'parity': [], 'leg': [], 'mutants': [], 'five-way': []}


def check_untranslated(out, who):
    """C180: the summary's untranslated line is there, and its skips are exactly the expected list (none at M1)."""
    label = 'five-way aiken' if who == 'five-way' else f'aiken {who}'
    found = [m for m in UNTRANSLATED.finditer(out) if m.group(1) == label]
    if not found:
        return [f"the untranslated line is missing ([{label}] untranslated:)"]
    problems = []
    n = sum(int(m.group(2)) for m in found)
    listed = re.findall(rf'\[{re.escape(label)}\]   untranslated (.*?)(?: \| run \d+)?$', out, re.M)
    left = list(EXPECTED_UNTRANSLATED[who])
    for entry in listed:
        if entry in left:
            left.remove(entry)
        else:
            problems.append(f"{who}: a context the retargeting refuses, not on the expected list: {entry}")
    if n != len(listed):
        problems.append(f"{who}: {n} untranslated contexts counted, {len(listed)} listed")
    if n and not listed:
        problems.append(f"{who}: {n} untranslated contexts")
    problems += [f"{who}: an expected untranslated context did not occur: {e}" for e in left]
    return problems


def check_non_injective(root, out, traced):
    """#253 r7 C338 (b'): the line of the contexts no rule-8 base is there once, its count is its rows', and the rows are
    exactly the pinned set of this build (a new one fails until reviewed; a pinned one not seen fails)."""
    found = NON_INJECTIVE.findall(out)
    if len(found) != 1:
        return [f"rule 8: {len(found)} non-injective lines ([aiken parity] non-injective bases:), not one"], "non-injective bases: no line"
    rows = NON_INJECTIVE_PIN.findall(out)
    problems = []
    if int(found[0]) != len(rows):
        problems.append(f"rule 8: {found[0]} non-injective bases counted, {len(rows)} pin rows listed")
    if len(set(rows)) != len(rows):
        problems.append("rule 8: a non-injective pin row listed twice")
    build = 'traced' if traced else 'default'
    try:
        with open(os.path.join(root, PINNED_NON_INJECTIVE)) as f:
            text = f.read()
    except OSError:
        return problems + [f"rule 8: no {PINNED_NON_INJECTIVE}"], "non-injective bases: no pins"
    pinned = {l for l in text.splitlines() if l.strip() and not l.startswith('#') and l.startswith(f'dsl-aiken\t{build}\t')}
    problems += [f"rule 8: a non-injective base not pinned: {r}" for r in sorted(set(rows) - pinned)]
    problems += [f"rule 8: a pinned non-injective base not seen: {r}" for r in sorted(pinned - set(rows))]
    return problems, f"{len(rows)} non-injective contexts no base ({len(set(rows) & pinned)} pinned)"


def check_mutation(root, out):
    """The mutation run's summary, its D10 line and its problems (shared by examples:dsl-aiken's test run and, #262 r12, the
    M4 run): exactly one complete summary that adds up, every survivor equivalent (or a deferred pin), none that did not
    compile, no broken run, no untranslated context, the non-injective line once, the baseline's untranslated line once and
    zero; the D10 line, every group killed by a verdict, no D10 problem. Returns (problems, the summary's text)."""
    problems, summary = [], ''
    m = MUTATION.search(out)
    # #253 r5 C198: exactly one summary, complete (a second line, good or bad, is refused, as the five-way's is).
    starts, whole = len(MUTATION_START.findall(out)), len(MUTATION.findall(out))
    if not m:
        problems.append("the mutation summary is malformed or truncated" if MUTATION_START.search(out) else "the mutation summary is missing")
    elif starts != 1 or whole != 1:
        problems.append(f"mutants: {starts} mutation summaries ({whole} complete), not one")
    else:
        n, killed, survived, equivalent = (int(m.group(i)) for i in range(1, 5))
        deferred, unexplained = int(m.group(5) or 0), int(m.group(6) or 0)
        stillborn, broken = int(m.group(7)), int(m.group(8))
        summary += f"; mutants: {n}, {killed} killed, {survived} survived ({equivalent} equivalent" \
            + (f", {deferred} deferred to aikenLegM3NativeTest" if m.group(5) else "") + f"), {stillborn} did not compile"
        if n == 0:
            problems.append("no mutant")
        if killed + survived + stillborn != n:
            problems.append(f"mutants: {killed} killed + {survived} survived + {stillborn} did not compile != {n}")
        if survived != equivalent + deferred or unexplained:
            problems.append(f"mutants: {survived - equivalent - deferred} survivors not listed as equivalent or deferred"
                            + (f" ({unexplained} unexplained)" if unexplained else ""))
        problems += check_deferred(root, out, deferred)
        if stillborn:
            problems.append(f"mutants: {stillborn} did not compile")
        if broken:
            problems.append(f"mutants: {broken} broken runs")
        problems += check_untranslated(out, 'mutants')
        # #253 r7 C338 (b'): the mutant runs' skipped contexts no rule-8 base, on their own line, exactly once.
        skipped_ni = MUTANT_NON_INJECTIVE.findall(out)
        if len(skipped_ni) != 1:
            problems.append(f"mutants: {len(skipped_ni)} non-injective lines ([aiken mutants] non-injective bases:), not one")
        else:
            summary += f"; mutants: {skipped_ni[0]} non-injective contexts skipped"
        # #234 r12 C191: the mutation baseline's own skips, gated before any mutant ran, are in the report too.
        # #234 r13 C195: exactly one baseline summary (a second could hide the first's skips, or carry its own).
        bases = BASELINE_UNTRANSLATED.findall(out)
        if not bases:
            problems.append("mutants: the baseline's untranslated line is missing ([aiken mutants] baseline untranslated:)")
        elif len(bases) > 1:
            problems.append(f"mutants: {len(bases)} baseline untranslated lines, not one ({', '.join(bases)} contexts)")
        for n in bases:
            if int(n):
                problems.append(f"mutants: {n} contexts the unmutated baseline could not compare")
    d10s = list(D10.finditer(out))
    d10 = d10s[0] if len(d10s) == 1 else None
    if not d10s:
        problems.append("the D10 line is missing (kills by verdict and by trace, group mutants)")
    elif len(d10s) > 1:
        # #262 r13 C410: exactly one D10 summary (a second could contradict the first, or hide it).
        problems.append(f"{len(d10s)} D10 lines, not one")
    else:
        verdicts, traces, boundary, groups, groups_killed = (int(d10.group(i)) for i in range(1, 6))
        summary += (f"; D10: {verdicts} verdict kills, {traces} trace kills, {boundary} unit-test kills, {groups_killed} of {groups}"
                    " group mutants killed by a verdict")
        if groups_killed != groups:
            problems.append(f"D10: {groups - groups_killed} group mutants not killed by a verdict")
    for p in D10_PROBLEM.finditer(out):
        problems.append("D10: " + p.group(1).strip())
    return problems, summary


def check_parity(root, traced=False, mutants=True, m2=False, m1=False):
    """The problems of examples:dsl-aiken's run, and a one-line summary. With m1 (#245 r7 C232), the M1 mutants alone: the
    mutation test ran and passed in scope M1, and only the M2-only checks (M1_MAY_SKIP) skipped."""
    try:
        s = suites(os.path.join(root, 'examples/dsl-aiken/build/test-results/test'))
    except ValueError as e:
        return [str(e)], "examples:dsl-aiken: ambiguous reports"
    problems = []
    tests = sum(t for t, _, _, _ in s.values())
    failed = sum(f for _, f, _, _ in s.values())
    out = ''.join(o for _, _, _, o in s.values())
    skipped = [f"{simple(c)}.{n}" for c, (_, _, sk, _) in s.items() for n in sk if not (simple(c) == 'AikenMutationTest' and not mutants)
               and not (m1 and f"{simple(c)}.{n}" in M1_MAY_SKIP)]
    if tests == 0 or failed:
        problems.append(f"{failed} failed of {tests}")
    if skipped:
        problems.append(f"skipped: {skipped}")
    by_simple = {}
    for c in s:
        by_simple.setdefault(simple(c), []).append(c)
    missing = sorted(NEED - by_simple.keys())
    if missing:
        problems.append(f"did not run: {missing}")
    empty = sorted(n for n in NEED & by_simple.keys() if any(s[c][0] == 0 for c in by_simple[n]))
    if empty:
        problems.append(f"no test in: {empty}")

    total = re.search(r'total\s+(\d+), mismatches (\d+)', out)
    legs, mismatches = (int(total.group(1)), int(total.group(2))) if total else (0, -1)
    if legs == 0 or mismatches != 0:
        problems.append(f"Aiken legs: {legs} evaluations, {mismatches} mismatches")
    compared = sum(int(n) for n in re.findall(r'(\d+) trace classes compared', out))
    sites = re.search(r'I8 sites: (\d+) traced refusals', out)
    # #230 review round 4 (D7): both builds trace the transition `require` keys (the default one names no check), so
    # refusals are compared by trace class, and tied to their .jsc sites, in both.
    if compared == 0:
        problems.append("no trace class compared" + (" (-Pjoust.traces)" if traced else " (the default build)"))
    if not (sites and int(sites.group(1)) > 0):
        problems.append("no traced refusal tied to its .jsc site")

    summary = (f"examples:dsl-aiken: {tests} tests, {failed} failed, {len(skipped)} skipped; Aiken legs: {legs} evaluations on"
               f" both validators, {mismatches} mismatches; {compared} trace classes compared")
    raw_problems, raw_summary = check_raw(out, 'parity')
    problems += raw_problems
    summary += "; " + raw_summary
    problems += check_untranslated(out, 'parity')
    ni_problems, ni_summary = check_non_injective(root, out, traced)
    problems += ni_problems
    summary += "; " + ni_summary
    r9_out = ''.join(o for c, (_, _, _, o) in s.items() if simple(c) == RULE9_SUITE)
    r9_all = list(RULE9.finditer(r9_out))
    r9 = r9_all[0] if len(r9_all) == 1 else None
    if len(r9_all) > 1:
        problems.append(f"rule 9: {len(r9_all)} summaries, one expected")
    elif not r9:
        problems.append("rule 9: the reader allow-list's line is missing")
    else:
        summary += f"; rule 9: {r9.group(1)} reader sites"
        if int(r9.group(1)) == 0 or int(r9.group(3)):
            problems.append(f"rule 9: {r9.group(1)} reader sites, {r9.group(3)} problems")
    if mutants:
        mp, ms = check_mutation(root, out)
        problems += mp
        summary += ms
        scope = SCOPE.search(out)
        # #245 r7 C232: the mutation test itself ran and passed (an assumption may skip it: -PaikenMutants=false).
        state = testcases(os.path.join(root, 'examples/dsl-aiken/build/test-results/test'), MUTATION_TEST).get(MUTATION_CASE)
        if state != 'ran':
            problems.append(f"AikenMutationTest.{MUTATION_CASE} did not run and pass ({state or 'not reported'})")
        if m1:
            scopes = SCOPE.findall(out)
            if scopes != ['M1']:
                problems.append(f"the M1 mutants did not run alone (scope lines: {scopes or 'none'}; expected one 'scope: M1')")
            summary += "; scope: M1"
        if m2:
            if not scope or scope.group(1) != 'M1+M2':
                problems.append("the M2 mutants did not run (-Pjoust.aiken.mutantsM2: no 'scope: M1+M2' line)")
            base = BASELINE.search(out)
            rows = {r.group(1): (int(r.group(2)), int(r.group(3))) for r in BASELINE_ROW.finditer(base.group(1))} if base else {}
            if not base:
                problems.append("the four-way baseline of the M2 mutants is missing")
            unreached = sorted(c for c in M2_CONTRACTS if rows.get(c, (0, 0))[0] == 0 or rows.get(c, (0, 0))[1] == 0)
            if base and unreached:
                problems.append(f"M2 contracts with no four-way test or evaluation for their mutants: {unreached}")
            summary += f"; M2: {len(M2_CONTRACTS) - len(unreached) if base else 0} of {len(M2_CONTRACTS)} contracts reached"
    return problems, summary


def check_m4_mutants(root):
    """#262 r12 (ADR-0026 D10 on M4): the run of `:examples:dsl-aiken:aikenMutantsM4` (the M4 contracts, on the M4 leg's
    four-way tests, and bigmap.ak). Its report holds AikenMutationTest's one case, run and passed, in scope M4 alone (11
    contracts and the test-only probe Drawers (#262 r13), every one on the four-way tests, one support module); the mutation
    summary and its one D10 line hold as for the M1/M2 run (check_mutation: no mutant, an unexplained survivor, one that did
    not compile, a broken run, a stale entry, a group not killed each fail), with the M4 groups run (r13 C410); the identity
    lines are exactly the reviewed list's (r13 V718, C406: check_identities); the four-way baseline reached every M4 contract;
    and every contract and support module has its row, with mutants, all of them killed or listed equivalent, none that did
    not compile. The traced run is the gate (as
    for M2): trace kills count only in a traced run (AikenLeg's TRACES), so a default build's run fails D10 wherever a
    kind's only kill is a trace kill, while its verdict kills equal the traced run's (#262 r12: 372 verdict outcomes and
    108 group confirmations, identical). main refuses --m4-mutants without --traced."""
    directory = os.path.join(root, M4_RESULTS)
    try:
        s = suites(directory)
    except ValueError as e:
        return [str(e)], "M4 mutants: ambiguous reports"
    if not s:
        return [f"M4 mutants: no report in {M4_RESULTS}"], "M4 mutants: no report"
    problems = []
    others = sorted(simple(c) for c in s if c != MUTATION_TEST)
    if others:
        problems.append(f"M4 mutants: other classes in the report: {others}")
    state = testcases(directory, MUTATION_TEST).get(MUTATION_CASE)
    if state != 'ran':
        problems.append(f"M4 mutants: AikenMutationTest.{MUTATION_CASE} did not run and pass ({state or 'not reported'})")
    tests, failed, skipped, out = s.get(MUTATION_TEST, (0, 0, [], ''))
    if tests != 1 or failed or skipped:
        problems.append(f"M4 mutants: {tests} tests, {failed} failed, {len(skipped)} skipped (one case expected, run and passed)")
    scopes = M4_SCOPE.findall(out)
    if len(scopes) != 1 or SCOPE.search(out):
        problems.append(f"M4 mutants: the M4 scope did not run alone ({len(scopes)} 'scope: M4' lines"
                        + (", an M1/M2 scope line" if SCOPE.search(out) else "") + ")")
    else:
        _, contracts, leg, modules = scopes[0]
        if int(contracts) != len(M4_RUN_CONTRACTS) or int(leg) != len(M4_RUN_CONTRACTS) or int(modules) != len(M4_SUPPORT):
            problems.append(f"M4 mutants: scope {contracts} contracts ({leg} on the four-way tests), {modules} support modules;"
                            f" expected {len(M4_RUN_CONTRACTS)}, {len(M4_RUN_CONTRACTS)} and {len(M4_SUPPORT)}")
    if '(traced validators' not in out:
        problems.append("M4 mutants: not the traced build (-Pjoust.traces): the traced run is M4's D10 gate")
    mp, ms = check_mutation(root, out)
    problems += ["M4 " + p for p in mp]
    listed, lp = read_identities(os.path.join(root, M4_IDENTITIES))
    problems += lp
    ip, identities = check_identities(out, listed)
    problems += ip
    # #262 r13 C410: the M4 run's groups ran (the D10 line's group mutants, all killed by a verdict, are at least one).
    d10s = D10.findall(out)
    if len(d10s) == 1 and int(d10s[0][3]) == 0:
        problems.append("M4 mutants: the D10 line reports no group mutant (the M4 groups did not run)")
    base = BASELINE.search(out)
    rows = {r.group(1): (int(r.group(2)), int(r.group(3))) for r in BASELINE_ROW.finditer(base.group(1))} if base else {}
    if not base:
        problems.append("M4 mutants: the four-way baseline is missing")
    unreached = sorted(c for c in M4_RUN_CONTRACTS if rows.get(c, (0, 0))[0] == 0 or rows.get(c, (0, 0))[1] == 0)
    if base and unreached:
        problems.append(f"M4 mutants: contracts with no four-way test or evaluation for their mutants: {unreached}")
    found = {}
    for r in M4_ROW.finditer(out):
        if r.group(1) in found:
            problems.append(f"M4 mutants: the row of {r.group(1)} twice")
        found[r.group(1)] = tuple(int(r.group(i)) for i in range(2, 10))
    # The cited mutants of the M1/M2 modules (an M4 entry's citation or group member) have rows of their own module.
    cited = sorted(k for k in found if k.endswith('.ak') and k not in M4_SUPPORT)
    for name in M4_RUN_CONTRACTS + M4_SUPPORT + tuple(cited):
        if name not in found:
            problems.append(f"M4 mutants: no row for {name}")
            continue
        n, killed, verdict, trace, boundary, equivalent, _exempt, stillborn = found[name]
        if n == 0:
            problems.append(f"M4 mutants: {name}: no mutant")
        if killed != verdict + trace + boundary:
            problems.append(f"M4 mutants: {name}: {killed} killed != {verdict} + {trace} + {boundary}")
        if killed + equivalent != n:
            problems.append(f"M4 mutants: {name}: {n - killed - equivalent} of {n} mutants neither killed nor listed equivalent")
        if stillborn:
            problems.append(f"M4 mutants: {name}: {stillborn} did not compile")
    extra = sorted(set(found) - set(M4_RUN_CONTRACTS) - set(M4_SUPPORT) - set(cited))
    if extra:
        problems.append(f"M4 mutants: rows outside M4: {extra}")
    summary = ("M4 mutants (traced): " + ms.lstrip('; ')
               + f"; {len(M4_RUN_CONTRACTS) - len(unreached) if base else 0} of {len(M4_RUN_CONTRACTS)} contracts reached; rows: "
               + ", ".join(f"{k} {v[1]}/{v[0]} killed, {v[5]} equivalent" for k, v in found.items())
               + f"; {len(identities)} identical scripts not counted")
    return problems, summary


# The line FiveWayFuzzTest prints after its run, every count present (a truncated line is no evidence).
FIVE_WAY = re.compile(r'^\s*\[five-way aiken\] required=(true|false) off=(true|false); (\d+) programs with the Aiken leg, (\d+) refused'
                      r' by the gate, (\d+) refused by the backend, (\d+) over the reference-script limit as Aiken alone; (\d+) contexts'
                      r' on both validators \((\d+) accepted, (\d+) refused by'
                      r' the Aiken validator\); ill-typed vectors (\d+), I2 violations (\d+); mismatches (\d+)\s*$', re.M)
FIVE_WAY_START = re.compile(r'\[five-way aiken\] required=')
# The toolchain tests the --five-way run needs, each run with no failure or skip.
FIVE_WAY_NEED = {'FiveWayFuzzTest', 'AikenToolchainCorpusParityTest', 'AikenToolchainPhasesTest'}
# #242 r11 C170: the saved five-way cases, run with the compiler required. Each must pass; only the control writer (a
# maintenance step, on only with JOUST_WRITE_CONTROL_PLAN) may skip, and the C167 regression must have run.
FIVE_WAY_REGRESSION = 'FiveWayRegressionTest'
FIVE_WAY_REGRESSION_MAY_SKIP = {'writeAControlPlan()'}
# The C167 regression, (#242 r12 C171) the check that saved replays never count as generated-seed coverage, and (r13)
# the overlapping-runs regression (C200) and the seed gate's overflow and sign check (C202).
FIVE_WAY_REGRESSION_MUST_RUN = ('aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared()',
                                'savedReplays_neverCountAsGeneratedSeedCoverage()',
                                'overlappingRunsOfOneProgram_countOnlyTheirOwnContexts()',
                                'seedCoverageGate_rejectsOverflowAndNonPositiveCounts()',
                                # #245 r7 C230: the ill-typed vectors judged by the shared decisions, into the five-way gate.
                                'illTypedVectors_judgedByTheSharedDecisions_intoTheFiveWayGate()')
CORPUS_ROW = re.compile(r'\[M2c toolchain corpus traces=(true|false)\] (\d+) contracts')


def testcases(directory, fqcn):
    """The test cases of one class's report: name -> 'ran', 'skipped' or 'failed'."""
    out = {}
    for f in sorted(glob.glob(os.path.join(directory, '*.xml'))):
        r = ET.parse(f).getroot()
        if r.get('name') != fqcn:
            continue
        for case in r.iter('testcase'):
            out[case.get('name')] = ('skipped' if case.find('skipped') is not None
                                     else 'failed' if case.find('failure') is not None or case.find('error') is not None else 'ran')
    return out


def check_five_way_regressions(directory, s):
    """#242 r11 C170: FiveWayRegressionTest ran with no failure, only the control writer skipped, and the C167 regression ran."""
    c = FIVE_WAY_REGRESSION
    fq = 'org.julclang.state.toolchain.' + c
    others = sorted(n for n in s if simple(n) == c and n != fq)
    problems = [f"{c}: other suites of the same name were reported too ({', '.join(others)})"] if others else []
    r = s.get(fq)
    if r is None:
        return problems + [f"{c} did not run ({fq})"]
    tests, failed, skipped, _ = r
    if tests == 0 or failed:
        problems.append(f"{c}: {tests} tests, {failed} failed")
    extra = sorted(set(skipped) - FIVE_WAY_REGRESSION_MAY_SKIP)
    if extra:
        problems.append(f"{c}: skipped {extra} (only {sorted(FIVE_WAY_REGRESSION_MAY_SKIP)} may skip)")
    cases = testcases(directory, fq)
    for must in FIVE_WAY_REGRESSION_MUST_RUN:
        if cases.get(must) != 'ran':
            problems.append(f"{c}: {must} did not run")
    return problems


def check_five_way(root):
    """The problems of julc-state-toolchain's test run of the five-way target and the toolchain's Aiken tests."""
    try:
        s = suites(os.path.join(root, 'julc-state-toolchain/build/test-results/test'))
    except ValueError as e:
        return [str(e)], "five-way: ambiguous reports"
    # By fully qualified name only, and no other suite of the same simple name (#242 review C17: a report of another
    # package must neither stand in for the expected one nor hide its failure).
    by_simple = {}
    problems = []
    for c in sorted(FIVE_WAY_NEED):
        fq = 'org.julclang.state.toolchain.' + c
        others = sorted(n for n in s if simple(n) == c and n != fq)
        if others:
            problems.append(f"{c}: other suites of the same name were reported too ({', '.join(others)})")
        r = s.get(fq)
        if r is None:
            problems.append(f"{c} did not run ({fq})")
            continue
        by_simple[c] = r
        tests, failed, skipped, _ = r
        if tests == 0 or failed or skipped:
            problems.append(f"{c}: {tests} tests, {failed} failed, {len(skipped)} skipped")
    problems += check_five_way_regressions(os.path.join(root, 'julc-state-toolchain/build/test-results/test'), s)
    out = by_simple.get('FiveWayFuzzTest', (0, 0, [], ''))[3]
    lines = FIVE_WAY.findall(out)
    starts = len(FIVE_WAY_START.findall(out))
    if len(lines) != 1 or starts != 1:
        problems.append("the five-way Aiken summary is " + ("missing" if starts == 0 else "malformed or truncated" if not lines
                        else f"ambiguous ({starts} summaries, {len(lines)} complete)"))
        return problems, "five-way: no single summary"
    required, off, programs, gate, backend, aiken_over, contexts, accepted, refused, vectors, violations, mismatches = lines[0]
    programs, gate, backend, aiken_over, contexts, accepted, refused, vectors, violations, mismatches = (
        int(x) for x in (programs, gate, backend, aiken_over, contexts, accepted, refused, vectors, violations, mismatches))
    if required != 'true':
        problems.append("FiveWayFuzzTest ran without joust.aiken.required (the property never reached the test JVM)")
    if off != 'false':
        problems.append("the five-way Aiken leg was off")
    if programs == 0 or contexts == 0:
        problems.append(f"the five-way Aiken leg ran on {programs} programs, {contexts} contexts")
    if accepted == 0 or refused == 0:
        problems.append(f"the Aiken validator accepted {accepted} and refused {refused} contexts (both are needed)")
    if accepted + refused != contexts:
        problems.append(f"{accepted} accepted + {refused} refused is not {contexts} contexts")
    if vectors == 0:
        problems.append("no ill-typed vector ran")
    if backend or violations or mismatches:
        problems.append(f"{backend} backend refusals, {violations} I2 violations, {mismatches} mismatches")
    problems += check_untranslated(out, 'five-way')   # #234 r11 C180 on the five-way Aiken leg
    corpus = by_simple.get('AikenToolchainCorpusParityTest', (0, 0, [], ''))[3]
    levels = {m.group(1) for m in CORPUS_ROW.finditer(corpus) if int(m.group(2)) >= 24}
    if levels != {'true', 'false'}:
        problems.append(f"the toolchain's corpus parity ran at the trace levels {sorted(levels)} (both are needed, 24 contracts each)")
    # #279 review F3: programs whose Aiken script alone is over the limit (ADR-0026 D7) lose their leg. FiveWayFuzzTest bounds
    # their share (2% once 100 programs are seen, so not in the gated run's 17); the count is reported here, not judged
    # (Fable F7): it is the JVM's set, saved cases included, while the programs count is the run's seeds.
    return problems, (f"five-way: {programs} programs with the Aiken leg ({gate} refused by the gate, {aiken_over} over the"
                      f" limit as Aiken alone), {contexts} contexts"
                      f" ({accepted} accepted, {refused} refused), {vectors} ill-typed vectors; corpus parity {sorted(levels)}")


def check_leg(root, traced=False):
    """The problems of julc-state-toolchain's aikenLegTest run, and a one-line summary. #253 r8: with traced, the run must
    have compared the traced builds (-Pjoust.traces), else the default ones; the leg's own line says which."""
    try:
        s = suites(os.path.join(root, 'julc-state-toolchain/build/test-results/aikenLegTest'))
    except ValueError as e:
        return [str(e)], "aikenLegTest: ambiguous reports"
    t = s.get('org.julclang.state.toolchain.AikenLegFourWayTest')
    if t is None:
        return ["aikenLegTest did not run (no AikenLegFourWayTest results)"], "aikenLegTest: no results"
    problems = []
    tests, failed, skipped, out = t
    if tests == 0 or failed or skipped:
        problems.append(f"AikenLegFourWayTest: {tests} tests, {failed} failed, {len(skipped)} skipped")
    # ADR-0026 M2c (#242 review R2): the toolchain's two phases against examples:dsl-aiken's build ran too.
    parity = s.get('org.julclang.state.toolchain.AikenToolchainParityTest')
    if parity is None:
        problems.append("AikenToolchainParityTest did not run")
    elif parity[0] == 0 or parity[1] or parity[2]:
        problems.append(f"AikenToolchainParityTest: {parity[0]} tests, {parity[1]} failed, {len(parity[2])} skipped")
    # #234 D61: I8's spread pin runs in the same compiler-required task, every test of it passing.
    spread = s.get('org.julclang.state.toolchain.AikenSpreadOrderTest')
    if spread is None:
        problems.append("AikenSpreadOrderTest did not run in aikenLegTest (no results)")
    elif spread[0] == 0 or spread[1] or spread[2]:
        problems.append(f"AikenSpreadOrderTest: {spread[0]} tests, {spread[1]} failed, {len(spread[2])} skipped")
    # #234 V212: the leg's script/description pairing (D65) runs in the same task, its built-files case too (no skip).
    pairing = s.get('org.julclang.state.toolchain.AikenLegPairingTest')
    if pairing is None:
        problems.append("AikenLegPairingTest did not run in aikenLegTest (no results)")
    elif pairing[0] == 0 or pairing[1] or pairing[2]:
        problems.append(f"AikenLegPairingTest: {pairing[0]} tests, {pairing[1]} failed, {len(pairing[2])} skipped")
    build = 'traced' if traced else 'default'
    builds = set(re.findall(r'\[aiken leg\] I8 against the JVM \(#245 C85, (\w+) build\)', out))
    if builds != {build}:
        problems.append(f"the leg compared the {', '.join(sorted(builds)) or 'no'} build(s), not the {build} one"
                        + (" (-Pjoust.traces)" if traced else ""))
    ran = re.search(r'\[aiken leg\] (\d+) four-way tests passed, (\d+) failed, (\d+) aborted, (\d+) skipped', out)
    if not ran:
        problems.append("the four-way summary is missing")
    else:
        passed, f, aborted, sk = (int(ran.group(i)) for i in range(1, 5))
        if passed == 0 or f or aborted or sk:
            problems.append(f"four-way tests: {passed} passed, {f} failed, {aborted} aborted, {sk} skipped")
    rows = {m.group(1): tuple(int(m.group(i)) for i in range(2, 6)) for m in LEG_ROW.finditer(out)}
    contexts = sum(r[0] for r in rows.values())
    if contexts == 0:
        problems.append("no context reached the Aiken leg")
    for c in sorted(LEG_CONTRACTS):
        r = rows.get(c)
        if r is None:
            problems.append(f"{c}: no row on the Aiken leg")
        elif r[1] == 0 or r[2] == 0 or r[3] != 0:
            problems.append(f"{c}: {r[1]} accepted, {r[2]} refused, {r[3]} mismatches on the Aiken leg")
    raw_problems, raw_summary = check_raw(out, 'leg')
    problems += raw_problems
    problems += check_untranslated(out, 'leg')
    return problems, (f"aikenLegTest ({build} build): {tests} tests, {failed} failed, {len(skipped)} skipped; {contexts} contexts on the Aiken leg; "
                      + raw_summary)


# #262 V1011: the M3 and M4 legs' tasks, the classes each must run, and their summary lines (AikenLegM3FourWayTest,
# AikenLegM4FourWayTest, AikenLegM3NativeTest, AikenLegM4NativeTest and AikenLeg.legSummary print them).
MILESTONE_LEGS = {
    'm3': {'leg': ('aikenLegM3Test', ('AikenLegM3FourWayTest', 'AikenToolchainM3ParityTest')),
           'native': ('aikenLegM3NativeTest', ('AikenLegM3NativeTest',))},
    'm4': {'leg': ('aikenLegM4Test', ('AikenLegM4FourWayTest', 'AikenToolchainM4ParityTest')),
           'native': ('aikenLegM4NativeTest', ('AikenLegM4NativeTest',))},
}
# #262 C331: RAW UNTRANSLATED (an edit no validator evaluated), RAW COVERAGE (rule 8's arm inventory) and a raw arm
# MISSING from the coverage report are failures too.
PROBLEM_LINE = re.compile(r'^\s*\[aiken (?:leg|native) m\d\]\s+(?:RULE 8 GATE|RAW PROBLEM|RULE 8 PROBLEM|UNPAIRED PROBLEM|MISMATCH|FAILED|BROKEN'
                          r'|RAW UNTRANSLATED|RAW COVERAGE|raw arm MISSING)\b.*$', re.M)
# #262 C331: the four-way contexts a leg skipped (not raw edits; AikenLeg.M3_UNTRANSLATED, one UNTRANSLATED line each), as
# AikenLeg.M3_EXPECTED_UNTRANSLATED pins them: on M3 exactly the five certificates past Conway's tags in JscV2M3cAttackTest,
# which the leg cannot retarget (malformed) and the native pass compares; on M4 none. Any other, or one missing, fails.
# #262 r5 C350: the RULE 8 line's class section, RawBases.byClass's "{k=v, k=v}": each class "D12 class <...>=<count>".
# r6 C354: the section is split on the exact entry separator first (a class name keeps its own commas), and each entry
# must be a whole "D12 class <n>: <name>=<count>"; so an entry without its count cannot run into the next one's name.
RULE8_CLASS_SEPARATOR = ', D12 class '
RULE8_CLASS = re.compile(r'D12 class \d+(?:/\d+)?: [^={}\s](?:[^={}]*[^={}\s])?=(\d+)')


def rule8_classes(section):
    """#262 r6 C354: the counts of a RULE 8 class section (its text between the braces), or None if an entry is not a
    whole "D12 class <n>: <name>=<count>" or a class is listed twice. An empty section has no class."""
    if section == '':
        return []
    parts = section.split(RULE8_CLASS_SEPARATOR)
    entries = [parts[0]] + ['D12 class ' + x for x in parts[1:]]
    names, counts = set(), []
    for e in entries:
        x = RULE8_CLASS.fullmatch(e)
        if x is None or e[:e.rindex('=')] in names:
            return None
        names.add(e[:e.rindex('=')])
        counts.append(int(x.group(1)))
    return counts
_PAST_CONWAY = ('[engine:junit-jupiter]/[class:org.julclang.state.toolchain.JscV2M3cAttackTest]/'
                '[method:aCertificatePastConway_isRefused_notTakenByTheLastArm()] #{} CERTIFY (certifying): not retargeted: malformed:'
                ' a TxCert of another shape: Constr {} [Constr 1 [#<hash>]{}]')
EXPECTED_MILESTONE_UNTRANSLATED = {
    'm3': [f'StakedVault {_PAST_CONWAY.format(i, tag, ", Constr 1 []")}' for i, tag in ((1, 11), (2, 12), (3, 255))]
          + [f'Steward {_PAST_CONWAY.format(i, tag, "")}' for i, tag in ((6, 11), (7, 12))],
    'm4': [],
}


# #262 r8 C359: the line boundaries str.splitlines() knows besides LF (CR, VT, FF, U+001C-U+001E, U+0085, U+2028, U+2029).
OTHER_LINE_BOUNDARIES = frozenset('\r\x0b\x0c\x1c\x1d\x1e\x85\u2028\u2029')
assert all(len(('a' + x + 'b').splitlines()) == 2 for x in OTHER_LINE_BOUNDARIES)


def milestone_line(out, prefix, pattern, what, problems):
    """#262 C331: the one line of `out` a summary printed once: every line starting with its identifying `prefix` counts
    (another build label, a truncated or a malformed copy too), and that one line must match `pattern` whole; else a
    problem and None."""
    found = [line for line in out.splitlines() if re.match(prefix, line)]
    if len(found) != 1:
        problems.append(f"{what}: {'missing' if not found else f'printed {len(found)} times'}")
        return None
    m = re.fullmatch(pattern, found[0])
    if m is None:
        problems.append(f"{what}: malformed or of another build: {found[0].strip()[:300]}")
    return m


def check_milestone(root, m, traced):
    """#262 V1011: the problems of one M3 or M4 leg run (its two tasks' results and summary lines), and a summary."""
    spec, problems, outs = MILESTONE_LEGS[m], [], {}
    for part in ('leg', 'native'):
        task, classes = spec[part]
        try:
            s = suites(os.path.join(root, 'julc-state-toolchain/build/test-results', task))
        except ValueError as e:
            return [str(e)], f"{task}: ambiguous reports"
        for c in classes:
            t = s.get('org.julclang.state.toolchain.' + c)
            if t is None:
                problems.append(f"{task}: {c} did not run (no results)")
                continue
            tests, failed, skipped, out = t
            if tests == 0 or failed or skipped:
                problems.append(f"{task}: {c}: {tests} tests, {failed} failed, {len(skipped)} skipped {skipped}")
            # #262 r7 C356: one set of line boundaries for every scan below (re.M's "\n" and splitlines() differ: U+2028,
            # U+0085, a CR from "&#13;" ...): each suite's output is split once and rejoined with "\n".
            # r8 C359: a JUnit report's output has no line boundary but LF; any other fails (a fragment of a split problem
            # line, say "[aiken leg m4]   RAW PRO" + "BLEM: ...", matches nothing below).
            other = sorted({f'U+{ord(x):04X}' for x in out if x in OTHER_LINE_BOUNDARIES})
            if other:
                problems.append(f"{task}: {c}: a line boundary other than LF in its output ({', '.join(other)})")
            outs[c] = '\n'.join(out.splitlines())
    leg_out = outs.get(spec['leg'][1][0], '')
    native_out = outs.get(spec['native'][1][0], '')
    build = r'traced \(-Pjoust\.traces\)' if traced else r'default'
    tag = re.escape(f'[aiken leg {m}]')
    ran = milestone_line(leg_out, rf'^\s*{tag} build:', rf'\s*{tag} build: {build}; (\d+) four-way tests passed, (\d+) failed, (\d+) aborted, (\d+) skipped\s*$',
                         f"the {m} four-way summary ({'traced' if traced else 'default'} build)", problems)
    if ran:
        passed, f, aborted, sk = (int(ran.group(i)) for i in range(1, 5))
        if passed == 0 or f or aborted or sk:
            problems.append(f"{m} four-way tests: {passed} passed, {f} failed, {aborted} aborted, {sk} skipped")
    # #262 r8 C359: the contract rows, and every other "<tag> <name>: ..." line of the four-way suite, by candidate: each
    # line naming "contexts on both validators", and each line of this tag starting "<name>:", must be a whole line of a
    # known kind. A row split by a separator (its fragments) so fails instead of dropping out of the rows.
    row_kinds = (rf'\s*{tag}\s+(\w+): (\d+) contexts on both validators \((\d+) accepted, (\d+) refused;.*, mismatches (\d+)\s*',
                 rf'\s*{tag}\s+\w+: \d+ passed, \d+ failed, \d+ aborted, \d+ skipped\s*',
                 rf'\s*{tag}\s+\w+: \d+ contexts the leg cannot translate \(compared by the native pass only\):\s*',
                 rf'\s*{tag}\s+observations: Observations\[started=\d+, completed=\d+, failed=\d+\]\s*')
    rows = []
    for line in leg_out.splitlines():
        named = re.match(rf'\s*{tag}\s+(\w+):', line)
        if not ('contexts on both validators' in line or (named and named.group(1) != 'build')):
            continue   # build: the four-way summary above
        kind = next(((i, x) for i, x in enumerate(re.fullmatch(k, line) for k in row_kinds) if x), None)
        if kind is None:
            problems.append(f"{m}: a malformed contract row or {m} four-way line: {line.strip()[:300]}")
        elif kind[0] == 0:
            rows.append(kind[1].groups())
    contexts = sum(int(r[1]) for r in rows)
    if not rows or contexts == 0:
        problems.append(f"no context reached the {m} Aiken leg (no contract row)")
    for c, n, _a, _r, mm in rows:
        if int(n) == 0 or int(mm):
            problems.append(f"{m} {c}: {n} contexts, {mm} mismatches on the Aiken leg")
    # #262 r5 C350: the whole RULE 8 line, its refuse-more count and its class section included (each class "name=count",
    # their sum the count; "{}" only for none), and its edits the sum of the paired, vacuous, unpaired and untranslated.
    # #262 r9 (after #253 r8's per-context off-ledger, F61): and of the off-ledger contexts and the edits of off-ledger bases.
    rule8 = milestone_line(leg_out, rf'^\s*{tag} RULE 8 m\d+:', rf'\s*{tag} RULE 8 {m}: (\d+) bases \((\d+) distinct jointly accepted contexts,'
                           rf' (\d+) arms; the mutation runs (\d+) per arm\), (\d+) edits: (\d+) paired, (\d+) vacuous, (\d+) unpaired,'
                           rf' (\d+) untranslated, (\d+) off-ledger contexts, (\d+) edits of off-ledger bases; refuse-more (\d+) by class \{{(.*)\}}\s*$',
                           f"the {m} rule 8 line (RULE 8 {m})", problems)
    edits, rule8_paired, rule8_refuse_more, rule8_arms = 0, None, None, None
    if rule8:
        bases, distinct, arms, runs, edits, paired, vacuous, unpaired, untranslated, off_contexts, off_bases, refuse_more = \
            (int(rule8.group(i)) for i in range(1, 13))
        rule8_paired, rule8_refuse_more, rule8_arms = paired, refuse_more, arms
        if bases == 0 or arms == 0 or runs == 0 or edits == 0 or paired == 0 or untranslated:
            problems.append(f"{m} rule 8: {bases} bases, {arms} arms, {runs} mutation runs per arm, {edits} edits, {paired} paired,"
                            f" {untranslated} untranslated")
        # #262 r6 C352: the distinct jointly accepted contexts are some of the bases (at least one), and the refuse-more
        # edits some of the paired ones.
        if distinct == 0 or distinct > bases:
            problems.append(f"{m} rule 8: {distinct} distinct jointly accepted contexts of {bases} bases")
        if refuse_more > paired:
            problems.append(f"{m} rule 8: refuse-more {refuse_more} exceeds the {paired} paired edits")
        if paired + vacuous + unpaired + untranslated + off_contexts + off_bases != edits:
            problems.append(f"{m} rule 8: {edits} edits, but {paired} paired + {vacuous} vacuous + {unpaired} unpaired + {untranslated} untranslated"
                            f" + {off_contexts} off-ledger contexts + {off_bases} edits of off-ledger bases")
        by_class = rule8_classes(rule8.group(13))
        if by_class is None:
            problems.append(f"{m} rule 8: a malformed or repeated class entry: {{{rule8.group(13)[:300]}}}")
        elif sum(by_class) != refuse_more or any(n == 0 for n in by_class):
            problems.append(f"{m} rule 8: refuse-more {refuse_more}, but its classes count {by_class}")
    # #262 r9 (after #253 r8's per-context off-ledger, F61): the off-ledger context gate's line (AikenLeg.offLedgerContextGate
    # on M4, its M3 twin), printed once: its evaluated edits and its edits of off-ledger bases those of the RULE 8 line, its
    # pinned occurrences the printed pin rows. A leg that drops the gate drops the line.
    off = milestone_line(leg_out, rf'^\s*{tag} off-ledger contexts:',
                         rf'\s*{tag} off-ledger contexts: (\d+) evaluated edits over (\d+) arms, (\d+) pinned occurrences; (\d+) edits of an'
                         rf' off-ledger base judged as ledger contexts\s*$', f"the {m} off-ledger context gate line", problems)
    if off and rule8:
        if int(off.group(1)) != off_contexts or int(off.group(4)) != off_bases:
            problems.append(f"{m} off-ledger contexts: {off.group(1)} evaluated and {off.group(4)} edits of off-ledger bases, but RULE 8 counts"
                            f" {off_contexts} and {off_bases}")
        pin_rows = len(re.findall(rf'^\s*{tag}   OFF-LEDGER CONTEXT PIN\t', leg_out, re.M))
        if int(off.group(3)) != pin_rows:
            problems.append(f"{m} off-ledger contexts: {off.group(3)} pinned occurrences, {pin_rows} pin rows printed")
    # #262 r5 C350: the totals line's candidates are every "rule 8: <number> edited" line (a truncated one too); on M4 the
    # separate "rule 8: <number> edits both refuse" line is its own summary; any other "rule 8: <number>" line is unknown.
    # r6 C353: and every "rule 8:" line naming "edited contexts" (or, on M4, "both refuse") anywhere, so a copy with its
    # count removed, displaced or spaced off is a candidate too.
    totals_prefix = rf'^\s*{tag} rule 8:(?: \d+ edited\b|.*\bedited contexts\b)'
    both = None
    if m == 'm3':
        totals = milestone_line(leg_out, totals_prefix, rf'\s*{tag} rule 8: (\d+) edited contexts of (\d+) contracts, (\d+) accepted by Aiken alone, (\d+) refused by it alone in a refuse-more class\s*$',
                                "the m3 rule 8 totals line", problems)
        if totals and (int(totals.group(1)) == 0 or int(totals.group(3))):
            problems.append(f"m3 rule 8: {totals.group(1)} edited contexts, {totals.group(3)} accepted by Aiken alone")
        known = (r'\d+ edited\b',)
    else:
        totals = milestone_line(leg_out, totals_prefix, rf'\s*{tag} rule 8: (\d+) edited contexts over (\d+) arms, (\d+) of them inside MapClaims; (\d+) in a D12 refuse-more class; (\d+) problems\s*$',
                                "the m4 rule 8 totals line", problems)
        if totals and (int(totals.group(1)) == 0 or int(totals.group(3)) == 0 or int(totals.group(5))):
            problems.append(f"m4 rule 8: {totals.group(1)} edited contexts, {totals.group(3)} inside MapClaims, {totals.group(5)} problems")
        both = milestone_line(leg_out, rf'^\s*{tag} rule 8:(?: \d+ edits\b|.*\bboth refuse\b)',
                              rf'\s*{tag} rule 8: (\d+) edits both refuse, the Aiken validator untraced at entry \(D12 class 1/2 or 2\)\s*$',
                              "the m4 rule 8 both-refuse line", problems)
        known = (r'\d+ edited\b', r'\d+ edits\b')
    for line in re.findall(rf'^\s*{tag} rule 8: \d.*$', leg_out, re.M):
        if not any(re.match(rf'\s*{tag} rule 8: {k}', line) for k in known):
            problems.append(f"{m}: an unknown rule 8 summary: {line.strip()[:300]}")
    if totals and rule8:
        # The two summaries count the same edits: the totals' edited contexts are the RULE 8 line's paired ones, its
        # refuse-more the RULE 8 line's.
        t_refuse = int(totals.group(4))
        if int(totals.group(1)) != rule8_paired or t_refuse != rule8_refuse_more:
            problems.append(f"{m} rule 8: the totals ({totals.group(1)} edited, {t_refuse} refuse-more) are not the RULE 8 line's"
                            f" ({rule8_paired} paired, {rule8_refuse_more} refuse-more)")
        # #262 r6 C352: on M4 the totals' arms are the RULE 8 line's, and its MapClaims edits some of the paired ones.
        if m == 'm4' and int(totals.group(2)) != rule8_arms:
            problems.append(f"m4 rule 8: the totals count {totals.group(2)} arms, the RULE 8 line {rule8_arms}")
        if m == 'm4' and int(totals.group(3)) > rule8_paired:
            problems.append(f"m4 rule 8: {totals.group(3)} edits inside MapClaims exceed the {rule8_paired} paired edits")
    if m == 'm3' and totals and int(totals.group(2)) == 0:
        problems.append("m3 rule 8: the totals count 0 contracts")
    # #262 r6 C352: the both-refuse count is the number of its diagnostics, each a whole "RAW BOTH REFUSE, AIKEN EARLIER
    # (D12): <edit>" line of the four-way suite under this leg's tag, and some of the paired edits. Such a line anywhere
    # else (another suite, another tag, M3, malformed) fails.
    earlier = 0
    for c, o in outs.items():
        for line in o.splitlines():
            if 'RAW BOTH REFUSE' not in line:
                continue
            if m == 'm4' and c == spec['leg'][1][0] and re.fullmatch(rf'\s*{tag}\s+RAW BOTH REFUSE, AIKEN EARLIER \(D12\): \S.*', line):
                earlier += 1
            else:
                problems.append(f"{m}: a both-refuse diagnostic not the m4 four-way suite's own ({c}): {line.strip()[:300]}")
    if both:
        n = int(both.group(1))
        if n != earlier:
            problems.append(f"m4 rule 8: {n} edits both refuse, but {earlier} RAW BOTH REFUSE, AIKEN EARLIER diagnostics")
        if rule8_paired is not None and n > rule8_paired:
            problems.append(f"m4 rule 8: {n} edits both refuse exceed the {rule8_paired} paired edits")
    ntag = re.escape(f'[aiken native {m}]')
    native = milestone_line(native_out, rf'^\s*{ntag} build:', rf'\s*{ntag} build: {build}; (\d+) tests passed on the Aiken builds, (\d+) failed, (\d+) aborted, (\d+) skipped; (\d+) tests\' evaluations paired with the JuLC run\s*$',
                            f"the {m} native summary ({'traced' if traced else 'default'} build)", problems)
    if native:
        passed, f, aborted, sk, paired_tests = (int(native.group(i)) for i in range(1, 6))
        if passed == 0 or f or aborted or sk or paired_tests == 0:
            problems.append(f"{m} native: {passed} passed, {f} failed, {aborted} aborted, {sk} skipped, {paired_tests} tests paired")
    total = milestone_line(native_out, rf'^\s*{ntag} total:', rf'\s*{ntag} total: (\d+) evaluations paired \(.*\); mismatches (\d+)\s*$', f"the {m} native total line", problems)
    evaluations = 0
    if total:
        evaluations = int(total.group(1))
        if evaluations == 0 or int(total.group(2)):
            problems.append(f"{m} native: {evaluations} evaluations paired, {total.group(2)} mismatches")
    # #262 r6 C355: the problem lines of every suite inspected, the parity suite's included.
    for c, o in outs.items():
        for line in PROBLEM_LINE.findall(o):
            problems.append(f"{m}: a problem line ({c}): {line.strip()[:300]}")
    # #262 r5 C351: the pinned skipped contexts only from the four-way suite, under this leg's exact tag, each a whole
    # "UNTRANSLATED <payload>" line. Any other line naming UNTRANSLATED (bare, malformed, another tag, another suite, the
    # native pass's) fails. r6 C355: only a line that is itself a problem line (reported above) is left out, not one whose
    # payload merely names RAW UNTRANSLATED.
    left = list(EXPECTED_MILESTONE_UNTRANSLATED[m])
    four_way = spec['leg'][1][0]
    for c, o in outs.items():
        for line in o.splitlines():
            if not re.search(r'\bUNTRANSLATED\b', line) or PROBLEM_LINE.fullmatch(line):
                continue
            x = re.fullmatch(rf'{tag}\s+UNTRANSLATED (\S.*?)\s*', line) if c == four_way else None
            if x is None:
                problems.append(f"{m}: a problem line: an UNTRANSLATED line not the four-way suite's own ({c}): {line.strip()[:300]}")
            elif x.group(1) in left:
                left.remove(x.group(1))
            else:
                problems.append(f"{m}: a problem line: a skipped context not expected: UNTRANSLATED {x.group(1)[:300]}")
    for x in left:
        problems.append(f"{m}: an expected skipped context not reported: UNTRANSLATED {x[:300]}")
    return problems, (f"{m} leg ({'traced' if traced else 'default'} build): {contexts} contexts, {edits} rule 8 edits,"
                      f" {evaluations} native evaluations")
# #253 r7 (C218, the coordinator's (a)): the redeemer constructors the M3 native replay evaluated that no description arm
# names, each refused by both validators on every evaluation (so no rule-8 base exists). Matched as an exact set: a new
# one needs review. StakedVault WITHDRAW #1: JscV2M3cAttackTest's "Rewards under constructor 1".
EXPECTED_UNDESCRIBED_M3 = ['StakedVault WITHDRAW #1']
UNDESCRIBED = re.compile(r'^\s*\[aiken native m3\] C218 UNDESCRIBED CONSTRUCTOR\t(.+?)\s*$', re.M)
UNDESCRIBED_COUNT = re.compile(r'^\s*\[aiken native m3\] C218: rule-8 vectors on (\d+) stakeSelf arms .*, (\d+) undescribed constructors\s*$', re.M)
ARM_LINE = re.compile(r'^\s*\[aiken native m3\] C218 ARM\t(.+?)\t(-?\d+)\s*$', re.M)
M3_DESCRIPTIONS = 'examples/dsl-aiken-m3/build/classes/java/main/META-INF/joust'


def described_arms(description):
    """#253 r7 C335: every arm a description names (RawCoverage.allArms, independently): each creation's, action's and
    purpose handler's redeemer (publish as CERTIFY), and every Lifecycle (MINT) and Calls (SPEND) constructor."""
    x = description['x-joust']

    def arm(r):
        p = r['purpose']
        return ('CERTIFY' if p == 'publish' else p.upper()) + ' #' + str(r['index'])

    out = set()
    for k in ('creations', 'actions', 'purposes'):
        for c in x.get(k, []):
            out.add(arm(c['redeemer']))
    validator = x['validator']
    if x.get('package') and '.' not in validator:
        validator = x['package'] + '.' + validator
    life = description['definitions'].get(validator + '.Lifecycle')
    if life is None:
        raise ValueError(f"no Lifecycle definition for {validator}")
    for k in life['anyOf']:
        out.add('MINT #' + str(k['index']))
    calls = description['definitions'].get(validator + '.Calls')
    for k in (calls or {}).get('anyOf', []):
        out.add('SPEND #' + str(k['index']))
    return out


def stake_self_arms(directory):
    """#253 r7 C335: the arms of every description in directory whose x-joust.stakeSelf is true, as '<contract> <arm>'."""
    import json
    out = set()
    for f in sorted(glob.glob(os.path.join(directory, '*.json'))):
        with open(f, encoding='utf-8') as fh:
            d = json.load(fh)
        if d.get('x-joust', {}).get('stakeSelf') is True:
            contract = os.path.basename(f)[:-len('.json')].rsplit('.', 1)[-1]
            out.update(contract + ' ' + a for a in described_arms(d))
    return out


NATIVE_TOTAL = re.compile(r'^\s*\[aiken native m3\] total: (\d+) evaluations paired .*; mismatches (\d+)\s*$', re.M)


def check_m3_native(directory, descriptions=None):
    """The problems of one aikenLegM3NativeTest run (its result directory), and a one-line summary. #253 r7 C335: the
    replay's arms are exactly the stakeSelf descriptions' (descriptions: their directory), each with a positive count."""
    try:
        s = suites(directory)
    except ValueError as e:
        return [str(e)], "aikenLegM3NativeTest: ambiguous reports"
    t = s.get('org.julclang.state.toolchain.AikenLegM3NativeTest')
    if t is None:
        return [f"aikenLegM3NativeTest did not run (no results in {directory})"], "aikenLegM3NativeTest: no results"
    tests, failed, skipped, out = t
    problems = []
    if tests == 0 or failed or skipped:
        problems.append(f"AikenLegM3NativeTest: {tests} tests, {failed} failed, {len(skipped)} skipped")
    totals = NATIVE_TOTAL.findall(out)
    if len(totals) != 1:
        problems.append(f"the native total line: {len(totals)} found, not one")
    elif int(totals[0][0]) == 0 or int(totals[0][1]) != 0:
        problems.append(f"the native pass: {totals[0][0]} evaluations paired, {totals[0][1]} mismatches")
    listed = UNDESCRIBED.findall(out)
    counts = UNDESCRIBED_COUNT.findall(out)
    if len(counts) != 1:
        problems.append(f"the C218 summary line: {len(counts)} found, not one")
    elif int(counts[0][0]) == 0 or int(counts[0][1]) != len(listed):
        problems.append(f"C218: {counts[0][0]} stakeSelf arms, {counts[0][1]} undescribed constructors counted, {len(listed)} listed")
    if sorted(listed) != sorted(EXPECTED_UNDESCRIBED_M3):
        problems.append(f"C218: the undescribed constructors {sorted(listed)} are not exactly the reviewed {sorted(EXPECTED_UNDESCRIBED_M3)}")
    arms = ARM_LINE.findall(out)
    names = [a for a, _ in arms]
    if len(names) != len(set(names)):
        problems.append(f"C335: an arm listed twice: {sorted(a for a in set(names) if names.count(a) > 1)}")
    for a, n in arms:
        if int(n) <= 0:
            problems.append(f"C335: {a} has {n} eligible rule-8 vectors (a positive count is required)")
    if len(counts) == 1 and int(counts[0][0]) != len(names):
        problems.append(f"C335: the summary counts {counts[0][0]} stakeSelf arms, {len(names)} are listed")
    try:
        expected = stake_self_arms(descriptions) if descriptions and os.path.isdir(descriptions) else None
    except (ValueError, KeyError, OSError) as e:
        expected, problems = None, problems + [f"C335: the stakeSelf descriptions in {descriptions} cannot be read: {e}"]
    if expected is None:
        if not any(p.startswith('C335: the stakeSelf descriptions') for p in problems):
            problems.append(f"C335: no stakeSelf descriptions at {descriptions} (the expected arms are read from them)")
    elif not expected:
        problems.append(f"C335: no stakeSelf description arm in {descriptions}")
    elif set(names) != expected:
        problems.append(f"C335: the replay's arms are not exactly the stakeSelf descriptions': missing {sorted(expected - set(names))},"
                        f" not described {sorted(set(names) - expected)}")
    return problems, (f"aikenLegM3NativeTest: {tests} tests, {failed} failed, {len(skipped)} skipped; "
                      + (f"{totals[0][0]} evaluations paired, {totals[0][1]} mismatches; " if len(totals) == 1 else "")
                      + f"{len(names)} stakeSelf arms; undescribed constructors {sorted(listed)}")


def check_junit(directory, cls, expected):
    """#253 r7 C342: one Gradle invocation's report of class cls (simple or qualified name): present once, exactly
    `expected` tests, none failed or skipped."""
    try:
        s = suites(directory)
    except ValueError as e:
        return [str(e)], f"{cls}: ambiguous reports"
    hits = [k for k in s if k == cls or simple(k) == cls]
    if len(hits) != 1:
        return [f"{cls}: {len(hits)} reports in {directory}, not one"], f"{cls}: no report"
    tests, failed, skipped, _ = s[hits[0]]
    names = CASES.get(hits[0], [])
    problems = []
    if tests != expected or len(names) != expected or failed or skipped:
        problems.append(f"{cls}: {tests} tests, {len(names)} testcase elements ({expected} expected), {failed} failed, {len(skipped)} skipped")
    # #253 r8 C348: every case once (a duplicated testcase never stands in for a missing one).
    dupes = sorted({n for n in names if names.count(n) > 1})
    if dupes:
        problems.append(f"{cls}: duplicate testcase elements {dupes}")
    return problems, f"{cls}: {tests} tests, {len(names)} cases, {failed} failed, {len(skipped)} skipped"


def check_milestone_exit(root):
    """#226 F22: at a milestone's exit every pending list is empty."""
    problems, lists = [], 0
    for f in sorted(glob.glob(os.path.join(root, '**/d10-pending*.txt'), recursive=True)):
        rel = os.path.relpath(f, root)
        if '/build/' in '/' + rel or 'node_modules' in rel:
            continue
        lists += 1
        entries = [line for line in open(f, encoding='utf-8').read().splitlines() if line.strip() and not line.lstrip().startswith('#')]
        if entries:
            problems.append(f"{rel}: {len(entries)} pending entries (a milestone exits with none)")
    return problems, f"milestone exit: {lists} pending lists, {len(problems)} not empty"


def main(argv):
    root = argv[argv.index('--root') + 1] if '--root' in argv else '.'
    if '--milestone-exit' in argv:
        problems, summary = check_milestone_exit(root)
    elif '--leg' in argv:
        problems, summary = check_leg(root, traced='--traced' in argv)
    elif '--five-way' in argv:
        problems, summary = check_five_way(root)
    elif '--junit' in argv:
        i = argv.index('--junit')
        problems, summary = check_junit(argv[i + 1], argv[i + 2], int(argv[i + 3]))
    elif '--m3-native' in argv:
        i = argv.index('--m3-native')
        d = argv[i + 1] if i + 1 < len(argv) and not argv[i + 1].startswith('--') else os.path.join(
            root, 'julc-state-toolchain/build/test-results/aikenLegM3NativeTest')
        descriptions = argv[argv.index('--descriptions') + 1] if '--descriptions' in argv else os.path.join(root, M3_DESCRIPTIONS)
        problems, summary = check_m3_native(d, descriptions)
    elif '--m4-mutants' in argv:
        if '--traced' not in argv:
            print("::error::--m4-mutants needs --traced: the traced run is M4's D10 gate (trace kills count only in a traced"
                  " run; a default run's verdict kills equal the traced run's), as for M2")
            return 1
        problems, summary = check_m4_mutants(root)
    elif '--m3' in argv or '--m4' in argv:
        problems, summary = check_milestone(root, 'm3' if '--m3' in argv else 'm4', traced='--traced' in argv)
    else:
        if '--m1' in argv and ('--m2' in argv or '--no-mutants' in argv):
            print("::error::--m1 is the M1 mutants alone: not with --m2 or --no-mutants")
            return 1
        problems, summary = check_parity(root, traced='--traced' in argv, mutants='--no-mutants' not in argv, m2='--m2' in argv,
                                         m1='--m1' in argv)
    print(summary)
    if problems:
        print("::error::" + "; ".join(problems))
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
