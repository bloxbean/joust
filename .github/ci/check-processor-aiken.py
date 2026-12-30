#!/usr/bin/env python3
"""The aiken-processor jobs' checks (#244 r9, r10 C170, r12 C171/C172): julc-state-processor's suites ran in full.

The inventory is JUnit's own: the Gradle task :julc-state-processor:testInventory runs the launcher's discovery API over
the module's test package, unfiltered (TestInventory), and writes each test's class and testcase name
(build/test-inventory/inventory.json). A test the check cannot match one to one with a testcase (a dynamic test's
factory, a parameterized or other template, a nested class) is listed as refused, and the check fails on it.

Every discovered test must have exactly one passing <testcase> in the reports, and the reports no testcase the
inventory lacks. No test may skip but the reporting-only AikenCorpusSizeReport.sizes() (SKIP_ALLOWED, by exact name:
it measures script sizes only under -Djoust.sizes=true). The required classes (AikenBuildModesParityTest, the M3 fixtures
with mutation runs, the closing step: NEED) must each be in the inventory, whatever the shard file says (r13 C176).

CI runs the suite in shards (.github/ci/processor-aiken-shards.txt, the aiken-processor matrix): a named shard runs the
classes its line names, `rest` every other class, and the closing step runs in every shard. Each shard checks its own
report directory (--shard NAME): every class it should run, in full, and no class of another shard. aiken-processor-check
checks the union (--union NAME=DIR ...): every shard reported, the same inventory in each, every discovered test exactly
once (the closing step's once per shard), and each mutation-tested validator closed in exactly one shard, its kind check
run wherever a validator closed. The union also needs a reference inventory (--reference), discovered by
aiken-processor-check itself on the checked-out commit without running a test: every shard's inventory must equal it
(r13 C177), and each artifact must hold exactly one inventory (C180).

    python3 .github/ci/check-processor-aiken.py [--root DIR]                      # the whole suite, one report directory
    python3 .github/ci/check-processor-aiken.py --shard NAME [--root DIR]         # one shard's report directory
    python3 .github/ci/check-processor-aiken.py --union NAME=DIR ... --reference INVENTORY [--root DIR]
                                                                                  # every shard's artifact directory

Its tests: scripts/test/processor_aiken_check_test.py.
"""
import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

PACKAGE = 'org.julclang.state.processor'
SOURCES = 'julc-state-processor/src/test/java/org/julclang/state/processor'
RESULTS = 'julc-state-processor/build/test-results/test'
INVENTORY = 'julc-state-processor/build/test-inventory/inventory.json'
SHARDS = '.github/ci/processor-aiken-shards.txt'
CLOSING = 'AikenMutationClosingTest'
REST = 'rest'

# AikenBuildModesParityTest (#230 review round 5, D14), the M3 fixtures with mutation runs, and their closing step.
NEED = ['AikenBuildModesParityTest', 'AikenBatchEvaluationTest', 'AikenDeskEvaluationTest', 'AikenGuildEvaluationTest',
        'AikenKeyedEvaluationTest', 'AikenKeysEvaluationTest', 'AikenMigrationEvaluationTest', 'AikenOwnedEvaluationTest',
        'AikenPurposeGovernorsEvaluationTest', 'AikenPurposesEvaluationTest', CLOSING]
# The only tests that may skip, by class and testcase name: a size report that runs only under -Djoust.sizes=true.
SKIP_ALLOWED = {('AikenCorpusSizeReport', 'sizes()')}
VALIDATORS = ['Bank', 'Desk', 'Drifter', 'Elder', 'Guild', 'Heir', 'Keys', 'Pool', 'Registry', 'Rewarder', 'Settler', 'Staked']

CLOSED = re.compile(r'^D10 closing: t\.aiken\.(\w+)Validator: .*all consumed.*each run alone on every vector', re.M)
KINDS = re.compile(r'^D10 closing: (\d+) kind points, the reverse verdict broken on each', re.M)


def simple(name):
    return name.rsplit('.', 1)[-1]


def load_inventory(path):
    """The discovered tests by class (simple name -> testcase names), and the problems (refused tests, a bad file)."""
    path = Path(path)
    if not path.is_file():
        return {}, [f'no test inventory {path} (:julc-state-processor:testInventory)']
    try:
        d = json.loads(path.read_text())
    except ValueError as e:
        return {}, [f'the test inventory {path} is not JSON: {e}']
    tests, problems = {}, []
    for t in d.get('tests', []):
        if not t.get('class', '').startswith(PACKAGE + '.') or '.' in t['class'][len(PACKAGE) + 1:]:
            problems.append(f'the inventory has a test outside {PACKAGE}: {t.get("class")}')
            continue
        tests.setdefault(simple(t['class']), []).append(t['name'])
    for r in d.get('refused', []):
        problems.append(f'a test the check cannot match to one testcase (dynamic, parameterized or nested): {r}')
    if not tests:
        problems.append(f'the test inventory {path} has no test')
    for c, names in tests.items():
        for n in sorted({n for n in names if names.count(n) > 1}):
            problems.append(f'{c}: the inventory has two tests reported as {n}')
    return tests, problems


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


