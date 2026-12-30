#!/usr/bin/env python3
"""check-processor-aiken.py's own tests (#244 r10 C170, r12 C171/C172, r13 C176-C178/C180): a synthetic JUnit inventory and
reports, no Gradle.

The inventory's own regressions (qualified, inherited, factory, parameterized and nested tests, from JUnit's discovery)
are julc-state-processor's TestInventoryTest.

    python3 -m unittest discover -s scripts/test -p '*_test.py'
"""
import importlib.util
import json
import re
import tempfile
import unittest
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent.parent
spec = importlib.util.spec_from_file_location('check_processor_aiken', ROOT / '.github/ci/check-processor-aiken.py')
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

P = check.PACKAGE
RECORDER = 'AikenStrictFirstReadsTest'
OTHER = 'AikenOtherTest'
SIZES = 'AikenCorpusSizeReport'
SHARDS = {'mut-a': ['AikenGuildEvaluationTest', 'AikenKeysEvaluationTest', RECORDER],
          'mut-b': ['AikenKeyedEvaluationTest', 'AikenDeskEvaluationTest']}
CLOSED_IN = {'mut-a': ['Guild', 'Keys'], 'mut-b': ['Registry', 'Desk']}
CLASSES = check.NEED + [RECORDER, OTHER, SIZES]


def methods(c):
    if c == check.CLOSING:
        return ['everyRecordedVector_isConsumedByAMutationRun', 'aBrokenVerdict_beside_aKill_isRecorded']
    if c == RECORDER:
        return ['aSharedRead_readsTheFirstOutputFirst', 'heirReads', 'registryReads']
    if c == SIZES:
        return ['sizes', 'other']
    return [f'{c[5:9].lower()}_case{i}' for i in range(3)]


def inventory(classes=CLASSES, extra=(), refused=(), drop=()):
    """drop: (class, method) pairs left out (a stale or edited inventory)."""
    tests = [{'class': f'{P}.{c}', 'method': m, 'name': m + '()', 'uniqueId': f'[engine:junit-jupiter]/[class:{P}.{c}]/[method:{m}()]'}
             for c in classes for m in methods(c) if (c, m) not in drop] + list(extra)
    return json.dumps({'tests': tests, 'refused': list(refused)})


def closing_for(validators, kinds=True):
    return ''.join(f'D10 closing: t.aiken.{v}Validator: 10 vectors recorded, all consumed; 5 mutation points, all in scope, '
                   f'each run alone on every vector (0 s)\n' for v in validators) \
        + (f'D10 closing: {3 * len(validators)} kind points, the reverse verdict broken on each\n' if validators and kinds else '')


def report(c, cases, out=''):
    """cases: (name, status) with status '', 'skipped', 'failure' or 'error'."""
    xml = ''.join(f'<testcase name="{escape(n)}" classname="{P}.{c}">' + (f'<{s}/>' if s else '') + '</testcase>' for n, s in cases)
    count = lambda k: sum(1 for _, s in cases if s == k)
    return (f'<testsuite name="{P}.{c}" tests="{len(cases)}" skipped="{count("skipped")}" failures="{count("failure")}" '
            f'errors="{count("error")}">{xml}<system-out>{escape(out)}</system-out></testsuite>')


def full(c):
    return [(m + '()', '') for m in methods(c)]


def write(d, c, cases, out=''):
    d.mkdir(parents=True, exist_ok=True)
    (d / f'TEST-{P}.{c}.xml').write_text(report(c, cases, out))


