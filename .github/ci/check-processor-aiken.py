#!/usr/bin/env python3
"""The aiken-processor jobs' checks (#244 r9, r10 C170): julc-state-processor's compiler-backed suites ran in full.

For each required class, the test methods its source declares (read at check time from the @Test methods, so the list
cannot go stale) must each have exactly one <testcase> in the class's JUnit XML, and no other testcase may be there; none
may be skipped or failed. A partial report (a filtered or partly discovered class), a missing method and a renamed one
all fail. The closing step must have closed every mutation-tested validator.

CI runs the suite in shards (.github/ci/processor-aiken-shards.txt, the aiken-processor matrix): each shard checks its
own classes (--shard NAME), and aiken-processor-check checks the union (--union NAME=DIR ...): every shard reported, each
required class in exactly one shard and in full, every test class of the module in exactly one shard, the closing step
in every shard and in full, and each mutation-tested validator closed in exactly one shard.

    python3 .github/ci/check-processor-aiken.py [--root DIR]                      # the whole suite, one report directory
    python3 .github/ci/check-processor-aiken.py --shard NAME [--root DIR]         # one shard's report directory
    python3 .github/ci/check-processor-aiken.py --union NAME=DIR ... [--root DIR]  # every shard's report directory

Its tests: scripts/test/processor_aiken_check_test.py.
"""
import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = 'org.julclang.state.processor'
SOURCES = 'julc-state-processor/src/test/java/org/julclang/state/processor'
RESULTS = 'julc-state-processor/build/test-results/test'
SHARDS = '.github/ci/processor-aiken-shards.txt'
CLOSING = 'AikenMutationClosingTest'
REST = 'rest'

# AikenBuildModesParityTest (#230 review round 5, D14), the M3 fixtures with mutation runs, and their closing step.
NEED = ['AikenBuildModesParityTest', 'AikenBatchEvaluationTest', 'AikenDeskEvaluationTest', 'AikenGuildEvaluationTest',
        'AikenKeyedEvaluationTest', 'AikenKeysEvaluationTest', 'AikenMigrationEvaluationTest', 'AikenOwnedEvaluationTest',
        'AikenPurposeGovernorsEvaluationTest', 'AikenPurposesEvaluationTest', CLOSING]
VALIDATORS = ['Bank', 'Desk', 'Drifter', 'Elder', 'Guild', 'Heir', 'Keys', 'Pool', 'Registry', 'Rewarder', 'Settler', 'Staked']

# What the reader below does not model: a class using one of these fails the check (fail closed) until it does.
UNSUPPORTED = re.compile(r'@(ParameterizedTest|RepeatedTest|TestFactory|TestTemplate|Nested|DisplayName|DisplayNameGeneration)\b'
                         r'|\bclass\s+\w+\s+extends\b')
TEST = re.compile(r'@Test\b(?!\w)')
METHOD = re.compile(r'@Test\b((?:\s*@\w+(?:\.\w+)*(?:\([^()]*\))?)*)\s*(?:(?:public|protected|private|static|final)\s+)*'
                    r'void\s+(\w+)\s*\(')
CLOSED = re.compile(r'^D10 closing: t\.aiken\.(\w+)Validator: .*all consumed.*each run alone on every vector', re.M)
KINDS = re.compile(r'^D10 closing: (\d+) kind points, the reverse verdict broken on each', re.M)
ANY_TEST = re.compile(r'@(Test|ParameterizedTest|TestFactory|RepeatedTest|TestTemplate)\b')


def strip_comments(source):
    return re.sub(r'//[^\n]*', '', re.sub(r'/\*.*?\*/', '', source, flags=re.S))


def inventory(source):
    """The @Test methods a test class's source declares, and the problems reading it."""
    text = strip_comments(source)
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


def shards(root):
    """The named shards and their classes, in file order; REST (every other class) is implicit."""
    out = {}
    for line in (Path(root) / SHARDS).read_text().splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        name, classes = line.split(':', 1)
        out[name.strip()] = classes.split()
    return out


def test_classes(root):
    """Every class of the module's test sources with a JUnit test (simple names)."""
    return sorted(p.stem for p in (Path(root) / SOURCES).glob('*.java') if ANY_TEST.search(strip_comments(p.read_text())))


def reports(directory):
    out = {}
    for f in Path(directory).glob(f'TEST-{PACKAGE}.*.xml'):
        r = ET.parse(f).getroot()
        out[r.get('name').rsplit('.', 1)[-1]] = r
    return out


def check_class(root, c, r):
    """The problems of required class c's report r (None: no report) against its source, and a summary line."""
    src = Path(root) / SOURCES / f'{c}.java'
    if not src.is_file():
        return [f'{c}: no source {src}'], None
    names, read = inventory(src.read_text())
    problems = [f'{c}: {p}' for p in read]
    if r is None:
        return problems + [f'{c}: no report'], None
    cases = list(r.iter('testcase'))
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
    return problems, f'{c}: {len(want)} test methods in the source, {len(got)} testcases, {len(skipped)} skipped, {len(failed)} failed'


