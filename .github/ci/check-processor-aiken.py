#!/usr/bin/env python3
"""The aiken-processor job's check (#244 r9, r10 C170): julc-state-processor's compiler-backed suites ran in full.

For each required class, the test methods its source declares (read at check time from the @Test methods, so the list
cannot go stale) must each have exactly one <testcase> in the class's JUnit XML, and no other testcase may be there; none
may be skipped or failed. A partial report (a filtered or partly discovered class), a missing method and a renamed one
all fail. The closing step must also have closed every validator with a mutation run.

    python3 .github/ci/check-processor-aiken.py [repo root]

Its tests: scripts/test/processor_aiken_check_test.py.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = 'org.julclang.state.processor'
SOURCES = 'julc-state-processor/src/test/java/org/julclang/state/processor'
RESULTS = 'julc-state-processor/build/test-results/test'

# AikenBuildModesParityTest (#230 review round 5, D14), the M3 fixtures with mutation runs, and their closing step.
NEED = ['AikenBuildModesParityTest', 'AikenBatchEvaluationTest', 'AikenDeskEvaluationTest', 'AikenGuildEvaluationTest',
        'AikenKeyedEvaluationTest', 'AikenKeysEvaluationTest', 'AikenMigrationEvaluationTest', 'AikenOwnedEvaluationTest',
        'AikenPurposeGovernorsEvaluationTest', 'AikenPurposesEvaluationTest', 'AikenMutationClosingTest']
VALIDATORS = ['Bank', 'Desk', 'Drifter', 'Elder', 'Guild', 'Heir', 'Keys', 'Pool', 'Registry', 'Rewarder', 'Settler', 'Staked']

# What the reader below does not model: a class using one of these fails the check (fail closed) until it does.
UNSUPPORTED = re.compile(r'@(ParameterizedTest|RepeatedTest|TestFactory|TestTemplate|Nested|DisplayName|DisplayNameGeneration)\b'
                         r'|\bclass\s+\w+\s+extends\b')
TEST = re.compile(r'@Test\b(?!\w)')
METHOD = re.compile(r'@Test\b((?:\s*@\w+(?:\.\w+)*(?:\([^()]*\))?)*)\s*(?:(?:public|protected|private|static|final)\s+)*'
                    r'void\s+(\w+)\s*\(')


def inventory(source):
    """The @Test methods a test class's source declares, and the problems reading it."""
    text = re.sub(r'/\*.*?\*/', '', source, flags=re.S)
    text = re.sub(r'//[^\n]*', '', text)
    problems = []
    m = UNSUPPORTED.search(text)
    if m:
        problems.append(f'unsupported by the inventory reader: {m.group(0)}')
    names = [m.group(2) for m in METHOD.finditer(text)]
    if len(names) != len(TEST.findall(text)):
        problems.append(f'{len(TEST.findall(text))} @Test annotations but {len(names)} test methods read')
    if len(set(names)) != len(names):
        problems.append('a test method name repeats')
    if not names:
        problems.append('no @Test method')
    return names, problems


def check(root='.'):
    root = Path(root)
    problems, lines, closing = [], [], ''
    for c in NEED:
        src = root / SOURCES / f'{c}.java'
        if not src.is_file():
            problems.append(f'{c}: no source {src}')
            continue
        names, read = inventory(src.read_text())
        problems += [f'{c}: {p}' for p in read]
        fs = list((root / RESULTS).glob(f'TEST-{PACKAGE}.{c}.xml'))
        if not fs:
            problems.append(f'{c}: no report')
            continue
        r = ET.parse(fs[0]).getroot()
        cases = [tc for tc in r.iter('testcase')]
        got = [tc.get('name') for tc in cases]
        want = [n + '()' for n in names]
        missing = sorted(set(want) - set(got))
        extra = sorted(set(got) - set(want))
        repeated = sorted({g for g in got if got.count(g) > 1})
        skipped = sorted(tc.get('name') for tc in cases if tc.find('skipped') is not None)
        failed = sorted(tc.get('name') for tc in cases if tc.find('failure') is not None or tc.find('error') is not None)
        if any(tc.get('classname') not in (None, f'{PACKAGE}.{c}') for tc in cases):
            problems.append(f'{c}: a testcase of another class')
        if int(r.get('skipped', 0)) or skipped:
            problems.append(f'{c}: skipped {skipped or r.get("skipped")}')
        if int(r.get('failures', 0)) + int(r.get('errors', 0)) or failed:
            problems.append(f'{c}: failed {failed or (r.get("failures"), r.get("errors"))}')
        if missing:
            problems.append(f'{c}: test methods with no testcase in the report: {missing}')
        if extra:
            problems.append(f'{c}: testcases no test method declares: {extra}')
        if repeated:
            problems.append(f'{c}: testcases repeated: {repeated}')
        lines.append(f'{c}: {len(want)} test methods in the source, {len(got)} testcases, {len(skipped)} skipped, {len(failed)} failed')
        if c == 'AikenMutationClosingTest':
            out = r.find('system-out')
            closing = (out.text if out is not None else '') or ''
    for v in VALIDATORS:
        if not re.search(rf'D10 closing: t\.aiken\.{v}Validator: .*all consumed.*each run alone on every vector', closing):
            problems.append(f'the closing step did not close {v}')
    lines += [l for l in closing.splitlines() if l.startswith('D10 closing')]
    return problems, lines


def main():
    problems, lines = check(sys.argv[1] if len(sys.argv) > 1 else '.')
    for l in lines:
        print(l)
    for p in problems:
        print(f'::error::{p}')
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
