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
                  f'each run alone on every vector (0 s)\n' for v in check.VALIDATORS)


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


if __name__ == '__main__':
    unittest.main()
