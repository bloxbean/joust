#!/usr/bin/env python3
"""check-processor-aiken.py's own tests (#244 r10 C170): synthetic sources and JUnit reports, with no Gradle.

    python3 -m unittest discover -s scripts/test -p '*_test.py'
"""
import importlib.util
import tempfile
import unittest
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent.parent
spec = importlib.util.spec_from_file_location('check_processor_aiken', ROOT / '.github/ci/check-processor-aiken.py')
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

CLOSING = ''.join(f'D10 closing: t.aiken.{v}Validator: 10 vectors recorded, all consumed; 5 mutation points, all in scope, '
                  f'each run alone on every vector (0 s)\n' for v in check.VALIDATORS) \
    + 'D10 closing: 68 kind points, the reverse verdict broken on each\n'


def methods(c):
    return ['everyRecordedVector_isConsumedByAMutationRun', 'aBrokenVerdict_beside_aKill_isRecorded'] \
        if c == 'AikenMutationClosingTest' else [f'{c[5:9].lower()}_case{i}' for i in range(3)]


def source(c, names, extra=''):
    body = ''.join(f'    @Test\n    @Order({i})\n    void {n}() {{\n    }}\n\n' for i, n in enumerate(names))
    return f'package {check.PACKAGE};\n\n/** A comment naming @Test. */\nclass {c} {{\n{extra}{body}    // @Test in a comment\n}}\n'


def report(c, cases, out=''):
    """cases: (name, status) with status '', 'skipped', 'failure' or 'error'."""
    xml = ''.join(f'<testcase name="{escape(n)}" classname="{check.PACKAGE}.{c}">' + (f'<{s}/>' if s else '') + '</testcase>'
                  for n, s in cases)
    skipped = sum(1 for _, s in cases if s == 'skipped')
    failures = sum(1 for _, s in cases if s == 'failure')
    errors = sum(1 for _, s in cases if s == 'error')
    return (f'<testsuite name="{check.PACKAGE}.{c}" tests="{len(cases)}" skipped="{skipped}" failures="{failures}" errors="{errors}">'
            f'{xml}<system-out>{escape(out)}</system-out></testsuite>')