def reports(directory):
    """The class reports under directory (any depth): simple name -> list of roots (more than one is a problem)."""
    out = {}
    for f in sorted(Path(directory).rglob(f'TEST-{PACKAGE}.*.xml')):
        r = ET.parse(f).getroot()
        out.setdefault(simple(r.get('name')), []).append(r)
    return out


def check_class(c, want, rs):
    """Class c's reports rs (a list) against its discovered testcase names want. Returns (problems, line)."""
    if not rs:
        return [f'{c}: no report'], None
    if len(rs) > 1:
        return [f'{c}: {len(rs)} reports'], None
    r = rs[0]
    cases = list(r.iter('testcase'))
    got = [tc.get('name') for tc in cases]
    problems = []
    missing = sorted(set(want) - set(got))
    extra = sorted(set(got) - set(want))
    repeated = sorted({g for g in got if got.count(g) > 1})
    skipped = sorted(tc.get('name') for tc in cases if tc.find('skipped') is not None)
    failed = sorted(tc.get('name') for tc in cases if tc.find('failure') is not None or tc.find('error') is not None)
    if any(tc.get('classname') not in (None, f'{PACKAGE}.{c}') for tc in cases):
        problems.append(f'{c}: a testcase of another class')
    # #244 r13 C178: no skip but the reporting-only size report, by exact name.
    refused_skips = [n for n in skipped if (c, n) not in SKIP_ALLOWED]
    if refused_skips or int(r.get('skipped', 0)) > len(skipped):
        problems.append(f'{c}: skipped {refused_skips or r.get("skipped")}')
    if int(r.get('failures', 0)) + int(r.get('errors', 0)) or failed:
        problems.append(f'{c}: failed {failed or (r.get("failures"), r.get("errors"))}')
    if missing:
        problems.append(f'{c}: discovered tests with no testcase in the report: {missing}')
    if extra:
        problems.append(f'{c}: testcases no discovered test has: {extra}')
    if repeated:
        problems.append(f'{c}: testcases repeated: {repeated}')
    return problems, f'{c}: {len(want)} tests discovered, {len(got)} testcases, {len(skipped)} skipped, {len(failed)} failed'


def closed(rs):
    """The validators a closing report closed, its closing lines, and how many kind points its C100 check took."""
    r = rs[0] if rs else None
    out = r.find('system-out') if r is not None else None
    text = (out.text if out is not None else '') or ''
    kinds = KINDS.findall(text)
    return CLOSED.findall(text), [l for l in text.splitlines() if l.startswith('D10 closing')], int(kinds[0]) if kinds else 0


def kinds_problem(vs, kinds):
    """#244 r8 C100's check on the real kind points: it ran wherever a validator closed."""
    return [] if not vs or kinds > 0 else ['the closing step closed validators but checked no kind point']


def assigned(root, shard, inventory):
    """The classes a shard runs (the closing step runs in every shard), or None for an unknown shard."""
    named = shards(root)
    if shard == REST:
        taken = {c for cs in named.values() for c in cs}
        return [c for c in sorted(inventory) if c not in taken]
    if shard not in named:
        return None
    return [c for c in named[shard] if c != CLOSING] + [CLOSING]


def inventory_in(directory):
    """A shard artifact's inventory (any depth): exactly one (C180), else (None, the problem)."""
    found = sorted(Path(directory).rglob('inventory.json'))
    if len(found) != 1:
        return None, f'{len(found)} inventories in {directory}: exactly one'
    return found[0], None


def need_problems(inventory):
    """#244 r13 C176: every required class has discovered tests, whatever the shard file assigns."""
    return [f'{c}: no test in the inventory (a required class)' for c in NEED if c not in inventory]


