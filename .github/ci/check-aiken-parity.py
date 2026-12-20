#!/usr/bin/env python3
"""ADR-0026 D10, no silent skip (#234 review D3, D7, C13, C18): the checks after the aiken job's test runs.

After `:examples:dsl-aiken:test`: every parity class ran at least one test, none failed or was skipped (but the mutants
in a run that leaves them out), and the Aiken legs evaluated a non-zero number of transactions with no mismatch. The
mutation summary must be consistent (killed + survived + did not compile = mutants, every survivor equivalent, none that
did not compile, no broken run). In both builds (--traced or not), refusals were compared by trace class and tied to
their .jsc sites: the default build traces the transition `require` keys, the traced one also names each failing check.

With --leg: `:julc-state-toolchain:aikenLegTest` ran its test with no failure or skip, and the four-way tests ran with
the Aiken leg on (none aborted or skipped), reaching it with a non-zero number of contexts.

    check-aiken-parity.py [--traced] [--no-mutants] [--root DIR]
    check-aiken-parity.py --leg [--root DIR]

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


def check_parity(root, traced=False, mutants=True):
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
    # #230 review round 4 (D7): both builds trace the transition `require` keys (the default one names no check), so
    # refusals are compared by trace class, and tied to their .jsc sites, in both.
    if compared == 0:
        problems.append("no trace class compared" + (" (-Pjoust.traces)" if traced else " (the default build)"))
    if not (sites and int(sites.group(1)) > 0):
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


def main(argv):
    root = argv[argv.index('--root') + 1] if '--root' in argv else '.'
    if '--leg' in argv:
        problems, summary = check_leg(root)
    else:
        problems, summary = check_parity(root, traced='--traced' in argv, mutants='--no-mutants' not in argv)
    print(summary)
    if problems:
        print("::error::" + "; ".join(problems))
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
