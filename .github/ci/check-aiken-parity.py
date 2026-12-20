#!/usr/bin/env python3
"""ADR-0026 D10, no silent skip (#234 review D3, D7, C13, C18): the checks after the aiken job's test runs.

After `:examples:dsl-aiken:test`: every parity class ran at least one test, none failed or was skipped (but the mutants
in a run that leaves them out), and the Aiken legs evaluated a non-zero number of transactions with no mismatch. The
mutation summary must be consistent (killed + survived + did not compile = mutants, every survivor equivalent, none that
did not compile, no broken run). In both builds (--traced or not), refusals were compared by trace class and tied to
their .jsc sites: the default build traces the transition `require` keys, the traced one also names each failing check.

With --leg: `:julc-state-toolchain:aikenLegTest` ran its tests with no failure or skip (the four-way tests and the
toolchain's parity with examples:dsl-aiken), and the four-way tests ran with the Aiken leg on (none aborted or skipped),
reaching it with a non-zero number of contexts.

With --five-way (#242 review C2/C3/R2): `:julc-state-toolchain:test` ran FiveWayFuzzTest with the compiler required and
the Aiken leg on: generated programs reached the Aiken validator (contexts on both validators, some accepted), ill-typed
vectors ran, with no mismatch and no I2 violation; and the toolchain's corpus parity (M1 and M2, both trace levels) and
its phase tests ran with no failure or skip.

    check-aiken-parity.py [--traced] [--no-mutants] [--root DIR]
    check-aiken-parity.py --leg [--root DIR]
    check-aiken-parity.py --five-way [--root DIR]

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


# The line FiveWayFuzzTest prints after its run, every count present (a truncated line is no evidence).
FIVE_WAY = re.compile(r'^\s*\[five-way aiken\] required=(true|false) off=(true|false); (\d+) programs with the Aiken leg, (\d+) refused'
                      r' by the gate, (\d+) refused by the backend; (\d+) contexts on both validators \((\d+) accepted, (\d+) refused by'
                      r' the Aiken validator\); ill-typed vectors (\d+), I2 violations (\d+); mismatches (\d+)\s*$', re.M)
FIVE_WAY_START = re.compile(r'\[five-way aiken\] required=')
# The toolchain tests the --five-way run needs, each run with no failure or skip.
FIVE_WAY_NEED = {'FiveWayFuzzTest', 'AikenToolchainCorpusParityTest', 'AikenToolchainPhasesTest'}
CORPUS_ROW = re.compile(r'\[M2c toolchain corpus traces=(true|false)\] (\d+) contracts')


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
    out = by_simple.get('FiveWayFuzzTest', (0, 0, [], ''))[3]
    lines = FIVE_WAY.findall(out)
    starts = len(FIVE_WAY_START.findall(out))
    if len(lines) != 1 or starts != 1:
        problems.append("the five-way Aiken summary is " + ("missing" if starts == 0 else "malformed or truncated" if not lines
                        else f"ambiguous ({starts} summaries, {len(lines)} complete)"))
        return problems, "five-way: no single summary"
    required, off, programs, gate, backend, contexts, accepted, refused, vectors, violations, mismatches = lines[0]
    programs, gate, backend, contexts, accepted, refused, vectors, violations, mismatches = (
        int(x) for x in (programs, gate, backend, contexts, accepted, refused, vectors, violations, mismatches))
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
    corpus = by_simple.get('AikenToolchainCorpusParityTest', (0, 0, [], ''))[3]
    levels = {m.group(1) for m in CORPUS_ROW.finditer(corpus) if int(m.group(2)) >= 24}
    if levels != {'true', 'false'}:
        problems.append(f"the toolchain's corpus parity ran at the trace levels {sorted(levels)} (both are needed, 24 contracts each)")
    return problems, (f"five-way: {programs} programs with the Aiken leg ({gate} refused by the gate), {contexts} contexts"
                      f" ({accepted} accepted, {refused} refused), {vectors} ill-typed vectors; corpus parity {sorted(levels)}")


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
    # ADR-0026 M2c (#242 review R2): the toolchain's two phases against examples:dsl-aiken's build ran too.
    parity = s.get('org.julclang.state.toolchain.AikenToolchainParityTest')
    if parity is None:
        problems.append("AikenToolchainParityTest did not run")
    elif parity[0] == 0 or parity[1] or parity[2]:
        problems.append(f"AikenToolchainParityTest: {parity[0]} tests, {parity[1]} failed, {len(parity[2])} skipped")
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
    elif '--five-way' in argv:
        problems, summary = check_five_way(root)
    else:
        problems, summary = check_parity(root, traced='--traced' in argv, mutants='--no-mutants' not in argv)
    print(summary)
    if problems:
        print("::error::" + "; ".join(problems))
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