class ProcessorAikenCheckTest(unittest.TestCase):
    def run_with(self, sources=None, reports=None, closing=CLOSING):
        """sources / reports: per class, a replacement (None drops it); the rest are complete."""
        with tempfile.TemporaryDirectory() as root:
            s = Path(root) / check.SOURCES
            r = Path(root) / check.RESULTS
            s.mkdir(parents=True)
            r.mkdir(parents=True)
            for c in check.NEED:
                src = (sources or {}).get(c, source(c, methods(c)))
                if src is not None:
                    (s / f'{c}.java').write_text(src)
                cases = (reports or {}).get(c, [(n + '()', '') for n in methods(c)])
                if cases is not None:
                    (r / f'TEST-{check.PACKAGE}.{c}.xml').write_text(
                        report(c, cases, closing if c == 'AikenMutationClosingTest' else ''))
            return check.check(root)[0]

    def test_aCompleteRun_passes(self):
        self.assertEqual([], self.run_with())

    def test_aPartialReport_withNoSkip_fails(self):
        # Codex r9 C170: AikenBatchEvaluationTest cut to one testcase, nothing reported skipped.
        p = self.run_with(reports={'AikenBatchEvaluationTest': [('batc_case0()', '')]})
        self.assertTrue(any('AikenBatchEvaluationTest: test methods with no testcase' in x for x in p), p)

    def test_theClosingClass_cutToItsMainTest_fails_despiteEveryMarker(self):
        p = self.run_with(reports={'AikenMutationClosingTest': [('everyRecordedVector_isConsumedByAMutationRun()', '')]})
        self.assertTrue(any("AikenMutationClosingTest: test methods with no testcase in the report: ['aBrokenVerdict_beside_aKill_isRecorded()']"
                            in x for x in p), p)

    def test_aMissingMethod_fails(self):
        p = self.run_with(reports={'AikenDeskEvaluationTest': [('desk_case0()', ''), ('desk_case2()', '')]})
        self.assertEqual(["AikenDeskEvaluationTest: test methods with no testcase in the report: ['desk_case1()']"], p)

    def test_aRenamedMethod_fails(self):
        # The source renames a method the report still has under its old name (or the report has a name no method declares).
        p = self.run_with(sources={'AikenKeysEvaluationTest': source('AikenKeysEvaluationTest', ['keys_case0', 'keys_case1', 'keys_renamed'])})
        self.assertEqual(["AikenKeysEvaluationTest: test methods with no testcase in the report: ['keys_renamed()']",
                          "AikenKeysEvaluationTest: testcases no test method declares: ['keys_case2()']"], p)

    def test_aClassLevelFailure_fails(self):
        cases = [(n + '()', '') for n in methods('AikenOwnedEvaluationTest')] + [('initializationError', 'error')]
        p = self.run_with(reports={'AikenOwnedEvaluationTest': cases})
        self.assertTrue(any("testcases no test method declares: ['initializationError']" in x for x in p), p)
        self.assertTrue(any('AikenOwnedEvaluationTest: failed' in x for x in p), p)

    def test_aSkippedOrFailedTestcase_fails(self):
        names = methods('AikenGuildEvaluationTest')
        p = self.run_with(reports={'AikenGuildEvaluationTest': [(names[0] + '()', 'skipped')] + [(n + '()', '') for n in names[1:]]})
        self.assertEqual(["AikenGuildEvaluationTest: skipped ['guil_case0()']"], p)
        p = self.run_with(reports={'AikenGuildEvaluationTest': [(names[0] + '()', 'failure')] + [(n + '()', '') for n in names[1:]]})
        self.assertEqual(["AikenGuildEvaluationTest: failed ['guil_case0()']"], p)

    def test_aRepeatedTestcase_fails(self):
        names = methods('AikenPurposesEvaluationTest')
        p = self.run_with(reports={'AikenPurposesEvaluationTest': [(n + '()', '') for n in names] + [(names[0] + '()', '')]})
        self.assertEqual(["AikenPurposesEvaluationTest: testcases repeated: ['purp_case0()']"], p)

    def test_aMissingReportOrSource_fails(self):
        self.assertEqual(['AikenBuildModesParityTest: no report'], self.run_with(reports={'AikenBuildModesParityTest': None}))
        p = self.run_with(sources={'AikenBuildModesParityTest': None})
        self.assertTrue(p and p[0].startswith('AikenBuildModesParityTest: no source'), p)

    def test_aValidatorTheClosingStepDidNotClose_fails(self):
        p = self.run_with(closing=CLOSING.replace('t.aiken.PoolValidator', 't.aiken.PoolX'))
        self.assertEqual(['the closing step did not close Pool'], p)

    def test_whatTheReaderDoesNotModel_failsClosed(self):
        c = 'AikenMigrationEvaluationTest'
        for extra in ('    @ParameterizedTest\n    void p(int i) {\n    }\n', '    @TestFactory\n    Object f() {\n        return null;\n    }\n',
                      '    @Test\n    int notVoid() {\n        return 0;\n    }\n'):
            p = self.run_with(sources={c: source(c, methods(c), extra)})
            self.assertTrue(any(x.startswith(c + ': ') for x in p), (extra, p))
        p = self.run_with(sources={c: source(c, methods(c)).replace(f'class {c} {{', f'class {c} extends Base {{')})
        self.assertTrue(any('unsupported by the inventory reader' in x for x in p), p)

    def test_theRealSources_readCleanly(self):
        # The inventory comes from the sources at check time; each required class must stay readable by it.
        for c in check.NEED:
            names, problems = check.inventory((ROOT / check.SOURCES / f'{c}.java').read_text())
            self.assertEqual([], problems, c)
            self.assertTrue(names, c)



SHARDS = {'mut-a': ['AikenGuildEvaluationTest', 'AikenKeysEvaluationTest'],
          'mut-b': ['AikenKeyedEvaluationTest', 'AikenDeskEvaluationTest', 'AikenOtherTest']}