class UnshardedCheckTest(unittest.TestCase):
    """The whole suite in one report directory."""

    def run_with(self, reports=None, closing=None, inv=None):
        with tempfile.TemporaryDirectory() as root:
            r = Path(root) / check.RESULTS
            (Path(root) / check.INVENTORY).parent.mkdir(parents=True)
            (Path(root) / check.INVENTORY).write_text(inv if inv is not None else inventory())
            (Path(root) / check.SHARDS).parent.mkdir(parents=True)
            (Path(root) / check.SHARDS).write_text(''.join(f'{k}: {" ".join(v)}\n' for k, v in SHARDS.items()))
            for c in CLASSES:
                cases = (reports or {}).get(c, full(c))
                if cases is not None:
                    write(r, c, cases, (closing if closing is not None else closing_for(check.VALIDATORS)) if c == check.CLOSING else '')
            return check.check(root)[0]

    def test_aCompleteRun_passes(self):
        self.assertEqual([], self.run_with())

    def test_aPartialReport_withNoSkip_fails(self):
        p = self.run_with(reports={'AikenBatchEvaluationTest': [('batc_case0()', '')]})
        self.assertEqual(["AikenBatchEvaluationTest: discovered tests with no testcase in the report: ['batc_case1()', 'batc_case2()']"], p)

    def test_theClosingClass_cutToItsMainTest_fails_despiteEveryMarker(self):
        p = self.run_with(reports={check.CLOSING: [('everyRecordedVector_isConsumedByAMutationRun()', '')]})
        self.assertEqual([f"{check.CLOSING}: discovered tests with no testcase in the report: ['aBrokenVerdict_beside_aKill_isRecorded()']"], p)

    def test_aQualifiedOrInheritedTest_theSourceReaderMissed_isRequired(self):
        # Codex r10 C171: a test JUnit discovers (here a qualified @Test, or an interface default) is required whatever
        # its declaration looks like: the inventory is the discovery's, not a reading of the source.
        extra = [{'class': f'{P}.AikenBatchEvaluationTest', 'method': 'inheritedDefault', 'name': 'inheritedDefault()', 'uniqueId': 'u'}]
        p = self.run_with(inv=inventory(extra=extra))
        self.assertEqual(["AikenBatchEvaluationTest: discovered tests with no testcase in the report: ['inheritedDefault()']"], p)

    def test_aDynamicParameterizedOrNestedTest_failsClosed(self):
        p = self.run_with(inv=inventory(refused=[f'[engine:junit-jupiter]/[class:{P}.AikenBatchEvaluationTest]/[test-factory:f()] (test-factory)']))
        self.assertEqual(1, len(p), p)
        self.assertIn('cannot match to one testcase', p[0])

    def test_aMissingOrBrokenInventory_fails(self):
        self.assertTrue(self.run_with(inv='{')[0].startswith('the test inventory'))
        self.assertTrue(any('has no test' in x for x in self.run_with(inv='{"tests": [], "refused": []}')))

    def test_aMissingMethod_fails(self):
        p = self.run_with(reports={'AikenDeskEvaluationTest': [('desk_case0()', ''), ('desk_case2()', '')]})
        self.assertEqual(["AikenDeskEvaluationTest: discovered tests with no testcase in the report: ['desk_case1()']"], p)

    def test_aRenamedMethod_fails(self):
        p = self.run_with(reports={'AikenKeysEvaluationTest': [('keys_case0()', ''), ('keys_case1()', ''), ('keys_renamed()', '')]})
        self.assertEqual(["AikenKeysEvaluationTest: discovered tests with no testcase in the report: ['keys_case2()']",
                          "AikenKeysEvaluationTest: testcases no discovered test has: ['keys_renamed()']"], p)

    def test_aClassLevelFailure_fails(self):
        p = self.run_with(reports={'AikenOwnedEvaluationTest': full('AikenOwnedEvaluationTest') + [('initializationError', 'error')]})
        self.assertTrue(any("testcases no discovered test has: ['initializationError']" in x for x in p), p)
        self.assertTrue(any('AikenOwnedEvaluationTest: failed' in x for x in p), p)

    def test_aSkip_failsEveryClass_butTheSizeReportsOneTest(self):
        # Codex r11 C178: a skip fails any discovered test, listed or not; only AikenCorpusSizeReport.sizes() may skip.
        names = methods('AikenGuildEvaluationTest')
        p = self.run_with(reports={'AikenGuildEvaluationTest': [(names[0] + '()', 'skipped')] + [(n + '()', '') for n in names[1:]]})
        self.assertEqual(["AikenGuildEvaluationTest: skipped ['guil_case0()']"], p)
        rec = methods(RECORDER)
        p = self.run_with(reports={RECORDER: [(rec[0] + '()', 'skipped')] + [(n + '()', '') for n in rec[1:]]})
        self.assertEqual([f"{RECORDER}: skipped ['aSharedRead_readsTheFirstOutputFirst()']"], p)
        other = methods(OTHER)
        p = self.run_with(reports={OTHER: [(n + '()', 'skipped') for n in other]})
        self.assertEqual([f"{OTHER}: skipped {[n + '()' for n in other]}"], p)
        p = self.run_with(reports={OTHER: [(other[0] + '()', 'failure')] + [(n + '()', '') for n in other[1:]]})
        self.assertEqual([f"{OTHER}: failed ['{other[0]}()']"], p)
        self.assertEqual([], self.run_with(reports={SIZES: [('sizes()', 'skipped'), ('other()', '')]}))
        p = self.run_with(reports={SIZES: [('sizes()', ''), ('other()', 'skipped')]})
        self.assertEqual([f"{SIZES}: skipped ['other()']"], p)

    def test_aPartialRecorder_fails(self):
        # Codex r10 C172: a recorder cut to one method (its Heir and Registry reads gone) fails.
        p = self.run_with(reports={RECORDER: [('aSharedRead_readsTheFirstOutputFirst()', '')]})
        self.assertEqual([f"{RECORDER}: discovered tests with no testcase in the report: ['heirReads()', 'registryReads()']"], p)

    def test_aClassMissingFromTheReports_fails(self):
        p = self.run_with(reports={OTHER: None})
        self.assertEqual([f'{OTHER}: no report'], p)

    def test_aRepeatedTestcase_fails(self):
        p = self.run_with(reports={'AikenPurposesEvaluationTest': full('AikenPurposesEvaluationTest') + [('purp_case0()', '')]})
        self.assertEqual(["AikenPurposesEvaluationTest: testcases repeated: ['purp_case0()']"], p)

    def test_aValidatorTheClosingStepDidNotClose_fails(self):
        p = self.run_with(closing=closing_for(check.VALIDATORS).replace('t.aiken.PoolValidator', 't.aiken.PoolX'))
        self.assertEqual(['the closing step did not close Pool'], p)

    def test_aRequiredClass_absentFromTheInventoryAndReports_fails(self):
        # Codex r11 C176: AikenBuildModesParityTest gone from discovery (say, made abstract) and from the reports.
        classes = [c for c in CLASSES if c != 'AikenBuildModesParityTest']
        p = self.run_with(reports={'AikenBuildModesParityTest': None}, inv=inventory(classes))
        self.assertEqual(['AikenBuildModesParityTest: no test in the inventory (a required class)'], p)

    def test_theKindCheck_isNeeded(self):
        p = self.run_with(closing=closing_for(check.VALIDATORS, kinds=False))
        self.assertEqual(['the closing step closed validators but checked no kind point'], p)