def closed(r):
    """The validators a closing report closed, its closing lines, and how many kind points its C100 check took."""
    out = r.find('system-out') if r is not None else None
    text = (out.text if out is not None else '') or ''
    kinds = KINDS.findall(text)
    return CLOSED.findall(text), [l for l in text.splitlines() if l.startswith('D10 closing')], int(kinds[0]) if kinds else 0


def kinds_problem(vs, kinds):
    """#244 r8 C100's check on the real kind points: it ran wherever a validator closed."""
    return [] if not vs or kinds > 0 else ['the closing step closed validators but checked no kind point']


def assigned(root, shard):
    """The required classes a shard runs (the closing step runs in every shard)."""
    named = shards(root)
    if shard == REST:
        taken = {c for cs in named.values() for c in cs}
        return [c for c in NEED if c not in taken]
    if shard not in named:
        return None
    return [c for c in NEED if c in named[shard]] + [CLOSING]


def check_shard(root, shard, directory):
    """One shard's report directory: its required classes in full, and no other shard's. Returns (problems, lines, the
    validators its closing step closed)."""
    mine = assigned(root, shard)
    if mine is None:
        return [f'no shard {shard} in {SHARDS}'], [], []
    reps = reports(directory)
    problems, lines = [], []
    for c in mine:
        p, line = check_class(root, c, reps.get(c))
        problems += [f'shard {shard}: {x}' for x in p]
        if line:
            lines.append(f'shard {shard}: {line}')
    for c in NEED:
        if c not in mine and c in reps:
            problems.append(f'shard {shard}: {c} ran here, but {SHARDS} gives it to another shard')
    vs, closing, kinds = closed(reps.get(CLOSING))
    problems += [f'shard {shard}: {p}' for p in kinds_problem(vs, kinds)]
    lines += [f'shard {shard}: {l}' for l in closing]
    return problems, lines, vs


def check_union(root, dirs):
    """Every shard's report directory (dirs: shard name -> directory)."""
    problems, lines = [], []
    named = shards(root)
    expected = list(named) + [REST]
    if sorted(dirs) != sorted(expected):
        problems.append(f'shards reported {sorted(dirs)}, but {SHARDS} names {sorted(expected)}')
    for s, cs in named.items():
        for c in cs:
            if c == CLOSING:
                problems.append(f'{SHARDS}: {CLOSING} runs in every shard; it is not listed')
            elif not (Path(root) / SOURCES / f'{c}.java').is_file():
                problems.append(f'{SHARDS}: shard {s} names {c}, which is no test class of the module')
    listed = [c for cs in named.values() for c in cs]
    for c in sorted({c for c in listed if listed.count(c) > 1}):
        problems.append(f'{SHARDS}: {c} is in more than one shard')
    closings, ran = {}, {}
    for s, d in dirs.items():
        p, l, vs = check_shard(root, s, d)
        problems += p
        lines += l
        for v in vs:
            closings.setdefault(v, []).append(s)
        for c in reports(d):
            ran.setdefault(c, []).append(s)
    for v in VALIDATORS:
        if v not in closings:
            problems.append(f'the closing step closed {v} in no shard')
    for v, ss in sorted(closings.items()):
        if len(ss) > 1:
            problems.append(f'the closing step closed {v} in more than one shard: {sorted(ss)}')
    for c in test_classes(root):
        ss = ran.get(c, [])
        if c == CLOSING:
            if sorted(ss) != sorted(dirs):
                problems.append(f'{CLOSING} ran in {sorted(ss)}, not in every shard')
        elif len(ss) != 1:
            problems.append(f'{c} ran in {len(ss)} shards {sorted(ss)}: each test class runs in exactly one')
    return problems, lines


def check(root='.', directory=None):
    """The whole suite in one report directory."""
    root = Path(root)
    reps = reports(directory or root / RESULTS)
    problems, lines = [], []
    for c in NEED:
        p, line = check_class(root, c, reps.get(c))
        problems += p
        if line:
            lines.append(line)
    vs, closing, kinds = closed(reps.get(CLOSING))
    problems += kinds_problem(vs, kinds)
    for v in VALIDATORS:
        if v not in vs:
            problems.append(f'the closing step did not close {v}')
    return problems, lines + closing


def main(argv=None):
    a = argparse.ArgumentParser()
    a.add_argument('--root', default='.')
    a.add_argument('--shard')
    a.add_argument('--union', nargs='+', metavar='NAME=DIR')
    a.add_argument('legacy_root', nargs='?')
    args = a.parse_args(argv)
    root = args.legacy_root or args.root
    if args.union:
        problems, lines = check_union(root, dict(x.split('=', 1) for x in args.union))
    elif args.shard:
        problems, lines, _ = check_shard(root, args.shard, Path(root) / RESULTS)
    else:
        problems, lines = check(root)
    for l in lines:
        print(l)
    for p in problems:
        print(f'::error::{p}')
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
