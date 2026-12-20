#!/usr/bin/env python3
"""ADR-0026 D10, no silent skip (#234 review D3, D7, C13, C18): the checks after the aiken job's test runs.

After `:examples:dsl-aiken:test`: every parity class ran at least one test, none failed or was skipped (but the mutants
in a run that leaves them out), and the Aiken legs evaluated a non-zero number of transactions with no mismatch. The
mutation summary must be consistent (killed + survived + did not compile = mutants, every survivor equivalent, none that
did not compile, no broken run). With --traced, refusals were compared by trace class and tied to their .jsc sites.

With --m2 (a run with -Pjoust.aiken.mutantsM2, ADR-0026 M2): the mutants cover the M2 contracts and support modules too,
and the four-way tests the M2 contracts' mutants run on reached every M2 contract (tests and evaluations, unmutated).

With mutants, ADR-0026 D10 as tightened by #226 F21/F22: the D10 line is there (kills by a verdict, by a trace class and by a
support-library unit test reported apart; every group mutant killed by a verdict) and no D10 problem was printed (a kind with no kill, a citation
of a check not killed by a verdict, a stale entry or exemption, a group not killed).

With --milestone-exit (F22): no pending list (`d10-pending*.txt`, anywhere but build and node_modules) has an entry.

With --leg: `:julc-state-toolchain:aikenLegTest` ran its test with no failure or skip, and the four-way tests ran with
the Aiken leg on (none aborted or skipped), reaching it with a non-zero number of contexts.

    check-aiken-parity.py [--traced] [--no-mutants] [--m2] [--root DIR]
    check-aiken-parity.py --leg [--root DIR]
    check-aiken-parity.py --milestone-exit [--root DIR]

Its tests: scripts/test/aiken_parity_test.py.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

NEED = {'AikenParityTest', 'AikenHashFixtureTest', 'AikenMutationTest', 'M1VectorsAikenTest', 'M1RefusalsAikenTest', 'ProbeAikenTest', 'Dsl2AikenTest',
        'GuardsAikenTest', 'VaultAikenTest', 'EscrowAikenTest', 'VaultDescriptionAikenTest', 'EscrowDescriptionAikenTest'}
# The whole summary line AikenMutationTest prints, every count present (#234 review C26: a truncated line is no evidence).
MUTATION = re.compile(r'^\s*\[aiken mutants\] (\d+) mutants, (\d+) killed, (\d+) survived \((\d+) equivalent\), (\d+) did not compile,'
                      r' (\d+) broken runs\s*$', re.M)
MUTATION_START = re.compile(r'\[aiken mutants\] \d+ mutants, ')
# The contracts the four-way Aiken leg must reach, each with accepted and refused contexts and no mismatch (C21).
LEG_CONTRACTS = {'Branches', 'Counter2', 'Escrow', 'Oracle', 'Pledges', 'Vault', 'Vectors'}
# ADR-0026 M2: the contracts whose mutants run on the toolchain's four-way tests (-Pjoust.aiken.mutantsM2), each reached.
M2_CONTRACTS = {'Crowdfund', 'StdBytes', 'Coins', 'Wards', 'Dex', 'Pot', 'Council', 'Ratio', 'Stash', 'StashReader', 'Tips',
                'Tipper', 'Stall', 'Kiosk', 'Inbox', 'Treasury'}
D10 = re.compile(r'\[aiken mutants\] D10: (\d+) killed by a verdict, (\d+) by a trace class alone \(I8\), (\d+) by a support-library'
                 r' unit test alone \(F21 boundary\); (\d+) group mutants, (\d+) killed by a verdict')
D10_PROBLEM = re.compile(r'D10 PROBLEM: (.*)')
SCOPE = re.compile(r'\[aiken mutants\] scope: (M1\+M2|M1)\b')
BASELINE = re.compile(r'\[aiken mutants\] four-way scenarios \(toolchain\), unmutated: (.*)$', re.M)
BASELINE_ROW = re.compile(r'(\w+) (\d+) tests/(\d+) evaluations')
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
        skipped = [case.get('name') for case in root.iter('testcase') if case.find('skipped') is not None]
        out[name] = (int(root.get('tests')), int(root.get('failures')) + int(root.get('errors')), skipped,
                     ''.join(e.text or '' for e in root.iter('system-out')))
    return out


def simple(fqcn):
    return fqcn.rsplit('.', 1)[-1]


def check_parity(root, traced=False, mutants=True, m2=False):
    """The problems of examples:dsl-aiken's run, and a one-line summary."""
    try:
        s = suites(os.path.join(root, 'examples/dsl-aiken/build/test-results/test'))
    except ValueError as e:
        return [str(e)], "examples:dsl-aiken: ambiguous reports"
    problems = []
    tests = sum(t for t, _, _, _ in s.values())
    failed = sum(f for _, f, _, _ in s.values())
    out = ''.join(o for _, _, _, o in s.values())
    skipped = [f"{simple(c)}.{n}" for c, (_, _, sk, _) in s.items() for n in sk if not (simple(c) == 'AikenMutationTest' and not mutants)]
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
    if traced and compared == 0:
        problems.append("no trace class compared (-Pjoust.traces)")
    if traced and not (sites and int(sites.group(1)) > 0):
        problems.append("no traced refusal tied to its .jsc site")

    summary = (f"examples:dsl-aiken: {tests} tests, {failed} failed, {len(skipped)} skipped; Aiken legs: {legs} evaluations on"
               f" both validators, {mismatches} mismatches; {compared} trace classes compared")
    if mutants:
        m = MUTATION.search(out)
        if not m:
            problems.append("the mutation summary is malformed or truncated" if MUTATION_START.search(out) else "the mutation summary is missing")
        else:
            n, killed, survived, equivalent, stillborn = (int(m.group(i)) for i in range(1, 6))
            broken = int(m.group(6))
            summary += f"; mutants: {n}, {killed} killed, {survived} survived ({equivalent} equivalent), {stillborn} did not compile"
            if n == 0:
                problems.append("no mutant")
            if killed + survived + stillborn != n:
                problems.append(f"mutants: {killed} killed + {survived} survived + {stillborn} did not compile != {n}")
            if survived != equivalent:
                problems.append(f"mutants: {survived - equivalent} survivors not listed as equivalent")
            if stillborn:
                problems.append(f"mutants: {stillborn} did not compile")
            if broken:
                problems.append(f"mutants: {broken} broken runs")
        d10 = D10.search(out)
        if not d10:
            problems.append("the D10 line is missing (kills by verdict and by trace, group mutants)")
        else:
            verdicts, traces, boundary, groups, groups_killed = (int(d10.group(i)) for i in range(1, 6))
            summary += (f"; D10: {verdicts} verdict kills, {traces} trace kills, {boundary} unit-test kills, {groups_killed} of {groups}"
                        " group mutants killed by a verdict")
            if groups_killed != groups:
                problems.append(f"D10: {groups - groups_killed} group mutants not killed by a verdict")
        for p in D10_PROBLEM.finditer(out):
            problems.append("D10: " + p.group(1).strip())
        scope = SCOPE.search(out)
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


def check_leg(root):
    """The problems of julc-state-toolchain's aikenLegTest run, and a one-line summary."""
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
    return problems, f"aikenLegTest: {tests} tests, {failed} failed, {len(skipped)} skipped; {contexts} contexts on the Aiken leg"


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
        problems, summary = check_leg(root)
    else:
        problems, summary = check_parity(root, traced='--traced' in argv, mutants='--no-mutants' not in argv, m2='--m2' in argv)
    print(summary)
    if problems:
        print("::error::" + "; ".join(problems))
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