class ShardedCheckTest(unittest.TestCase):
    """The union of the CI shards (#244 r10, r12 C172): each class in its shard, the closing step in all of them."""

    def default_ran(self):
        taken = {c for v in SHARDS.values() for c in v}
        ran = {k: v + [check.CLOSING] for k, v in SHARDS.items()}
        ran[check.REST] = [c for c in CLASSES if c not in taken]
        return ran

    def run_with(self, shards=None, ran=None, closed_in=None, drop=(), extra_dirs=(), keep=None, no_kinds=(), inv=None, invs=None,
                 reference=None, skip=(), inventories=1):
        """reference: the inventory discovered on the commit (default: the full one); skip: classes reported skipped;
        inventories: how many inventory files each artifact holds."""
        shards = SHARDS if shards is None else shards
        closed_in = dict(CLOSED_IN, **{check.REST: [v for v in check.VALIDATORS if v not in sum(CLOSED_IN.values(), [])]}) \
            if closed_in is None else closed_in
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / check.SHARDS).parent.mkdir(parents=True)
            (Path(root) / check.SHARDS).write_text('# shards\n' + ''.join(f'{k}: {" ".join(v)}\n' for k, v in shards.items()))
            dirs = {}
            for shard, classes in (ran or self.default_ran()).items():
                if shard in drop:
                    continue
                d = Path(root) / 'results' / shard
                for c in classes:
                    cases = [(n + '()', 'skipped' if c in skip else '') for n in (keep or {}).get(c, methods(c))]
                    write(d / 'test-results' / 'test', c, cases,
                          closing_for(closed_in.get(shard, []), shard not in no_kinds) if c == check.CLOSING else '')
                for i in range(inventories):
                    (d / f'test-inventory{i or ""}').mkdir(parents=True, exist_ok=True)
                    (d / f'test-inventory{i or ""}' / 'inventory.json').write_text(
                        (invs or {}).get(shard, inv if inv is not None else inventory()))
                dirs[shard] = str(d)
            for name in extra_dirs:
                d = Path(root) / 'results' / name
                (d / 'test-inventory').mkdir(parents=True)
                (d / 'test-inventory' / 'inventory.json').write_text(inventory())
                dirs[name] = str(d)
            ref = Path(root) / 'reference.json'
            ref.write_text(reference if reference is not None else inventory())
            return check.check_union(root, dirs, ref)[0]

    def test_aCompleteUnion_passes(self):
        self.assertEqual([], self.run_with())

    def test_eachShard_passesAlone(self):
        with tempfile.TemporaryDirectory() as root:
            (Path(root) / check.SHARDS).parent.mkdir(parents=True)
            (Path(root) / check.SHARDS).write_text(''.join(f'{k}: {" ".join(v)}\n' for k, v in SHARDS.items()))
            for shard, classes in self.default_ran().items():
                d = Path(root) / shard
                for c in classes:
                    write(d, c, full(c), closing_for(CLOSED_IN.get(shard, [])) if c == check.CLOSING else '')
                (Path(root) / f'{shard}.json').write_text(inventory())
                self.assertEqual([], check.check_shard(root, shard, d, Path(root) / f'{shard}.json')[0], shard)

    def test_aRequiredClassInTwoShards_fails(self):
        ran = self.default_ran()
        ran['mut-a'] = ran['mut-a'] + ['AikenDeskEvaluationTest']
        p = self.run_with(ran=ran)
        self.assertIn(f'shard mut-a: AikenDeskEvaluationTest ran here, but {check.SHARDS} gives it to another shard', p)
        self.assertIn("AikenDeskEvaluationTest ran in 2 shards ['mut-a', 'mut-b']: each test class runs in exactly one", p)

    def test_aMisplacedRecorder_fails(self):
        # Codex r10 C172: the recorder's report moved to rest (and cut to one method) fails in both shards.
        ran = self.default_ran()
        ran['mut-a'] = [c for c in ran['mut-a'] if c != RECORDER]
        ran[check.REST] = ran[check.REST] + [RECORDER]
        p = self.run_with(ran=ran, keep={RECORDER: ['aSharedRead_readsTheFirstOutputFirst']})
        self.assertIn(f'shard mut-a: {RECORDER}: no report', p)
        self.assertIn(f'shard rest: {RECORDER} ran here, but {check.SHARDS} gives it to another shard', p)

    def test_aPartialRecorderInItsShard_fails(self):
        p = self.run_with(keep={RECORDER: ['aSharedRead_readsTheFirstOutputFirst']})
        self.assertEqual([f"shard mut-a: {RECORDER}: discovered tests with no testcase in the report: ['heirReads()', 'registryReads()']"], p)

    def test_anUnlistedClassOutsideRest_fails(self):
        ran = self.default_ran()
        ran[check.REST] = [c for c in ran[check.REST] if c != OTHER]
        ran['mut-b'] = ran['mut-b'] + [OTHER]
        p = self.run_with(ran=ran)
        self.assertIn(f'shard mut-b: {OTHER} ran here, but {check.SHARDS} gives it to another shard', p)
        self.assertIn(f'shard rest: {OTHER}: no report', p)

    def test_aClassInNoShard_fails(self):
        ran = self.default_ran()
        ran[check.REST] = [c for c in ran[check.REST] if c != OTHER]
        p = self.run_with(ran=ran)
        self.assertEqual([f'shard rest: {OTHER}: no report', f"{OTHER} ran in 0 shards []: each test class runs in exactly one"], p)

    def test_aShardMissingOrUnknown_fails(self):
        p = self.run_with(drop=('mut-b',))
        self.assertTrue(any(x.startswith("shards reported ['mut-a', 'rest']") for x in p), p)
        p = self.run_with(extra_dirs=('mut-c',))
        self.assertTrue(any('no shard mut-c' in x for x in p), p)

    def test_unanimouslyStaleInventories_withMatchingPartialReports_fail(self):
        # Codex r11 C177: the three inventories edited alike (a test left out) with the reports cut to match: each shard
        # agrees with the others, but not with the inventory discovered on the commit.
        cut = {('AikenGuildEvaluationTest', 'guil_case2'), (RECORDER, 'heirReads'), (RECORDER, 'registryReads')}
        stale = inventory(drop=cut)
        p = self.run_with(inv=stale, keep={'AikenGuildEvaluationTest': ['guil_case0', 'guil_case1'],
                                           RECORDER: ['aSharedRead_readsTheFirstOutputFirst']})
        self.assertIn('shard mut-a: its inventory is not the reference inventory discovered on this commit', p)
        self.assertIn(f"shard mut-a: {RECORDER}: discovered tests with no testcase in the report: ['heirReads()', 'registryReads()']", p)
        self.assertIn("shard mut-a: AikenGuildEvaluationTest: discovered tests with no testcase in the report: ['guil_case2()']", p)
        self.assertEqual(3, sum('not the reference inventory' in x for x in p), p)

    def test_aRequiredClass_absentEverywhere_fails(self):
        # Codex r11 C176: AikenBuildModesParityTest gone from every inventory (the reference too) and from rest's reports.
        classes = [c for c in CLASSES if c != 'AikenBuildModesParityTest']
        ran = self.default_ran()
        ran[check.REST] = [c for c in ran[check.REST] if c != 'AikenBuildModesParityTest']
        p = self.run_with(ran=ran, inv=inventory(classes), reference=inventory(classes))
        self.assertIn('AikenBuildModesParityTest: no test in the inventory (a required class)', p)
        self.assertIn('shard rest: AikenBuildModesParityTest: no test in the inventory (a required class)', p)

    def test_unlistedRestClasses_allSkipped_fail(self):
        # Codex r11 C178: every test of the unlisted rest classes skipped.
        p = self.run_with(skip={OTHER, SIZES})
        self.assertIn(f"shard rest: {OTHER}: skipped {[n + '()' for n in methods(OTHER)]}", p)
        self.assertIn(f"shard rest: {SIZES}: skipped ['other()']", p)

    def test_anArtifactWithNoInventoryOrTwo_fails(self):
        # C180: exactly one inventory per artifact, no fallback to the checkout's.
        p = self.run_with(inventories=0)
        self.assertIn(f'shard mut-a: 0 inventories in', ' '.join(p))
        p = self.run_with(inventories=2)
        self.assertIn(f'shard rest: 2 inventories in', ' '.join(p))

    def test_differentInventories_fail(self):
        p = self.run_with(invs={'mut-a': inventory(extra=[{'class': f'{P}.{OTHER}', 'method': 'x', 'name': 'x()', 'uniqueId': 'x'}])})
        self.assertEqual(['shard mut-a: its inventory is not the reference inventory discovered on this commit'], p)

    def test_theClosingStep_missingFromAShard_fails(self):
        ran = self.default_ran()
        ran['mut-a'] = SHARDS['mut-a']
        p = self.run_with(ran=ran)
        self.assertIn(f'shard mut-a: {check.CLOSING}: no report', p)

    def test_aValidatorClosedTwiceOrNever_fails(self):
        rest = [v for v in check.VALIDATORS if v not in sum(CLOSED_IN.values(), [])]
        p = self.run_with(closed_in={'mut-a': ['Guild', 'Keys', 'Desk'], 'mut-b': ['Registry', 'Desk'], check.REST: rest})
        self.assertEqual(["the closing step closed Desk in more than one shard: ['mut-a', 'mut-b']"], p)
        p = self.run_with(closed_in={'mut-a': ['Guild'], 'mut-b': ['Registry', 'Desk'], check.REST: rest})
        self.assertEqual(['the closing step closed Keys in no shard'], p)

    def test_aPartialReportInAShard_fails(self):
        p = self.run_with(keep={'AikenKeysEvaluationTest': ['keys_case0']})
        self.assertEqual(["shard mut-a: AikenKeysEvaluationTest: discovered tests with no testcase in the report: ['keys_case1()', 'keys_case2()']"], p)

    def test_aShardClosingValidators_withoutItsKindCheck_fails(self):
        self.assertEqual(['shard mut-a: the closing step closed validators but checked no kind point'], self.run_with(no_kinds=('mut-a',)))

    def test_theShardFile_isChecked(self):
        p = self.run_with(shards=dict(SHARDS, **{'mut-c': ['AikenGuildEvaluationTest', 'AikenNoSuchTest', check.CLOSING]}),
                          extra_dirs=('mut-c',))
        self.assertTrue(any('shard mut-c names AikenNoSuchTest, which has no discovered test' in x for x in p), p)
        self.assertTrue(any('AikenGuildEvaluationTest is in more than one shard' in x for x in p), p)
        self.assertTrue(any('AikenMutationClosingTest runs in every shard; it is not listed' in x for x in p), p)

    def test_theRealShardFile_namesRealClasses_once(self):
        named = check.shards(ROOT)
        listed = [c for v in named.values() for c in v]
        self.assertEqual(len(listed), len(set(listed)))
        self.assertNotIn(check.CLOSING, listed)
        self.assertNotIn(check.REST, named)
        for c in listed:
            self.assertTrue((ROOT / check.SOURCES / f'{c}.java').is_file(), c)

    def test_theWorkflowMatrix_isTheShardFile(self):
        m = re.search(r'^\s+shard: \[([^\]]*)\]', (ROOT / '.github/workflows/build.yml').read_text(), re.M)
        self.assertIsNotNone(m)
        self.assertEqual(sorted(list(check.shards(ROOT)) + [check.REST]), sorted(x.strip() for x in m.group(1).split(',')))


if __name__ == '__main__':
    unittest.main()