def check_shard(root, shard, directory, inventory_path=None, inventory=None):
    """One shard's report directory: every class it runs, in full; no class of another shard. Returns (problems, lines,
    the validators its closing step closed). With inventory (the union's), its file is not read again."""
    problems = []
    if inventory is None:
        if inventory_path is None:
            inventory_path, missing = inventory_in(directory)
            if missing:
                return [f'shard {shard}: {missing}'], [], []
        inventory, problems = load_inventory(inventory_path)
        problems = [f'shard {shard}: {p}' for p in problems]
    problems += [f'shard {shard}: {p}' for p in need_problems(inventory)]
    mine = assigned(root, shard, inventory)
    if mine is None:
        return problems + [f'no shard {shard} in {SHARDS}'], [], []
    reps = reports(directory)
    lines = []
    for c in mine:
        if c not in inventory:
            problems.append(f'shard {shard}: {c} has no test in the inventory')
            continue
        p, line = check_class(c, inventory[c], reps.get(c, []))
        problems += [f'shard {shard}: {x}' for x in p]
        if line:
            lines.append(f'shard {shard}: {line}')
    for c in sorted(reps):
        if c not in mine:
            problems.append(f'shard {shard}: {c} ran here, but {SHARDS} gives it to another shard')
    vs, closing, kinds = closed(reps.get(CLOSING))
    problems += [f'shard {shard}: {p}' for p in kinds_problem(vs, kinds)]
    lines += [f'shard {shard}: {l}' for l in closing]
    return problems, lines, vs


def check_union(root, dirs, reference):
    """Every shard's artifact directory (dirs: shard name -> directory), against the reference inventory discovered on the
    checked-out commit (C177: the shards' inventories must equal it, else a stale or edited inventory, the same in every
    shard, would pass a partial run)."""
    problems, lines = [], []
    named = shards(root)
    expected = list(named) + [REST]
    if sorted(dirs) != sorted(expected):
        problems.append(f'shards reported {sorted(dirs)}, but {SHARDS} names {sorted(expected)}')
    inventory, inv_problems = load_inventory(reference)
    problems += [f'the reference inventory: {p}' for p in inv_problems]
    want = json.loads(Path(reference).read_text()) if not inv_problems else None
    for s, d in sorted(dirs.items()):
        path, missing = inventory_in(d)
        if missing:
            problems.append(f'shard {s}: {missing}')
            continue
        try:
            got = json.loads(path.read_text())
        except ValueError:
            got = None
        if want is not None and got != want:
            problems.append(f'shard {s}: its inventory is not the reference inventory discovered on this commit')
    problems += need_problems(inventory)
    listed = [c for cs in named.values() for c in cs]
    for s, cs in named.items():
        for c in cs:
            if c == CLOSING:
                problems.append(f'{SHARDS}: {CLOSING} runs in every shard; it is not listed')
            elif c not in inventory:
                problems.append(f'{SHARDS}: shard {s} names {c}, which has no discovered test')
    for c in sorted({c for c in listed if listed.count(c) > 1}):
        problems.append(f'{SHARDS}: {c} is in more than one shard')
    closings, ran = {}, {}
    for s, d in dirs.items():
        p, l, vs = check_shard(root, s, d, inventory=inventory)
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
    for c in sorted(inventory):
        ss = ran.get(c, [])
        if c == CLOSING:
            if sorted(ss) != sorted(dirs):
                problems.append(f'{CLOSING} ran in {sorted(ss)}, not in every shard')
        elif len(ss) != 1:
            problems.append(f'{c} ran in {len(ss)} shards {sorted(ss)}: each test class runs in exactly one')
    for c in sorted(set(ran) - set(inventory)):
        problems.append(f'{c} ran in {sorted(ran[c])}, but has no discovered test')
    return problems, lines


def check(root='.', directory=None, inventory_path=None):
    """The whole suite in one report directory."""
    root = Path(root)
    inventory, problems = load_inventory(inventory_path or root / INVENTORY)
    reps = reports(directory or root / RESULTS)
    lines = []
    for c in sorted(set(inventory) | set(reps)):
        if c not in inventory:
            problems.append(f'{c} ran, but has no discovered test')
            continue
        p, line = check_class(c, inventory[c], reps.get(c, []))
        problems += p
        if line and (c in NEED or any(c in cs for cs in shards(root).values())):
            lines.append(line)
    problems += need_problems(inventory)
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
    a.add_argument('--reference')
    a.add_argument('legacy_root', nargs='?')
    args = a.parse_args(argv)
    root = args.legacy_root or args.root
    if args.union:
        if not args.reference:
            a.error('--union needs --reference (the inventory discovered on the checked-out commit)')
        problems, lines = check_union(root, dict(x.split('=', 1) for x in args.union), args.reference)
    elif args.shard:
        problems, lines, _ = check_shard(root, args.shard, Path(root) / RESULTS, Path(root) / INVENTORY)
    else:
        problems, lines = check(root)
    for l in lines:
        print(l)
    for p in problems:
        print(f'::error::{p}')
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