CLOSED_IN = {'mut-a': ['Guild', 'Keys'], 'mut-b': ['Registry', 'Desk']}


def closing_for(validators, kinds=True):
    return ''.join(f'D10 closing: t.aiken.{v}Validator: 10 vectors recorded, all consumed; 5 mutation points, all in scope, '
                   f'each run alone on every vector (0 s)\n' for v in validators) \
        + (f'D10 closing: {3 * len(validators)} kind points, the reverse verdict broken on each\n' if validators and kinds else '')


class ShardedCheckTest(unittest.TestCase):
    """The union of the CI shards (#244 r10): each class in exactly one shard, the closing step in all of them."""

    def run_with(self, shards=None, ran=None, closed_in=None, drop=(), extra_dirs=(), keep=None, no_kinds=()):
        shards = SHARDS if shards is None else shards
        closed_in = dict(CLOSED_IN, **{check.REST: [v for v in check.VALIDATORS if v not in sum(CLOSED_IN.values(), [])]}) \
            if closed_in is None else closed_in
        with tempfile.TemporaryDirectory() as root:
            s = Path(root) / check.SOURCES
            s.mkdir(parents=True)
            for c in check.NEED + ['AikenOtherTest', 'AikenRestTest']:
                (s / f'{c}.java').write_text(source(c, methods(c)))
            (s / 'AikenHelper.java').write_text('class AikenHelper {\n}\n')
            (Path(root) / check.SHARDS).parent.mkdir(parents=True)
            (Path(root) / check.SHARDS).write_text('# shards\n' + ''.join(f'{k}: {" ".join(v)}\n' for k, v in shards.items()))
            taken = {c for v in SHARDS.values() for c in v}
            default = {k: v + [check.CLOSING] for k, v in SHARDS.items()}
            default[check.REST] = [c for c in check.NEED + ['AikenOtherTest', 'AikenRestTest'] if c not in taken]
            dirs = {}
            for shard, classes in (ran or default).items():
                if shard in drop:
                    continue
                d = Path(root) / 'results' / shard
                d.mkdir(parents=True)
                for c in classes:
                    (d / f'TEST-{check.PACKAGE}.{c}.xml').write_text(
                        report(c, [(n + '()', '') for n in (keep or {}).get(c, methods(c))], closing_for(closed_in.get(shard, []), shard not in no_kinds) if c == check.CLOSING else ''))
                dirs[shard] = str(d)
            for name in extra_dirs:
                (Path(root) / 'results' / name).mkdir(parents=True)
                dirs[name] = str(Path(root) / 'results' / name)
            return check.check_union(root, dirs)[0]

    def test_aCompleteUnion_passes(self):
        self.assertEqual([], self.run_with())

    def test_aRequiredClassInTwoShards_fails(self):
        ran = {k: v + [check.CLOSING] for k, v in SHARDS.items()}
        ran['mut-a'] = ran['mut-a'] + ['AikenDeskEvaluationTest']
        ran[check.REST] = [c for c in check.NEED + ['AikenOtherTest', 'AikenRestTest'] if c not in {x for v in SHARDS.values() for x in v}]
        p = self.run_with(ran=ran)
        self.assertIn('shard mut-a: AikenDeskEvaluationTest ran here, but .github/ci/processor-aiken-shards.txt gives it to another shard', p)
        self.assertIn("AikenDeskEvaluationTest ran in 2 shards ['mut-a', 'mut-b']: each test class runs in exactly one", p)

    def test_aClassInNoShard_fails(self):
        ran = {k: v + [check.CLOSING] for k, v in SHARDS.items()}
        ran[check.REST] = [c for c in check.NEED if c not in {x for v in SHARDS.values() for x in v}]
        p = self.run_with(ran=ran)
        self.assertEqual(["AikenRestTest ran in 0 shards []: each test class runs in exactly one"], p)

    def test_aShardMissingOrUnknown_fails(self):
        p = self.run_with(drop=('mut-b',))
        self.assertTrue(any(x.startswith("shards reported ['mut-a', 'rest']") for x in p), p)
        p = self.run_with(extra_dirs=('mut-c',))
        self.assertTrue(any('no shard mut-c' in x for x in p), p)

    def test_theClosingStep_missingFromAShard_fails(self):
        ran = {k: v + [check.CLOSING] for k, v in SHARDS.items()}
        ran['mut-a'] = SHARDS['mut-a']
        ran[check.REST] = [c for c in check.NEED + ['AikenOtherTest', 'AikenRestTest'] if c not in {x for v in SHARDS.values() for x in v}]
        p = self.run_with(ran=ran)
        self.assertIn('shard mut-a: AikenMutationClosingTest: no report', p)

    def test_aValidatorClosedTwiceOrNever_fails(self):
        rest = [v for v in check.VALIDATORS if v not in sum(CLOSED_IN.values(), [])]
        p = self.run_with(closed_in={'mut-a': ['Guild', 'Keys', 'Desk'], 'mut-b': ['Registry', 'Desk'], check.REST: rest})
        self.assertEqual(["the closing step closed Desk in more than one shard: ['mut-a', 'mut-b']"], p)
        p = self.run_with(closed_in={'mut-a': ['Guild'], 'mut-b': ['Registry', 'Desk'], check.REST: rest})
        self.assertEqual(['the closing step closed Keys in no shard'], p)

    def test_aPartialReportInAShard_fails(self):
        p = self.run_with(keep={'AikenKeysEvaluationTest': ['keys_case0']})
        self.assertEqual(["shard mut-a: AikenKeysEvaluationTest: test methods with no testcase in the report: ['keys_case1()', 'keys_case2()']"], p)
        p = self.run_with(keep={check.CLOSING: ['everyRecordedVector_isConsumedByAMutationRun']})
        self.assertEqual(["shard mut-a: AikenMutationClosingTest: test methods with no testcase in the report: "
                          "['aBrokenVerdict_beside_aKill_isRecorded()']",
                          "shard mut-b: AikenMutationClosingTest: test methods with no testcase in the report: "
                          "['aBrokenVerdict_beside_aKill_isRecorded()']",
                          "shard rest: AikenMutationClosingTest: test methods with no testcase in the report: "
                          "['aBrokenVerdict_beside_aKill_isRecorded()']"], p)

    def test_aShardClosingValidators_withoutItsKindCheck_fails(self):
        self.assertEqual(['shard mut-a: the closing step closed validators but checked no kind point'], self.run_with(no_kinds=('mut-a',)))
        # The shard with no fixture (rest here closes nothing) needs none.
        self.assertEqual([], self.run_with(closed_in={'mut-a': ['Guild', 'Keys'], 'mut-b': ['Registry', 'Desk'] + [
            v for v in check.VALIDATORS if v not in ('Guild', 'Keys', 'Registry', 'Desk')], check.REST: []}))

    def test_theUnshardedCheck_needsTheKindCheck(self):
        self.assertEqual(['the closing step closed validators but checked no kind point'],
                         ProcessorAikenCheckTest().run_with(closing=CLOSING.replace('68 kind points', 'no kind points')))

    def test_theShardFile_isChecked(self):
        p = self.run_with(shards=dict(SHARDS, **{'mut-c': ['AikenGuildEvaluationTest', 'AikenNoSuchTest', check.CLOSING]}),
                          extra_dirs=('mut-c',))
        self.assertTrue(any('shard mut-c names AikenNoSuchTest, which is no test class of the module' in x for x in p), p)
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
        import re
        m = re.search(r'^\s+shard: \[([^\]]*)\]', (ROOT / '.github/workflows/build.yml').read_text(), re.M)
        self.assertIsNotNone(m)
        self.assertEqual(sorted(list(check.shards(ROOT)) + [check.REST]), sorted(x.strip() for x in m.group(1).split(',')))


if __name__ == '__main__':
    unittest.main()
