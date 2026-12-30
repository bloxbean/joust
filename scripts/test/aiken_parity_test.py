#!/usr/bin/env python3
"""check-aiken-parity.py's own tests (#234 review C18): the checks on small synthetic JUnit reports, with no Gradle.

    python3 -m unittest discover -s scripts/test -p '*_test.py'
"""
import importlib.util
import tempfile
import unittest
from pathlib import Path
from xml.sax.saxutils import escape

ROOT = Path(__file__).resolve().parent.parent.parent
spec = importlib.util.spec_from_file_location('check_aiken_parity', ROOT / '.github/ci/check-aiken-parity.py')
check = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check)

LEGS = '  total       4644, mismatches 0; 12 contexts out of ledger order were evaluated as given\n' \
       '  Counter2      120  (60 accepted, 60 refused, 60 trace classes compared)\n'
MUTANTS = '[aiken mutants] 300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile, 0 broken runs\n' \
          '[aiken mutants] baseline untranslated: 0 contexts skipped in the unmutated run (retarget refuses them)\n' \
          '[aiken mutants] untranslated: 0 contexts skipped in the baseline and mutant runs (retarget refuses them)\n' \
          '[aiken mutants] non-injective bases: 4 contexts skipped in the mutant runs (C338: no rule-8 base; never a broken run)\n' \
          '[aiken mutants] D10: 200 killed by a verdict, 60 by a trace class alone (I8), 4 by a support-library unit test alone (F21 boundary); 3 group mutants, 3 killed by a verdict\n'
# #253 r5 C198: a pinned list, and the two deferred survivor lines a summary with 2 deferred needs.
PINS = (('instance.f: a == b', 'reached only by M3 contracts'), ('instance.g: c', 'reached only by M3 stakeSelf contracts'),
        ('instance.h: d', 'r3'), ('instance.k: e', 'r4'))
DEFERRED = ''.join(f'[aiken mutants]   SURVIVED: {i} (deferred: pinned M3-only, {r})\n' for i, r in PINS[:2])
LISTS = ('inputs', 'reference inputs', 'outputs', 'signatories', 'mint', 'withdrawals', 'certificates', 'redeemers', 'votes',
         'proposal procedures', 'datums')


def raw(who):
    return (f'[aiken {who}] raw: 1100 edited contexts over 40 arms of 7 contracts; 0 accepted by the Aiken validator alone; 2 refused by it'
            ' alone in a D12 refuse-more class; 0 problems\n'
            + ''.join(f'[aiken {who}]   raw list {l}: 100 edits, 99 equal, 0 accepted by Aiken alone, 1 refused by Aiken alone\n' for l in LISTS)
            + f'[aiken {who}] raw coverage: 40 expected arms of 7 contracts (from their descriptions), 40 covered, 0 excluded, 0 missing\n'
            + ''.join(f'[aiken {who}]   raw arm kind {k} list {l}: 50 edits\n' for k in ('MINT', 'SPEND') for l in LISTS)
            + (NESTED if who == 'leg' else ''))


# #245 r2 C97: the leg's nested redeemer lists.
NESTED = ('[aiken leg]   raw list redeemer values: 40 edits, 40 equal, 0 accepted by Aiken alone, 0 refused by Aiken alone\n'
          '[aiken leg] raw nested: approvals 12 edits (3 malformed after the match), sends 20 (4), deposits out 6 (2), deposits in 9 (2)\n')


RULE9 = '[aiken parity] rule 9: 2 kept project(s) scanned\n[aiken parity] rule 9: 49 reader sites, 49 allow-list entries, 0 problems\n'
# #262 C313: a negative probe's lines, in the same suite, which the parser must never read.
PROBE = '[aiken parity probe] rule 9: 50 reader sites, 49 allow-list entries, 2 problems\n[aiken parity probe]   RULE 9: not on the allow-list: x\n'
UNTRANSLATED = '[aiken parity] untranslated: 0 contexts skipped (retarget refuses them)\n'
SKIP = ' Branches | BranchesTest#spend | spend Branches.take | not retargeted: malformed: a credential of another shape | run 7\n'
# The rule-9 summary is AikenReaderAllowListTest's (run_with's rule9), never read from AikenParityTest's output.
# #253 r7 C338 (b'): the contexts no rule-8 base, on their own line (none pinned in the default fixture).
NON_INJECTIVE = '[aiken parity] non-injective bases: 0 jointly accepted contexts no rule-8 base (C338: no edit, never evaluated, no coverage)\n'
LEGS = LEGS + raw('parity') + UNTRANSLATED + NON_INJECTIVE
SITES = '[aiken parity] I8 sites: 900 traced refusals tied to their one .jsc site through the message map; 0 keys repeat\n'


def suite(directory, name, tests=1, failures=0, skipped=0, out='', file=None, cases=None):
    if cases is None:
        # #253 r8 C348: the elements agree with the counters (skipped first, then the failed ones).
        cases = ''.join(f'<testcase name="t{i}">' + ('<skipped/>' if i < skipped else '<failure/>' if i < skipped + failures else '')
                        + '</testcase>' for i in range(tests))
    else:   # cases: name -> 'ran', 'skipped' or 'failed'
        tests, skipped = len(cases), sum(1 for v in cases.values() if v == 'skipped')
        failures = sum(1 for v in cases.values() if v == 'failed')
        cases = ''.join(f'<testcase name="{escape(n)}">' + ('<skipped/>' if v == 'skipped' else '<failure/>' if v == 'failed' else '')
                        + '</testcase>' for n, v in cases.items())
    (directory / (file or f'TEST-org.julclang.{name}.xml')).write_text(
        f'<testsuite name="org.julclang.{name}" tests="{tests}" skipped="{skipped}" failures="{failures}" errors="0">{cases}'
        f'<system-out>{escape(out)}</system-out></testsuite>')


class ParityTest(unittest.TestCase):
    # #245 r7 C232: the mutation test's own case, which must have run and passed in a run with mutants.
    MUTATION_CASES = {'everyAikenCheckIsKilledBySomeScenario()': 'ran', 'literalFalseProof_holdsOnCoinsAndDex_andOnNothingElse()': 'ran'}

    def run_with(self, overrides=None, traced=False, mutants=True, out=LEGS + MUTANTS + SITES, rule9=PROBE + RULE9 + PROBE, m2=False, m1=False,
                 ni_pins=''):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / 'examples/dsl-aiken/build/test-results/test'
            d.mkdir(parents=True)
            for name in check.NEED:
                kw = (overrides or {}).get(name, {} if name != 'AikenMutationTest' else {'cases': self.MUTATION_CASES})
                if kw is None:
                    continue
                text = out if name == 'AikenParityTest' else rule9 if name == 'AikenReaderAllowListTest' else ''
                suite(d, 'state.examples.dsl.' + name if name == 'AikenMutationTest' else name, out=text, **kw)
            pins = Path(root) / check.PINNED_M3
            pins.parent.mkdir(parents=True)
            pins.write_text('# pins\n' + ''.join(f'{i}\t{r}\n' for i, r in PINS))
            (Path(root) / check.PINNED_NON_INJECTIVE).write_text('# non-injective pins\n' + ni_pins)
            return check.check_parity(root, traced=traced, mutants=mutants, m2=m2, m1=m1)[0]

    def test_theM1OnlyRun_needsTheMutationTest_scopeM1_andOnlyTheM2OnlySkips(self):
        # #245 r7 C232 (Codex): the M1-only step's gate: everyAikenCheckIsKilledBySomeScenario ran and passed, the run
        # printed one 'scope: M1' line, and only the two M2-only checks skipped.
        m1 = '[aiken mutants] scope: M1, 23 contracts (0 on the toolchain\'s four-way tests), 9 support modules\n'
        m2only = dict(self.MUTATION_CASES, **{'typedOnlyAddressHelpers_takeOnlyDecodedInputs()': 'skipped',
                                              'adapterReachability_crossesSupportModules()': 'skipped'})
        ok = {'AikenMutationTest': {'cases': m2only}}
        self.assertEqual([], self.run_with(ok, out=LEGS + MUTANTS + SITES + m1, m1=True))
        # Without --m1 those skips fail (the M2 runs skip nothing).
        self.assertTrue(any('skipped' in p for p in self.run_with(ok, out=LEGS + MUTANTS + SITES + m1)))
        # The scope: missing, M1+M2, or two lines.
        self.assertTrue(any('scope lines' in p for p in self.run_with(ok, m1=True)))
        both = '[aiken mutants] scope: M1+M2, 39 contracts, 16 support modules\n'
        self.assertTrue(any('scope lines' in p for p in self.run_with(ok, out=LEGS + MUTANTS + SITES + both, m1=True)))
        self.assertTrue(any('scope lines' in p for p in self.run_with(ok, out=LEGS + MUTANTS + SITES + m1 + m1, m1=True)))
        # The mutation test skipped by its assumption, failed, or missing.
        for state in ('skipped', 'failed'):
            cases = dict(m2only, **{'everyAikenCheckIsKilledBySomeScenario()': state})
            self.assertTrue(any('everyAikenCheckIsKilledBySomeScenario() did not run and pass' in p
                                for p in self.run_with({'AikenMutationTest': {'cases': cases}}, out=LEGS + MUTANTS + SITES + m1, m1=True)), state)
        gone = {k: v for k, v in m2only.items() if not k.startswith('every')}
        self.assertTrue(any('not reported' in p for p in self.run_with({'AikenMutationTest': {'cases': gone}}, out=LEGS + MUTANTS + SITES + m1, m1=True)))
        # Another test's skip is still a problem in the M1 run.
        other = dict(m2only, **{'somethingElse()': 'skipped'})
        self.assertTrue(any('somethingElse' in p for p in self.run_with({'AikenMutationTest': {'cases': other}}, out=LEGS + MUTANTS + SITES + m1, m1=True)))

    def test_aCompleteRun_passes(self):
        self.assertEqual([], self.run_with())

    def test_aRequiredSuiteMissingOrEmpty_fails(self):
        self.assertTrue(any('did not run' in p for p in self.run_with({'ProbeAikenTest': None})))
        self.assertTrue(any('no test in' in p for p in self.run_with({'ProbeAikenTest': {'tests': 0}})))

    def test_aSkipOrAFailure_fails(self):
        self.assertTrue(any('skipped' in p for p in self.run_with({'VaultAikenTest': {'skipped': 1}})))
        self.assertTrue(any('failed' in p for p in self.run_with({'VaultAikenTest': {'failures': 1}})))

    def test_theMutantsSkipped_inARunWithoutThem_pass(self):
        self.assertEqual([], self.run_with({'AikenMutationTest': {'skipped': 1}}, mutants=False, out=LEGS + SITES))

    def test_noEvaluationOrAMismatch_fails(self):
        self.assertTrue(self.run_with(out=MUTANTS))
        self.assertTrue(self.run_with(out=LEGS.replace('mismatches 0', 'mismatches 2') + MUTANTS))

    def test_mutationSummaries_thatDoNotAddUp_fail(self):
        for bad in ('0 mutants, 0 killed, 0 survived (0 equivalent), 0 did not compile',
                    '300 mutants, 250 killed, 40 survived (40 equivalent), 0 did not compile',
                    '300 mutants, 260 killed, 40 survived (39 equivalent), 0 did not compile',
                    '300 mutants, 258 killed, 40 survived (40 equivalent), 2 did not compile',
                    '300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile, 3 broken runs'):
            self.assertTrue(self.run_with(out=LEGS + f'[aiken mutants] {bad}\n'), bad)
        self.assertTrue(any('missing' in p for p in self.run_with(out=LEGS)))

    def test_theSplitSummary_passesOnlyWithNoUnexplainedSurvivor(self):
        # #253: the m3c line splits the survivors (equivalent, deferred to aikenLegM3NativeTest, unexplained).
        ok = '1251 mutants, 1124 killed, 127 survived (125 equivalent, 2 deferred to aikenLegM3NativeTest as pinned M3-only, 0 unexplained), 0 did not compile, 0 broken runs'
        split = lambda line, extra=DEFERRED: LEGS + MUTANTS.replace(MUTANTS.splitlines()[0], '[aiken mutants] ' + line) + extra + SITES
        self.assertEqual([], self.run_with(out=split(ok)), ok)
        for bad in ('1251 mutants, 1124 killed, 127 survived (125 equivalent, 1 deferred to aikenLegM3NativeTest as pinned M3-only, 1 unexplained), 0 did not compile, 0 broken runs',
                    '1251 mutants, 1124 killed, 127 survived (124 equivalent, 2 deferred to aikenLegM3NativeTest as pinned M3-only, 0 unexplained), 0 did not compile, 0 broken runs'):
            problems = self.run_with(out=split(bad))
            self.assertTrue(any('not listed as equivalent or deferred' in p for p in problems), (bad, problems))

    def test_exactlyOneSummary_isRead(self):
        # #253 r5 C198 (Codex's in-memory cases): a good summary followed by a truncated one, or by a complete one reporting
        # an unexplained survivor, fails; so does a bad one before a good one.
        good = MUTANTS.splitlines()[0]
        for extra in ('[aiken mutants] 300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile\n',
                      '[aiken mutants] 300 mutants,\n', '[aiken mutants] 300 mutants\n',   # #253 r6 C220
                      '[aiken mutants] 300 mutants, 260 killed, 40 survived (39 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only,'
                      ' 1 unexplained), 0 did not compile, 0 broken runs\n'):
            for out in (LEGS + MUTANTS + extra + SITES, LEGS + extra + MUTANTS + SITES):
                problems = self.run_with(out=out)
                self.assertTrue(any('summar' in p for p in problems), (extra, problems))
        self.assertIn(good, MUTANTS)
        # The inventory line ('N mutants: ...') that precedes the summary in every mutation run is no summary.
        inventory = '[aiken mutants] 332 mutants: 165 validator checks, 93 support-library checks, 53 transition requires\n'
        self.assertEqual([], self.run_with(out=LEGS + inventory + MUTANTS + SITES))

    def test_deferredSurvivors_areReconciledWithThePins(self):
        # #253 r5 C198: 120 deferred against four pins, a count without its survivor lines, a line naming no pin, a pin
        # listed twice, and a reason other than the pin's, all fail.
        split = lambda line, extra: LEGS + MUTANTS.replace(MUTANTS.splitlines()[0], '[aiken mutants] ' + line) + extra + SITES
        line = lambda n: (f'1251 mutants, 1124 killed, 127 survived ({127 - n} equivalent, {n} deferred to aikenLegM3NativeTest as pinned'
                          ' M3-only, 0 unexplained), 0 did not compile, 0 broken runs')
        surv = lambda i, r=None: f'[aiken mutants]   SURVIVED: {PINS[i][0]} (deferred: pinned M3-only, {r or PINS[i][1]})\n'
        self.assertEqual([], self.run_with(out=split(line(2), surv(0) + surv(1))))
        for n, extra in ((120, surv(0) + surv(1)), (2, ''), (2, surv(0)), (2, surv(0) + surv(0)), (2, surv(0) + surv(1, 'another reason')),
                         (2, surv(0) + '[aiken mutants]   SURVIVED: x.y: z (deferred: pinned M3-only, r)\n')):
            problems = self.run_with(out=split(line(n), extra))
            self.assertTrue(any('deferred' in p for p in problems), (n, extra, problems))

    def test_summariesTruncatedOrMalformed_fail(self):
        for bad in ('300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile',
                    '300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile, 1 broken run',
                    '300 mutants, 260 killed, 40 survived (40 equivalent), 0 did not compile, x broken runs'):
            problems = self.run_with(out=LEGS + f'[aiken mutants] {bad}\n')
            self.assertTrue(any('malformed or truncated' in p for p in problems), (bad, problems))

    def test_aFailureInASuiteOfTheSameSimpleName_isNeverHidden(self):
        for order in ('a', 'z'):   # sorted before and after the real report
            with tempfile.TemporaryDirectory() as root:
                d = Path(root) / 'examples/dsl-aiken/build/test-results/test'
                d.mkdir(parents=True)
                for name in check.NEED:
                    suite(d, name, out=LEGS + MUTANTS if name == 'AikenParityTest' else '')
                # Another package's ProbeAikenTest that failed, written before or after the real one.
                suite(d, 'other.ProbeAikenTest', failures=1, file=f'TEST-{order}.xml')
                self.assertTrue(any('failed' in p for p in check.check_parity(root)[0]), order)

    def test_aClassReportedTwice_fails(self):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / 'examples/dsl-aiken/build/test-results/test'
            d.mkdir(parents=True)
            for name in check.NEED:
                suite(d, name, out=LEGS + MUTANTS if name == 'AikenParityTest' else '')
            suite(d, 'ProbeAikenTest', file='TEST-again.xml')
            self.assertTrue(any('twice' in p for p in check.check_parity(root)[0]))

    def test_anM2Run_needsItsScopeAndEveryM2ContractReached(self):
        rows = '; '.join(f"{c} 1 tests/10 evaluations" for c in sorted(check.M2_CONTRACTS))
        scope = '[aiken mutants] scope: M1+M2, 39 contracts, 16 support modules\n'
        base = f'[aiken mutants] four-way scenarios (toolchain), unmutated: {rows}\n'
        self.assertEqual([], self.run_with(out=LEGS + MUTANTS + SITES + scope + base, m2=True))
        self.assertEqual([], self.run_with(out=LEGS + MUTANTS + SITES + scope + base))
        self.assertTrue(any('did not run' in p for p in self.run_with(out=LEGS + MUTANTS + SITES + base, m2=True)))
        self.assertTrue(any('did not run' in p for p in self.run_with(out=LEGS + MUTANTS + SITES + '[aiken mutants] scope: M1\n' + base, m2=True)))
        self.assertTrue(any('baseline' in p for p in self.run_with(out=LEGS + MUTANTS + SITES + scope, m2=True)))
        for bad in ('Coins 0 tests/10 evaluations', 'Coins 1 tests/0 evaluations', ''):
            b = base.replace('Coins 1 tests/10 evaluations', bad)
            self.assertTrue(any("['Coins']" in p for p in self.run_with(out=LEGS + MUTANTS + SITES + scope + b, m2=True)), bad)
        # An M2 run's survivors are held to the M1 rule: every one listed as equivalent.
        self.assertTrue(any('not listed' in p for p in self.run_with(out=LEGS + SITES + MUTANTS.replace('(40 equivalent)', '(39 equivalent)')
                                                                    + scope + base, m2=True)))

    def test_bothBuilds_needComparedClassesAndSites(self):
        # #230 review round 4 (D7): the default build traces the require keys too.
        for traced in (False, True):
            self.assertEqual([], self.run_with(traced=traced, out=LEGS + MUTANTS + SITES))
            self.assertTrue(any('.jsc site' in p for p in self.run_with(traced=traced, out=LEGS + MUTANTS)))
            self.assertTrue(any('trace class' in p for p in self.run_with(traced=traced, out=LEGS.replace('60 trace', '0 trace') + MUTANTS + SITES)))


    def test_d10_needsItsLine_everyGroupKilledByAVerdict_andNoProblem(self):
        self.assertTrue(any('D10 line' in p for p in self.run_with(out=LEGS + MUTANTS.splitlines(True)[0])))
        self.assertTrue(any('group mutants not killed' in p for p in self.run_with(out=LEGS + MUTANTS.replace('3 killed by a verdict',
                                                                                                          '2 killed by a verdict'))))
        problem = '[aiken mutants]   D10 PROBLEM: F21: the kind #funds has no kill (12 mutants)\n'
        self.assertTrue(any('#funds has no kill' in p for p in self.run_with(out=LEGS + MUTANTS + problem)))
        self.assertEqual([], self.run_with(out=LEGS + MUTANTS + SITES, mutants=True))


    def test_rule8_needsItsLine_everyList_noAikenOnlyAccept_andNoProblem(self):
        self.assertTrue(any('raw-context' in p for p in self.run_with(out=LEGS.replace(raw('parity'), '') + MUTANTS)))
        self.assertTrue(any('accepted by the Aiken validator alone' in p
                            for p in self.run_with(out=LEGS.replace('0 accepted by the Aiken', '3 accepted by the Aiken') + MUTANTS)))
        dropped = LEGS.replace('[aiken parity]   raw list votes: 100 edits', '[aiken parity]   raw list votes: 0 edits')
        self.assertTrue(any("['votes']" in p for p in self.run_with(out=dropped + MUTANTS)))
        problem = '[aiken parity]   RAW PROBLEM: Kiosk spend#0 [reference inputs: junk last]: Aiken accepts, JuLC refuses\n'
        self.assertTrue(any('Kiosk' in p for p in self.run_with(out=LEGS + MUTANTS + problem)))
        # The leg's lines do not stand in for the parity run's.
        self.assertTrue(any('raw-context' in p for p in self.run_with(out=LEGS.replace(raw('parity'), raw('leg')) + MUTANTS)))

    def test_rule8_coverage_isTheInventorysArms_andEveryListPerArmKind(self):
        # #234 final pass D44: one edit per list but no arm and no contract passes nothing.
        synthetic = ('[aiken parity] raw: 11 edited contexts over 0 arms of 0 contracts; 0 accepted by the Aiken validator alone; 0 refused'
                     ' by it alone in a D12 refuse-more class; 0 problems\n'
                     + ''.join(f'[aiken parity]   raw list {l}: 1 edits, 1 equal, 0 accepted by Aiken alone, 0 refused by Aiken alone\n' for l in LISTS))
        problems, _ = check.check_raw(synthetic, 'parity')
        self.assertTrue(any('coverage line is missing' in p for p in problems), problems)
        line = '[aiken parity] raw coverage: 40 expected arms of 7 contracts (from their descriptions), 40 covered, 0 excluded, 0 missing\n'
        # A missing arm, edited arms or contracts that are not the inventory's, an empty inventory.
        for bad, why in [(line.replace('40 covered, 0 excluded, 0 missing', '39 covered, 0 excluded, 1 missing'), 'expected arms covered'),
                         (line.replace('40 covered, 0 excluded', '39 covered, 1 excluded'), 'excluded from coverage'),
                         (line.replace(', 0 excluded', ''), 'coverage line is missing'),
                         (line.replace('40 expected arms', '41 expected arms'), 'edited arms'),
                         (line.replace('of 7 contracts', 'of 8 contracts'), 'contracts'),
                         (line.replace('40 expected arms of 7 contracts', '0 expected arms of 0 contracts'), 'empty arm inventory')]:
            problems, _ = check.check_raw(LEGS.replace(line, bad), 'parity')
            self.assertTrue(any(why in p for p in problems), (why, problems))
        # A list without edits under one arm kind (the aggregate count still non-zero).
        problems, _ = check.check_raw(LEGS.replace('[aiken parity]   raw arm kind MINT list votes: 50 edits\n', ''), 'parity')
        self.assertTrue(any('MINT/votes' in p for p in problems), problems)
        problems, _ = check.check_raw(LEGS + '[aiken parity]   RAW COVERAGE: rule 8: no edited context for the arm Counter2 MINT #1\n', 'parity')
        self.assertTrue(any('coverage problems' in p for p in problems), problems)
        self.assertEqual([], check.check_raw(LEGS, 'parity')[0])

    def test_untranslated_needsItsLine_andASingleSkipFails_amongSufficientCoverage(self):
        # #234 r11 C180: the rest of the run passes; one skipped comparison fails it, in both builds and in the mutant runs.
        one = UNTRANSLATED.replace('0 contexts', '1 contexts') + '[aiken parity]   untranslated' + SKIP
        for traced in (False, True):
            self.assertTrue(any('not on the expected list' in p for p in self.run_with(out=LEGS.replace(UNTRANSLATED, one) + MUTANTS + SITES, traced=traced)))
            self.assertTrue(any('untranslated line is missing' in p for p in self.run_with(out=LEGS.replace(UNTRANSLATED, '') + MUTANTS + SITES, traced=traced)))
        self.assertTrue(self.run_with(out=LEGS.replace(UNTRANSLATED, UNTRANSLATED.replace('0 contexts', '1 contexts')) + MUTANTS + SITES))
        mut = MUTANTS.replace('0 contexts skipped in the baseline and mutant', '1 contexts skipped in the baseline and mutant') + '[aiken mutants]   untranslated' + SKIP
        self.assertTrue(any('mutants' in p for p in self.run_with(out=LEGS + mut + SITES)))
        self.assertEqual([], self.run_with(out=LEGS + MUTANTS + SITES, mutants=True))
        # #234 r12 C191: the mutation baseline's own skips: the line is required, and a skip there fails the run.
        base = '[aiken mutants] baseline untranslated: 0 contexts'
        self.assertTrue(any("baseline's untranslated line is missing" in p for p in self.run_with(out=LEGS + MUTANTS.replace(base, '[aiken mutants] (none)') + SITES)))
        self.assertTrue(any('unmutated baseline' in p for p in self.run_with(out=LEGS + MUTANTS.replace(base, base.replace(': 0', ': 1')) + SITES)))
        # #234 r13 C195: a second baseline summary (here one skip, with its detail) is refused, whichever comes first.
        second = '[aiken mutants] baseline untranslated: 1 contexts skipped in the unmutated run (retarget refuses them)\n' \
                 '[aiken mutants]   baseline untranslated' + SKIP
        for out in (LEGS + MUTANTS + SITES + second, second + LEGS + MUTANTS + SITES):
            found = self.run_with(out=out)
            self.assertTrue(any('2 baseline untranslated lines, not one' in p for p in found), found)
            self.assertTrue(any('1 contexts the unmutated baseline could not compare' in p for p in found), found)
        twice = '[aiken mutants] baseline untranslated: 0 contexts skipped in the unmutated run (retarget refuses them)\n'
        self.assertTrue(any('2 baseline untranslated lines, not one' in p for p in self.run_with(out=LEGS + MUTANTS + SITES + twice)))

    def test_c338_theNonInjectiveBases_areExactlyThePinnedSetOfTheBuild_onTheirOwnLine(self):
        # #253 r7 C338 (b', the coordinator's ruling): pinned per build by base digest, arm and colliding value, exactly.
        row = 'dsl-aiken\tdefault\tVectors SPEND #1\t' + 'ab' * 32 + '\t' + 'cd' * 28
        trow = row.replace('\tdefault\t', '\ttraced\t')
        def listing(*rows):
            return NON_INJECTIVE.replace(': 0 ', f': {len(rows)} ') + ''.join(f'[aiken parity]   NON-INJECTIVE PIN\t{r}\n' for r in rows)
        one = LEGS.replace(NON_INJECTIVE, listing(row))
        self.assertEqual([], self.run_with(out=one + MUTANTS + SITES, ni_pins=row + '\n'))
        # A new one (not pinned, or pinned for the other build only) fails until reviewed.
        self.assertTrue(any('not pinned' in p for p in self.run_with(out=one + MUTANTS + SITES)))
        self.assertTrue(any('not pinned' in p for p in self.run_with(out=one + MUTANTS + SITES, ni_pins=trow + '\n')))
        # A pinned one not seen fails.
        self.assertTrue(any('not seen' in p for p in self.run_with(ni_pins=row + '\n')))
        # The traced build reads the traced rows only.
        self.assertEqual([], self.run_with(out=LEGS.replace(NON_INJECTIVE, listing(trow)) + MUTANTS + SITES, traced=True, ni_pins=row + '\n' + trow + '\n'))
        self.assertTrue(any('not seen' in p for p in self.run_with(traced=True, ni_pins=trow + '\n')))
        # The count is its rows'; the line is required, once; a row listed twice fails.
        self.assertTrue(any('pin rows listed' in p for p in self.run_with(out=one.replace(': 1 ', ': 2 ') + MUTANTS + SITES, ni_pins=row + '\n')))
        self.assertTrue(any('non-injective lines' in p for p in self.run_with(out=LEGS.replace(NON_INJECTIVE, '') + MUTANTS + SITES)))
        self.assertTrue(any('non-injective lines' in p for p in self.run_with(out=LEGS + NON_INJECTIVE + MUTANTS + SITES)))
        twice = LEGS.replace(NON_INJECTIVE, listing(row, row))
        self.assertTrue(any('listed twice' in p for p in self.run_with(out=twice + MUTANTS + SITES, ni_pins=row + '\n')))
        # The mutant runs' skipped count: its own line, once.
        skipped = '[aiken mutants] non-injective bases: 4 contexts skipped in the mutant runs (C338: no rule-8 base; never a broken run)\n'
        self.assertTrue(any('mutants: 0 non-injective lines' in p for p in self.run_with(out=LEGS + MUTANTS.replace(skipped, '') + SITES)))
        self.assertTrue(any('mutants: 2 non-injective lines' in p for p in self.run_with(out=LEGS + MUTANTS + skipped + SITES)))
        self.assertEqual([], self.run_with(out=LEGS + MUTANTS.replace(skipped, '') + SITES, mutants=False))

    def test_rule9_needsItsLine_andNoProblem(self):
        self.assertTrue(any('rule 9' in p for p in self.run_with(rule9='')))
        self.assertTrue(any('rule 9' in p for p in self.run_with(rule9=RULE9.replace('0 problems', '2 problems'))))

    def test_rule9_readsOneSummary_fromItsSuite_neverAProbe(self):
        # #262 C313: the r1 format ('reader sites over N kept project(s), ...') is no summary; a probe alone is none either.
        old = '[aiken parity] rule 9: 55 reader sites over 2 kept project(s), 55 allow-list entries, 0 problems\n'
        self.assertTrue(any('missing' in p for p in self.run_with(rule9=old)))
        self.assertTrue(any('missing' in p for p in self.run_with(rule9=PROBE)))
        # Two authoritative summaries: an error, whichever comes first.
        self.assertTrue(any('2 summaries' in p for p in self.run_with(rule9=RULE9 + RULE9)))
        # In another suite's output: not read.
        self.assertTrue(any('missing' in p for p in self.run_with(out=LEGS + MUTANTS + SITES + RULE9, rule9=PROBE)))
        # A probe's failing summary before the real one changes nothing.
        self.assertEqual([], self.run_with(rule9=PROBE + RULE9))
        # The suite is required.
        self.assertTrue(any('did not run' in p for p in self.run_with(overrides={'AikenReaderAllowListTest': None})))


class MilestoneExitTest(unittest.TestCase):
    def exit_with(self, files):
        with tempfile.TemporaryDirectory() as root:
            for name, text in files.items():
                (Path(root) / name).parent.mkdir(parents=True, exist_ok=True)
                (Path(root) / name).write_text(text)
            return check.check_milestone_exit(root)[0]

    def test_emptyOrCommentedPendingLists_pass_anEntry_fails(self):
        self.assertEqual([], self.exit_with({}))
        self.assertEqual([], self.exit_with({'a/d10-pending.txt': '# none\n\n'}))
        self.assertEqual([], self.exit_with({'a/build/d10-pending.txt': 'Foo spend:Bar paid\n'}))
        self.assertTrue(self.exit_with({'a/src/d10-pending-m3.txt': 'Foo spend:Bar paid\n'}))


class LegTest(unittest.TestCase):
    OUT = '[aiken leg] 25 four-way tests passed, 0 failed, 0 aborted, 0 skipped\n' + ''.join(
        f'[aiken leg]   {c}: 50 contexts, each on both validators (20 accepted, 30 refused; 0 out of ledger order, evaluated'
        f' as given), mismatches 0\n' for c in sorted(check.LEG_CONTRACTS)) + raw('leg') \
        + '[aiken leg] untranslated: 0 contexts skipped (retarget refuses them)\n' \
        + '[aiken leg] I8 against the JVM (#245 C85, default build): 3 calls refused by a require on the JVM\n'

    def leg(self, out=OUT, parity={}, spread=True, spread_kw=None, pairing=True, pairing_kw=None, traced=False, **kw):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / 'julc-state-toolchain/build/test-results/aikenLegTest'
            d.mkdir(parents=True)
            if out is not None:
                suite(d, 'state.toolchain.AikenLegFourWayTest', out=out, **kw)
            if parity is not None:
                suite(d, 'state.toolchain.AikenToolchainParityTest', **parity)
            if spread:
                suite(d, 'state.toolchain.AikenSpreadOrderTest', out='', **(spread_kw or {}))
            if pairing:
                suite(d, 'state.toolchain.AikenLegPairingTest', out='', tests=3, **(pairing_kw or {}))
            return check.check_leg(root, traced=traced)[0]

    def test_r8_theLegsBuild_mustBeTheOneChecked(self):
        # #253 r8: --leg --traced checks the -Pjoust.traces run; a default run under it (or no build line) fails, and back.
        self.assertTrue(any('not the traced one' in p for p in self.leg(traced=True)))
        traced = self.OUT.replace('default build)', 'traced build)')
        self.assertEqual([], self.leg(out=traced, traced=True))
        self.assertTrue(any('not the default one' in p for p in self.leg(out=traced)))
        self.assertTrue(any('the no build(s)' in p for p in self.leg(out=self.OUT.replace('#245 C85', '#0'))))

    def test_theSpreadPin_mustRunInTheLegTask_withNoSkipOrFailure(self):
        # #234 D61: AikenSpreadOrderTest runs with the pinned compiler required, every test passing.
        self.assertTrue(any('AikenSpreadOrderTest' in p for p in self.leg(spread=False)))
        self.assertTrue(any('AikenSpreadOrderTest' in p for p in self.leg(spread_kw={'skipped': 1})))
        self.assertTrue(any('AikenSpreadOrderTest' in p for p in self.leg(spread_kw={'failures': 1})))

    def test_theLegsPairing_mustRunInTheLegTask_withNoSkipOrFailure(self):
        # #234 V212: AikenLegPairingTest (D65) is required too; a skip of its built-files case fails the gate.
        self.assertTrue(any('AikenLegPairingTest' in p for p in self.leg(pairing=False)))
        self.assertTrue(any('AikenLegPairingTest' in p for p in self.leg(pairing_kw={'skipped': 1})))
        self.assertTrue(any('AikenLegPairingTest' in p for p in self.leg(pairing_kw={'failures': 1})))

    def test_aRun_passes(self):
        self.assertEqual([], self.leg())

    def test_noResults_aSkipOrAnAbortedFourWayTest_fails(self):
        self.assertTrue(self.leg(out=None))
        self.assertTrue(self.leg(skipped=1))
        self.assertTrue(self.leg(out=self.OUT.replace('0 aborted', '2 aborted')))
        self.assertTrue(self.leg(out=''))

    def test_everyContractRow_isRequired_withAcceptedRefusedAndNoMismatch(self):
        rows = self.OUT.splitlines(True)
        vectors = next(r for r in rows if 'Vectors:' in r)
        self.assertTrue(any('Vectors: no row' in p for p in self.leg(out=''.join(r for r in rows if r is not vectors))))
        self.assertTrue(self.leg(out=self.OUT.replace(vectors, vectors.replace('mismatches 0', 'mismatches 1'))))
        self.assertTrue(self.leg(out=self.OUT.replace(vectors, vectors.replace('(20 accepted', '(0 accepted'))))
        self.assertTrue(self.leg(out=self.OUT.replace(vectors, vectors.replace('30 refused', '0 refused'))))

    def test_untranslated_isGatedOnTheLeg_aSingleSkipFails(self):
        # #234 r11 C180: every row and rule 8 pass; one skipped comparison fails the leg, and so does a missing line.
        line = '[aiken leg] untranslated: 0 contexts skipped (retarget refuses them)\n'
        one = line.replace('0 contexts', '1 contexts') + '[aiken leg]   untranslated' + SKIP
        self.assertTrue(any('not on the expected list' in p for p in self.leg(out=self.OUT.replace(line, one))))
        self.assertTrue(any('untranslated line is missing' in p for p in self.leg(out=self.OUT.replace(line, ''))))

    def test_rule8_isGatedOnTheLeg(self):
        self.assertTrue(any('raw-context' in p for p in self.leg(out=self.OUT.replace(raw('leg'), ''))))
        self.assertTrue(any('RAW' in p or 'problems' in p for p in self.leg(out=self.OUT + '[aiken leg]   RAW PROBLEM: Coins mint#1 [inputs: x]\n')))
        self.assertTrue(any('accepted by the Aiken' in p for p in self.leg(out=self.OUT.replace('0 accepted by the Aiken', '1 accepted by the Aiken'))))


    def test_theNestedRedeemerLists_areGatedOnTheLeg(self):
        # #245 r2 C97: redeemer values, approvals and registry claims, each with a malformed element after the first.
        values = '[aiken leg]   raw list redeemer values: 40 edits'
        nested = '[aiken leg] raw nested: approvals 12 edits (3 malformed after the match), sends 20 (4), deposits out 6 (2), deposits in 9 (2)'
        self.assertEqual([], self.leg())
        self.assertTrue(any('redeemer values' in p for p in self.leg(out=self.OUT.replace(values, values.replace('40 edits', '0 edits')))))
        self.assertTrue(any('nested-list line' in p for p in self.leg(out=self.OUT.replace(nested, ''))))
        self.assertTrue(any('approvals' in p for p in self.leg(out=self.OUT.replace(nested, nested.replace('approvals 12', 'approvals 0')))))
        self.assertTrue(any('approvals' in p for p in self.leg(out=self.OUT.replace(nested, nested.replace('(3 malformed', '(0 malformed')))))
        # #245 r4 C120: outgoing claims (sends and deposits made, together) and incoming deposits, each gated.
        no_out = nested.replace('sends 20 (4)', 'sends 0 (0)').replace('deposits out 6 (2)', 'deposits out 0 (0)')
        self.assertTrue(any('outgoing' in p for p in self.leg(out=self.OUT.replace(nested, no_out))))
        none_after = nested.replace('sends 20 (4)', 'sends 20 (0)').replace('deposits out 6 (2)', 'deposits out 6 (0)')
        self.assertTrue(any('outgoing' in p for p in self.leg(out=self.OUT.replace(nested, none_after))))
        self.assertEqual([], self.leg(out=self.OUT.replace(nested, nested.replace('sends 20 (4)', 'sends 0 (0)'))), "deposits made alone")
        self.assertTrue(any('incoming' in p for p in self.leg(out=self.OUT.replace(nested, nested.replace('deposits in 9 (2)', 'deposits in 0 (0)')))))
        self.assertTrue(any('incoming' in p for p in self.leg(out=self.OUT.replace(nested, nested.replace('deposits in 9 (2)', 'deposits in 9 (0)')))))
        self.assertTrue(any('nested-list line' in p for p in self.leg(out=self.OUT.replace(nested, nested.replace(', deposits in 9 (2)', '')))))

    def test_theToolchainParity_isRequired(self):
        self.assertTrue(any('AikenToolchainParityTest did not run' in p for p in self.leg(parity=None)))
        self.assertTrue(any('AikenToolchainParityTest' in p for p in self.leg(parity={'skipped': 1})))
        self.assertTrue(any('AikenToolchainParityTest' in p for p in self.leg(parity={'failures': 1})))


class M3NativeTest(unittest.TestCase):
    # #253 r7 (C218, the coordinator's (a)): the native pass ran and passed, paired evaluations with no mismatch, and the
    # undescribed constructors are exactly the reviewed set. C335: the replay's arms are exactly the stakeSelf descriptions'.
    OUT = ('[aiken native m3] total: 18487 evaluations paired (6104 accepted, 12383 refused; 12078 malformed values); refusals with'
           ' equal whole trace lists 12378 of 12383 (D12 refuse-more 5, I8 exceptions 0); mismatches 0\n'
           '[aiken native m3] C218: rule-8 vectors on 2 stakeSelf arms {StakedVault MINT #0=7, StakedVault WITHDRAW #0=9}, 1 undescribed constructors\n'
           '[aiken native m3] C218 ARM\tStakedVault MINT #0\t7\n'
           '[aiken native m3] C218 ARM\tStakedVault WITHDRAW #0\t9\n'
           '[aiken native m3] C218 UNDESCRIBED CONSTRUCTOR\tStakedVault WITHDRAW #1\n')

    STAKED = {'x-joust': {'stakeSelf': True, 'validator': 'V', 'package': 'p', 'creations': [{'redeemer': {'purpose': 'mint', 'index': 0}}],
                          'actions': [], 'purposes': [{'redeemer': {'purpose': 'withdraw', 'index': 0}}]},
              'definitions': {'p.V.Lifecycle': {'anyOf': [{'index': 0}]}}}
    PLAIN = {'x-joust': {'stakeSelf': False, 'validator': 'V', 'package': 'p', 'creations': [{'redeemer': {'purpose': 'mint', 'index': 0}}],
                         'actions': [], 'purposes': []},
             'definitions': {'p.V.Lifecycle': {'anyOf': [{'index': 0}]}}}

    def native(self, out=OUT, present=True, staked=STAKED, descriptions=True, **kw):
        import json
        with tempfile.TemporaryDirectory() as d, tempfile.TemporaryDirectory() as dd:
            if present:
                suite(Path(d), 'state.toolchain.AikenLegM3NativeTest', out=out, **kw)
            (Path(dd) / 'org.julclang.state.examples.dsl.StakedVault.json').write_text(json.dumps(staked))
            (Path(dd) / 'org.julclang.state.examples.dsl.Plain.json').write_text(json.dumps(self.PLAIN))
            return check.check_m3_native(d, dd if descriptions else str(Path(dd) / 'missing'))[0]

    def test_aCleanRun_passes(self):
        self.assertEqual([], self.native())

    def test_aMissingFailedOrSkippedRun_fails(self):
        self.assertTrue(any('did not run' in p for p in self.native(present=False)))
        self.assertTrue(self.native(failures=1))
        self.assertTrue(self.native(skipped=1))
        self.assertTrue(self.native(tests=0))

    def test_theUndescribedConstructors_areExactlyTheReviewedSet(self):
        line = '[aiken native m3] C218 UNDESCRIBED CONSTRUCTOR\tStakedVault WITHDRAW #1\n'
        extra = '[aiken native m3] C218 UNDESCRIBED CONSTRUCTOR\tStakedVault WITHDRAW #2\n'
        self.assertTrue(self.native(out=self.OUT.replace(line, '')), 'one missing')
        self.assertTrue(self.native(out=self.OUT.replace('1 undescribed', '2 undescribed') + extra), 'a new one')
        self.assertTrue(self.native(out=self.OUT + line), 'listed twice')
        self.assertTrue(self.native(out=self.OUT.replace('1 undescribed', '2 undescribed')), 'the count disagrees')
        self.assertTrue(self.native(out=self.OUT.replace('[aiken native m3] C218: rule-8', 'C218: rule-8')), 'no summary line')

    def test_theTotal_needsPairedEvaluationsAndNoMismatch(self):
        self.assertTrue(self.native(out=self.OUT.replace('mismatches 0', 'mismatches 1')))
        self.assertTrue(self.native(out=self.OUT.replace('total: 18487', 'total: 0')))
        self.assertTrue(self.native(out=self.OUT.split('\n', 1)[1]))

    def test_c335_theArmsAreExactlyTheStakeSelfDescriptions_eachPositive(self):
        mint = '[aiken native m3] C218 ARM\tStakedVault MINT #0\t7\n'
        self.assertTrue(any('missing' in p for p in self.native(out=self.OUT.replace(mint, '').replace('on 2 stakeSelf', 'on 1 stakeSelf'))),
                        'a described arm missing (the counts agree)')
        self.assertTrue(self.native(out=self.OUT.replace(mint, '')), 'a described arm missing, the count disagreeing')
        self.assertTrue(self.native(out=self.OUT.replace('MINT #0\t7', 'MINT #0\t0')), 'a zero count')
        self.assertTrue(self.native(out=self.OUT + mint), 'an arm listed twice')
        more = dict(self.STAKED, **{'x-joust': dict(self.STAKED['x-joust'], purposes=[{'redeemer': {'purpose': 'withdraw', 'index': 0}},
                                                                                      {'redeemer': {'purpose': 'publish', 'index': 1}}])})
        self.assertTrue(any('CERTIFY #1' in p for p in self.native(staked=more)), 'a described arm the run never listed')
        self.assertTrue(self.native(staked=dict(self.STAKED, **{'x-joust': dict(self.STAKED['x-joust'], stakeSelf=False)})), 'no stakeSelf description')
        self.assertTrue(any('no stakeSelf descriptions' in p for p in self.native(descriptions=False)), 'no descriptions directory')


class JunitTest(unittest.TestCase):
    """#253 r7 C342: one invocation's report: the class present once, every expected test ran and passed, none skipped."""

    def junit(self, expected=3, **kw):
        with tempfile.TemporaryDirectory() as d:
            if kw:
                suite(Path(d), 'state.toolchain.AikenLegGeneratedRawTest', **kw)
            return check.check_junit(d, 'AikenLegGeneratedRawTest', expected)

    def test_complete(self):
        problems, summary = self.junit(tests=3)
        self.assertEqual([], problems, summary)

    def test_aMissingReport_fails(self):
        self.assertTrue(self.junit()[0])

    def test_fewerTests_fail(self):
        self.assertTrue(self.junit(tests=2)[0])

    def test_aSkip_fails(self):
        self.assertTrue(self.junit(tests=3, skipped=1)[0])

    def test_aFailure_fails(self):
        self.assertTrue(self.junit(tests=3, failures=1)[0])

    def raw(self, xml, expected=3):
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / 'TEST-org.julclang.state.toolchain.AikenLegGeneratedRawTest.xml').write_text(xml)
            return check.check_junit(d, 'AikenLegGeneratedRawTest', expected)

    HEAD = '<testsuite name="org.julclang.state.toolchain.AikenLegGeneratedRawTest" '

    def test_allSkipped_fails(self):
        # #253 r8 C348 (Codex): tests="3" skipped="3" passed before.
        cases = ''.join(f'<testcase name="t{i}"><skipped/></testcase>' for i in range(3))
        self.assertTrue(self.raw(self.HEAD + f'tests="3" skipped="3" failures="0" errors="0">{cases}</testsuite>')[0])
        plain = ''.join(f'<testcase name="t{i}"/>' for i in range(3))
        self.assertTrue(self.raw(self.HEAD + f'tests="3" skipped="3" failures="0" errors="0">{plain}</testsuite>')[0], 'the counter says skipped')

    def test_noTestcaseElements_fails(self):
        # #253 r8 C348 (Codex): skipped="0" with no testcase elements passed before.
        self.assertTrue(self.raw(self.HEAD + 'tests="3" skipped="0" failures="0" errors="0"></testsuite>')[0])

    def test_aSkipTheCounterHides_fails(self):
        cases = '<testcase name="a"/><testcase name="b"/><testcase name="c"><skipped/></testcase>'
        self.assertTrue(self.raw(self.HEAD + f'tests="3" skipped="0" failures="0" errors="0">{cases}</testsuite>')[0])

    def test_aFailureTheCounterHides_fails(self):
        cases = '<testcase name="a"/><testcase name="b"/><testcase name="c"><failure/></testcase>'
        self.assertTrue(self.raw(self.HEAD + f'tests="3" skipped="0" failures="0" errors="0">{cases}</testsuite>')[0])

    def test_aDuplicateCase_fails(self):
        cases = '<testcase name="a"/><testcase name="a"/><testcase name="c"/>'
        self.assertTrue(self.raw(self.HEAD + f'tests="3" skipped="0" failures="0" errors="0">{cases}</testsuite>')[0])

    def test_completeRaw_passes(self):
        cases = '<testcase name="a"/><testcase name="b"/><testcase name="c"/>'
        problems, summary = self.raw(self.HEAD + f'tests="3" skipped="0" failures="0" errors="0">{cases}</testsuite>')
        self.assertEqual([], problems, summary)


class FiveWayTest(unittest.TestCase):
    LINE = ('[five-way aiken] required=true off=false; 10 programs with the Aiken leg, 7 refused by the gate, 0 refused by the'
            ' backend, 0 over the reference-script limit as Aiken alone; 360 contexts on both validators (123 accepted, 237 refused by the Aiken validator); ill-typed vectors 2856,'
            ' I2 violations 0; mismatches 0\n')
    CORPUS = ('[M2c toolchain corpus traces=false] 24 contracts, hand-off files, build records and descriptions byte-identical\n'
              '[M2c toolchain corpus traces=true] 24 contracts, hand-off files, build records and descriptions byte-identical\n')

    UNTR = '[five-way aiken] untranslated: 0 contexts skipped (retarget refuses them)\n'

    REGRESSION = {'aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared()': 'ran', 'writeAControlPlan()': 'skipped',
                  'savedReplays_neverCountAsGeneratedSeedCoverage()': 'ran',
                  'overlappingRunsOfOneProgram_countOnlyTheirOwnContexts()': 'ran',
                  'seedCoverageGate_rejectsOverflowAndNonPositiveCounts()': 'ran',
                  'illTypedVectors_judgedByTheSharedDecisions_intoTheFiveWayGate()': 'ran',
                  '[1] plan=control-seed-11.plan': 'ran'}

    def five(self, line=LINE, corpus=CORPUS, drop=(), untr=UNTR, regression=REGRESSION, **kw):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / 'julc-state-toolchain/build/test-results/test'
            d.mkdir(parents=True)
            if regression is not None:
                suite(d, 'state.toolchain.' + check.FIVE_WAY_REGRESSION, cases=regression)
            for name in check.FIVE_WAY_NEED:
                if name in drop:
                    continue
                out = line + untr if name == 'FiveWayFuzzTest' else corpus if name == 'AikenToolchainCorpusParityTest' else ''
                suite(d, 'state.toolchain.' + name, out=out, **(kw.get(name) or {}))
            return check.check_five_way(root)[0]

    def test_aRun_passes(self):
        self.assertEqual([], self.five())

    def test_aMissingSkippedOrFailedSuite_fails(self):
        for name in check.FIVE_WAY_NEED:
            self.assertTrue(any('did not run' in p for p in self.five(drop=(name,))), name)
            self.assertTrue(self.five(**{name: {'skipped': 1}}), name)
            self.assertTrue(self.five(**{name: {'failures': 1}}), name)

    def test_notRequired_off_orNoLeg_fails(self):
        self.assertTrue(any('joust.aiken.required' in p for p in self.five(line=self.LINE.replace('required=true', 'required=false'))))
        self.assertTrue(any('off' in p for p in self.five(line=self.LINE.replace('off=false', 'off=true'))))
        self.assertTrue(self.five(line=self.LINE.replace('10 programs', '0 programs')))
        self.assertTrue(self.five(line=self.LINE.replace('360 contexts', '0 contexts')))
        self.assertTrue(self.five(line=self.LINE.replace('(123 accepted, 237', '(0 accepted, 360')))
        self.assertTrue(self.five(line=self.LINE.replace('vectors 2856', 'vectors 0')))

    def test_untranslated_isGated_aSingleSkipFails(self):
        # #234 r11 C180, carried to the five-way leg: one skipped context fails a run that otherwise passes; so does no line.
        one = self.UNTR.replace('0 contexts', '1 contexts') + '[five-way aiken]   untranslated' + SKIP
        self.assertTrue(any('not on the expected list' in p for p in self.five(untr=one)))
        self.assertTrue(any('untranslated line is missing' in p for p in self.five(untr='')))

    def test_aMismatchAViolationOrABackendRefusal_fails(self):
        self.assertTrue(self.five(line=self.LINE.replace('mismatches 0', 'mismatches 1')))
        self.assertTrue(self.five(line=self.LINE.replace('I2 violations 0', 'I2 violations 1')))
        self.assertTrue(self.five(line=self.LINE.replace('0 refused by the backend', '1 refused by the backend')))

    def test_aMissingOrTruncatedSummary_fails(self):
        self.assertTrue(any('missing' in p for p in self.five(line='')))
        self.assertTrue(any('truncated' in p for p in self.five(line=self.LINE.split('; ill-typed')[0] + '\n')))
        self.assertTrue(any('ambiguous' in p for p in self.five(line=self.LINE + self.LINE)))
        # A complete summary followed by a truncated one (#242 review C17).
        self.assertTrue(any('ambiguous' in p for p in self.five(line=self.LINE + self.LINE.split('; ill-typed')[0] + '\n')))

    def test_anotherPackagesSuite_neverStandsInOrHidesAFailure(self):
        for name in check.FIVE_WAY_NEED:
            # The expected suite replaced by another package's class of the same simple name.
            with tempfile.TemporaryDirectory() as root:
                d = Path(root) / 'julc-state-toolchain/build/test-results/test'
                d.mkdir(parents=True)
                for n in check.FIVE_WAY_NEED:
                    out = self.LINE if n == 'FiveWayFuzzTest' else self.CORPUS if n == 'AikenToolchainCorpusParityTest' else ''
                    suite(d, ('other.' if n == name else 'state.toolchain.') + n, out=out)
                self.assertTrue(any('did not run' in p for p in check.check_five_way(root)[0]), name)
            # A failed suite of the same simple name beside the passing one, sorted before or after it.
            for order in ('a', 'z'):
                with tempfile.TemporaryDirectory() as root:
                    d = Path(root) / 'julc-state-toolchain/build/test-results/test'
                    d.mkdir(parents=True)
                    for n in check.FIVE_WAY_NEED:
                        out = self.LINE if n == 'FiveWayFuzzTest' else self.CORPUS if n == 'AikenToolchainCorpusParityTest' else ''
                        suite(d, 'state.toolchain.' + n, out=out)
                    suite(d, 'other.' + name, failures=1, file=f'TEST-{order}.xml')
                    self.assertTrue(any('same name' in p for p in check.check_five_way(root)[0]), (name, order))

    def test_theSavedCases_withTheC167Regression_areRequired(self):
        # #242 r11 C170: the suite must run, nothing but the control writer may skip, and the regression must have run.
        self.assertTrue(any('FiveWayRegressionTest did not run' in p for p in self.five(regression=None)))
        skipped = dict(self.REGRESSION, **{'aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared()': 'skipped'})
        self.assertTrue(any('did not run' in p for p in self.five(regression=skipped)))
        missing = {k: v for k, v in self.REGRESSION.items() if not k.startswith('aSaved')}
        self.assertTrue(any('did not run' in p for p in self.five(regression=missing)))
        c171 = dict(self.REGRESSION, **{'savedReplays_neverCountAsGeneratedSeedCoverage()': 'skipped'})
        self.assertTrue(any('savedReplays_neverCountAsGeneratedSeedCoverage() did not run' in p for p in self.five(regression=c171)))
        # #242 r13: the C200 and C202 regressions must have run too (skipped or missing fails).
        # #245 r7 C230: and the ill-typed vectors' judging regression.
        for must in ('overlappingRunsOfOneProgram_countOnlyTheirOwnContexts()', 'seedCoverageGate_rejectsOverflowAndNonPositiveCounts()',
                     'illTypedVectors_judgedByTheSharedDecisions_intoTheFiveWayGate()'):
            self.assertTrue(any(must + ' did not run' in p for p in self.five(regression=dict(self.REGRESSION, **{must: 'skipped'}))), must)
            gone = {k: v for k, v in self.REGRESSION.items() if k != must}
            self.assertTrue(any(must + ' did not run' in p for p in self.five(regression=gone)), must)
        failed = dict(self.REGRESSION, **{'[1] plan=control-seed-11.plan': 'failed'})
        self.assertTrue(any('1 failed' in p for p in self.five(regression=failed)))
        replay_skipped = dict(self.REGRESSION, **{'[1] plan=control-seed-11.plan': 'skipped'})
        self.assertTrue(any('only' in p for p in self.five(regression=replay_skipped)))

    def test_bothCorpusTraceLevels_areRequired(self):
        self.assertTrue(any('trace levels' in p for p in self.five(corpus=self.CORPUS.splitlines(True)[0])))
        self.assertTrue(any('trace levels' in p for p in self.five(corpus=self.CORPUS.replace('24 contracts', '8 contracts'))))


# #262 r5 C350: a RULE 8 class section as RawBases.byClass prints it (a class name with a comma in it included).
CLASSES = ("D12 class 2: the inner constructor of the own state (the spent input, carried into the continuing output)=220,"
           " D12 class 2: the own state's typed decode=3065, D12 class 4: the Voting purpose's voter's vote=4")


BOTH_REFUSE = 'RAW BOTH REFUSE, AIKEN EARLIER (D12): '
BOTH_REFUSE_EDITS = ('Armory SPEND #0 [inputs: inputs 0: resolved datum inner constructor 1] (a crossed case of D12 class 2: the inner'
                     ' constructor of the own state (the spent input, carried into the continuing output); Aiken null, JuLC SetOpen: continues)',
                     'Ledger SPEND #1 [inputs: inputs 0: resolved datum inner constructor 2] (a crossed case of D12 class 2: the inner'
                     ' constructor of the own state (the spent input, carried into the continuing output); Aiken null, JuLC Pay: continues)')


class MilestoneLegTest(unittest.TestCase):
    """#262 V1011: --m3 and --m4 read the legs' result XML (no skip, no failure) and their summary lines."""

    @staticmethod
    def leg_out(m, traced=False):
        build = 'traced (-Pjoust.traces)' if traced else 'default'
        t = f'[aiken leg {m}]'
        # #262 r5 C350: the totals agree with the RULE 8 line (edited contexts = paired, the same refuse-more count). r6
        # C352: on M4 the same arms, and the both-refuse count its diagnostics'.
        totals = (f'{t} rule 8: 145147 edited contexts of 12 contracts, 0 accepted by Aiken alone, 3289 refused by it alone in a refuse-more class\n'
                  if m == 'm3' else
                  ''.join(f'{t}   {BOTH_REFUSE}{x}\n' for x in BOTH_REFUSE_EDITS) +
                  f'{t} rule 8: 2 edits both refuse, the Aiken validator untraced at entry (D12 class 1/2 or 2)\n'
                  f'{t} rule 8: 145147 edited contexts over 61 arms, 1200 of them inside MapClaims; 3289 in a D12 refuse-more class; 0 problems\n')
        skipped = ''.join(f'{t}     UNTRANSLATED {x}\n' for x in check.EXPECTED_MILESTONE_UNTRANSLATED[m])
        return skipped + (f'{t} build: {build}; 59 four-way tests passed, 0 failed, 0 aborted, 0 skipped\n'
                f'{t}   Armory: 132 contexts on both validators (40 accepted, 92 refused; 0 out of ledger order as observed, evaluated as observed);'
                f' refusals with equal whole trace lists 92 of 92 (untraced on both 13), mismatches 0\n'
                f'{t}   Ledger: 251 contexts on both validators (81 accepted, 170 refused; 0 out of ledger order as observed, evaluated as observed);'
                f' refusals with equal whole trace lists 170 of 170 (untraced on both 39; D12 refuse-more 0, I8 exceptions 0), mismatches 0\n'
                f'{t} RULE 8 {m}: 434 bases (434 distinct jointly accepted contexts, 61 arms; the mutation runs 1 per arm), 145237 edits:'
                f' 145147 paired, 37 vacuous, 48 unpaired, 0 untranslated, 3 off-ledger contexts, 2 edits of off-ledger bases;'
                f' refuse-more 3289 by class {{{CLASSES}}}\n'
                f'{t} off-ledger contexts: 3 evaluated edits over 2 arms, 1 pinned occurrences; 2 edits of an off-ledger base judged as ledger contexts\n'
                f'{t}   OFF-LEDGER CONTEXT PIN\t{m}\tdefault\tarm\n' + totals)

    @staticmethod
    def native_out(m, traced=False):
        build = 'traced (-Pjoust.traces)' if traced else 'default'
        t = f'[aiken native {m}]'
        return (f"{t} build: {build}; 59 tests passed on the Aiken builds, 0 failed, 0 aborted, 0 skipped; 16 tests' evaluations paired with the JuLC run\n"
                f'{t} total: 5023 evaluations paired (838 accepted, 4185 refused; 3594 malformed values); refusals with equal whole trace lists'
                f' 4185 of 4185 (D12 refuse-more 0, I8 exceptions 0); mismatches 0\n')

    def run_m(self, m, traced=False, leg=None, native=None, drop=(), others=None, post=None, **kw):
        spec = check.MILESTONE_LEGS[m]
        with tempfile.TemporaryDirectory() as root:
            for part in ('leg', 'native'):
                task, classes = spec[part]
                d = Path(root) / 'julc-state-toolchain/build/test-results' / task
                d.mkdir(parents=True)
                for c in classes:
                    if c in drop:
                        continue
                    out = ''
                    if c == spec['leg'][1][0]:
                        out = self.leg_out(m, traced) if leg is None else leg
                    elif c == spec['native'][1][0]:
                        out = self.native_out(m, traced) if native is None else native
                    elif others and c in others:
                        out = others[c]
                    suite(d, 'state.toolchain.' + c, out=out, **({'tests': 3} | (kw.get(c) or {})))
                    if post:   # #262 r7 C356: the XML text itself altered (a character reference, say)
                        f = d / f'TEST-org.julclang.state.toolchain.{c}.xml'
                        f.write_text(post(f.read_text(encoding='utf-8')), encoding='utf-8')
            return check.check_milestone(root, m, traced)[0]

    def test_aRun_passes_inEitherBuild(self):
        for m in ('m3', 'm4'):
            for traced in (False, True):
                self.assertEqual([], self.run_m(m, traced), (m, traced))

    def test_aSkippedOrFailedOrMissingClass_fails(self):
        # An assumeTrue that fails is a skip: Gradle passes, the check must not.
        for m in ('m3', 'm4'):
            for part in ('leg', 'native'):
                for c in check.MILESTONE_LEGS[m][part][1]:
                    self.assertTrue(any('skipped' in p for p in self.run_m(m, **{c: {'skipped': 1}})), (m, c))
                    self.assertTrue(any('failed' in p for p in self.run_m(m, **{c: {'failures': 1}})), (m, c))
                    self.assertTrue(any('did not run' in p for p in self.run_m(m, drop=(c,))), (m, c))
                    self.assertTrue(any(c in p for p in self.run_m(m, **{c: {'tests': 0}})), (m, c))

    def test_aMissingSummary_fails(self):
        for m in ('m3', 'm4'):
            leg, native = self.leg_out(m), self.native_out(m)
            for line in leg.splitlines():
                if 'contexts on both validators' in line:
                    continue   # the rows: any one is enough, none is checked below
                self.assertTrue(self.run_m(m, leg=leg.replace(line + '\n', '')), (m, line))
            self.assertTrue(any('no context' in p for p in self.run_m(m, leg=''.join(x + '\n' for x in leg.splitlines() if 'contexts on both' not in x))))
            for line in native.splitlines():
                self.assertTrue(self.run_m(m, native=native.replace(line + '\n', '')), (m, line))
            # The other build's summary is no evidence for this one.
            self.assertTrue(any('traced build' in p for p in self.run_m(m, traced=True, leg=self.leg_out(m, False), native=self.native_out(m, True))))
            self.assertTrue(any('traced build' in p for p in self.run_m(m, traced=True, leg=self.leg_out(m, True), native=self.native_out(m, False))))

    def test_aMalformedOrFailingSummary_fails(self):
        for m in ('m3', 'm4'):
            leg, native = self.leg_out(m), self.native_out(m)
            bad_leg = [leg.replace('59 four-way tests passed, 0 failed, 0 aborted, 0 skipped', '59 four-way tests passed, 0 failed, 1 aborted, 0 skipped'),
                       leg.replace('59 four-way tests passed', '0 four-way tests passed'),
                       leg.replace('59 four-way tests passed, 0 failed', '59 four-way tests passed, 0 fail'),   # malformed
                       leg.replace('(untraced on both 13), mismatches 0', '(untraced on both 13), mismatches 2'),
                       leg.replace('Armory: 132 contexts', 'Armory: 0 contexts'),
                       leg.replace('0 untranslated', '3 untranslated'),
                       leg.replace('145237 edits:', '0 edits:'),
                       leg.replace('434 bases', '0 bases'),
                       leg.replace('145237 edits: 145147 paired', '145237 edits, 145147 paired'),   # malformed
                       leg + leg.splitlines()[0] + '\n',   # printed twice
                       leg + f'[aiken leg {m}]   RULE 8 GATE: something\n',
                       leg + f'[aiken leg {m}]   UNPAIRED PROBLEM: something\n',
                       leg + f'[aiken leg {m}]   MISMATCH something\n']
            bad_leg.append(leg.replace('0 accepted by Aiken alone', '1 accepted by Aiken alone') if m == 'm3' else leg.replace('; 0 problems', '; 1 problems'))
            bad_leg.append(leg.replace('145147 edited contexts', '0 edited contexts') if m == 'm3' else leg.replace('1200 of them inside MapClaims', '0 of them inside MapClaims'))
            for b in bad_leg:
                self.assertNotEqual(b, leg)
                self.assertTrue(self.run_m(m, leg=b), (m, b))
            bad_native = [native.replace('0 failed, 0 aborted, 0 skipped;', '0 failed, 0 aborted, 2 skipped;'),
                          native.replace('59 tests passed', '0 tests passed'),
                          native.replace("16 tests' evaluations", "0 tests' evaluations"),
                          native.replace('5023 evaluations paired', '0 evaluations paired'),
                          native.replace('; mismatches 0', '; mismatches 1'),
                          native.replace('; mismatches 0', ', mismatches 0'),   # malformed
                          native + f'[aiken native {m}]   FAILED something\n']
            for b in bad_native:
                self.assertNotEqual(b, native)
                self.assertTrue(self.run_m(m, native=b), (m, b))


    def test_aConflictingOrTruncatedSecondSummary_fails(self):
        # #262 C331: a candidate summary counts by its identifying prefix, before its format and build label are checked.
        for m in ('m3', 'm4'):
            for traced in (False, True):
                leg, native = self.leg_out(m, traced), self.native_out(m, traced)
                other_leg, other_native = self.leg_out(m, not traced), self.native_out(m, not traced)
                first = lambda out, word: next(x for x in out.splitlines() if word in x)
                bad_leg = [leg + first(other_leg, 'four-way tests passed').replace('0 failed', '1 failed') + '\n',   # the other build's
                           leg + first(leg, 'four-way tests passed')[:40] + '\n',   # truncated
                           leg + first(leg, f'RULE 8 {m}:')[:60] + '\n',
                           leg + first(leg, f'RULE 8 {m}:').replace(f'RULE 8 {m}:', 'RULE 8 m9:') + '\n',   # another leg's label
                           leg + first(leg, 'edited contexts')[:50] + '\n']
                bad_native = [native + first(other_native, 'tests passed on the Aiken builds') + '\n',
                              native + first(native, ' total: ')[:45] + '\n',   # a second, truncated native total
                              native + first(native, ' total: ').replace('; mismatches 0', '') + '\n']
                for b in bad_leg:
                    self.assertTrue(any('printed 2 times' in p for p in self.run_m(m, traced, leg=b)), (m, traced, b))
                for b in bad_native:
                    self.assertTrue(any('printed 2 times' in p for p in self.run_m(m, traced, native=b)), (m, traced, b))

    def test_aDuplicateOfEachRequiredSummary_fails(self):
        for m in ('m3', 'm4'):
            leg, native = self.leg_out(m), self.native_out(m)
            for line in leg.splitlines():
                if 'contexts on both validators' in line or ' UNTRANSLATED ' in line:
                    continue   # the rows; the skipped contexts (a duplicate is not expected: below)
                if BOTH_REFUSE in line:
                    # #262 r6 C352: a repeated diagnostic is one more than the both-refuse count.
                    self.assertTrue(any('diagnostics' in p for p in self.run_m(m, leg=leg + line + '\n')), (m, line))
                    continue
                if 'OFF-LEDGER CONTEXT PIN' in line:
                    # #262 r9: a repeated pin row is one more than the gate's pinned occurrences.
                    self.assertTrue(any('2 pin rows printed' in p for p in self.run_m(m, leg=leg + line + '\n')), (m, line))
                    continue
                self.assertTrue(any('printed 2 times' in p for p in self.run_m(m, leg=leg + line + '\n')), (m, line))
            for line in native.splitlines():
                self.assertTrue(any('printed 2 times' in p for p in self.run_m(m, native=native + line + '\n')), (m, line))

    def test_aRawUntranslatedOrCoverageDiagnostic_fails(self):
        for m in ('m3', 'm4'):
            leg = self.leg_out(m)
            for d in (f'[aiken leg {m}]     RAW UNTRANSLATED Shop SPEND #0 inputs: something\n',
                      f'[aiken leg {m}]   RAW UNTRANSLATED: Shop SPEND #0 inputs: something\n',
                      f'[aiken leg {m}]   RAW COVERAGE: rule 8: no edited context for the arm Bounds MINT #1\n',
                      f'[aiken leg {m}]   raw arm MISSING: Bounds MINT #1\n'):
                self.assertTrue(any('a problem line' in p for p in self.run_m(m, leg=leg + d)), (m, d))
        # The four-way contexts a leg skipped: exactly the pinned ones (M3's five certificates past Conway, none on M4).
        line = '[aiken leg {}]     UNTRANSLATED Shop [engine:junit-jupiter]/x: reason\n'
        for m in ('m3', 'm4'):
            self.assertTrue(any('not expected' in p for p in self.run_m(m, leg=self.leg_out(m) + line.format(m))), m)
        m3 = self.leg_out('m3')
        expected = check.EXPECTED_MILESTONE_UNTRANSLATED['m3']
        self.assertEqual(5, len(expected))
        for x in expected:   # each pinned one, missing
            self.assertTrue(any('not reported' in p for p in self.run_m('m3', leg=m3.replace(f'[aiken leg m3]     UNTRANSLATED {x}\n', ''))), x)
        # the same context with another reason (or tag) is not the pinned one
        self.assertTrue(any('not expected' in p for p in self.run_m('m3', leg=m3.replace('Constr 255 [', 'Constr 254 ['))))
        self.assertTrue(any('not expected' in p for p in self.run_m('m3', leg=m3 + f'[aiken leg m3]     UNTRANSLATED {expected[0]}\n')), 'twice')
        self.assertTrue(any('not expected' in p for p in self.run_m('m4', leg=self.leg_out('m4') + ''.join(
            f'[aiken leg m4]     UNTRANSLATED {x}\n' for x in check.EXPECTED_MILESTONE_UNTRANSLATED['m3']))))
        # The coverage report's own lines are no failure.
        ok = '[aiken leg m4] raw coverage: 64 expected arms of 11 contracts (from their descriptions), 64 covered, 0 excluded, 0 missing\n'
        self.assertEqual([], self.run_m('m4', leg=self.leg_out('m4') + ok + '[aiken leg m4]   raw arm Bounds MINT #1: 40 edits\n'))

    def test_c350_aTruncatedOrAlteredRule8Summary_fails(self):
        # #262 r5 C350 (Codex's probes and more): the RULE 8 line whole (its refuse-more count and class section too), the
        # totals line's candidates by "rule 8: <number> edited", M4's both-refuse line its own, the two summaries agreeing.
        for m in ('m3', 'm4'):
            for traced in (False, True):
                leg = self.leg_out(m, traced)
                rule8 = next(x for x in leg.splitlines() if f'RULE 8 {m}:' in x)
                totals = next(x for x in leg.splitlines() if ' edited contexts ' in x)
                off_line = next(x for x in leg.splitlines() if ' off-ledger contexts: ' in x)
                pin_row = next(x for x in leg.splitlines() if 'OFF-LEDGER CONTEXT PIN' in x)
                t = f'[aiken leg {m}]'
                bad = {
                    'a truncated second totals line': leg + f'{t} rule 8: 145147 edited\n',
                    'the totals truncated': leg.replace(totals, totals[:totals.index(' edited') + len(' edited')]),
                    'RULE 8 truncated after untranslated,': leg.replace(rule8, rule8[:rule8.index('untranslated,') + len('untranslated,')]),
                    'RULE 8 truncated after its off-ledger bases;': leg.replace(rule8, rule8[:rule8.index('bases;') + len('bases;')]),
                    # #262 r9: the off-ledger terms (since #253 r8's per-context off-ledger) are parts of the sum and required.
                    'RULE 8 without its off-ledger terms': leg.replace(rule8, rule8.replace(', 3 off-ledger contexts, 2 edits of off-ledger bases', '')),
                    'the off-ledger contexts not in the sum': leg.replace(rule8, rule8.replace('3 off-ledger contexts', '4 off-ledger contexts')),
                    # #262 r9: the off-ledger context gate's line, once, agreeing with RULE 8 and the pin rows.
                    'the off-ledger gate line missing': leg.replace(off_line + '\n', ''),
                    'the off-ledger gate line twice': leg + off_line + '\n',
                    'the off-ledger gate line truncated': leg.replace(off_line, off_line[:off_line.index(' pinned')]),
                    'the gate counting other off-ledger contexts': leg.replace(off_line, off_line.replace(': 3 evaluated', ': 4 evaluated')),
                    'the gate counting other edits of off-ledger bases': leg.replace(off_line, off_line.replace('; 2 edits of an', '; 1 edits of an')),
                    'a pin row not counted': leg.replace(off_line, off_line + '\n' + pin_row),
                    'a counted pin row missing': leg.replace('\n' + pin_row, ''),
                    'the off-ledger bases\' edits not in the sum': leg.replace(rule8, rule8.replace('2 edits of off-ledger bases', '1 edits of off-ledger bases')),
                    'RULE 8 with its refuse-more label replaced': leg.replace(rule8, rule8.replace('refuse-more 3289', 'XXX 3289')),
                    'RULE 8 without its class section': leg.replace(rule8, rule8[:rule8.index(' by class')]),
                    'the class section truncated': leg.replace(rule8, rule8[:-25]),
                    'the class section unclosed': leg.replace(rule8, rule8[:-1]),
                    'a malformed class entry': leg.replace(rule8, rule8.replace("typed decode=3065", "typed decode 3065")),
                    'the classes not summing to the count': leg.replace(rule8, rule8.replace('=3065', '=3064')),
                    'an empty class section beside a count': leg.replace(rule8, rule8.replace('{' + CLASSES + '}', '{}')),
                    'edits not the sum of their kinds': leg.replace(rule8, rule8.replace('145237 edits', '145233 edits')),
                    'the totals not the RULE 8 paired': leg.replace(totals, totals.replace('145147 edited', '145146 edited')),
                    'the totals refuse-more not the RULE 8 one': leg.replace(totals, totals.replace('3289 ', '3288 ')),
                    'an unknown rule 8 summary': leg + f'{t} rule 8: 12 contexts somewhere\n',
                    'trailing text after RULE 8': leg.replace(rule8, rule8 + ' extra'),
                }
                if m == 'm4':
                    both = next(x for x in leg.splitlines() if 'edits both refuse' in x)
                    bad['the both-refuse line truncated'] = leg.replace(both, both[:both.index('refuse') + len('refuse')])
                    bad['the both-refuse line missing'] = leg.replace(both + '\n', '')
                    bad['a second, truncated both-refuse line'] = leg + f'{t} rule 8: 2 edits\n'
                for what, b in bad.items():
                    self.assertNotEqual(b, leg, what)
                    self.assertTrue(self.run_m(m, traced, leg=b), (m, traced, what))
                self.assertEqual([], self.run_m(m, traced, leg=leg), (m, traced, 'the control'))
        # An empty class section with no refuse-more is well formed.
        leg = self.leg_out('m4')
        none = (leg.replace('refuse-more 3289 by class {' + CLASSES + '}', 'refuse-more 0 by class {}')
                .replace('; 3289 in a D12 refuse-more class', '; 0 in a D12 refuse-more class'))
        self.assertEqual([], self.run_m('m4', leg=none))

    def test_c351_theSkippedContexts_onlyFromTheFourWaySuite_underItsTag(self):
        # #262 r5 C351 (Codex's probe): an expected payload moved to the native suite, under another tag, bare or malformed
        # markers, and the parity suite's: each fails; the pinned five count only as the M3 four-way suite's own lines.
        m3 = self.leg_out('m3')
        x = check.EXPECTED_MILESTONE_UNTRANSLATED['m3'][0]
        line = f'[aiken leg m3]     UNTRANSLATED {x}\n'
        moved = m3.replace(line, '')
        for native_line in (f'[aiken native m4]     UNTRANSLATED {x}\n', f'[aiken native m3]     UNTRANSLATED {x}\n', line):
            p = self.run_m('m3', leg=moved, native=self.native_out('m3') + native_line)
            self.assertTrue(any('not the four-way suite' in q for q in p), native_line)
            self.assertTrue(any('not reported' in q for q in p), native_line)
        for bad in ('[aiken leg m3]     UNTRANSLATED\n', '[aiken leg m3]     UNTRANSLATED \n', 'UNTRANSLATED\n', f'UNTRANSLATED {x}\n',
                    f'[aiken leg m4]     UNTRANSLATED {x}\n', f'[aiken leg m3]UNTRANSLATED {x}\n', f'  [aiken parity] UNTRANSLATED {x}\n'):
            self.assertTrue(any('not the four-way suite' in q or 'not expected' in q for q in self.run_m('m3', leg=m3 + bad)), bad)
            self.assertTrue(any('not the four-way suite' in q or 'not expected' in q for q in self.run_m('m4', leg=self.leg_out('m4') + bad)), bad)
        # A pinned payload printed by the toolchain's parity suite of the same leg: not the four-way suite's.
        p = self.run_m('m3', leg=moved, others={'AikenToolchainM3ParityTest': line})
        self.assertTrue(any('not the four-way suite' in q for q in p) and any('not reported' in q for q in p), p)
        # The control: the five in the four-way suite alone.
        self.assertEqual([], self.run_m('m3', leg=m3))

    def test_c352_theRule8Summaries_contradictNoneOfEachOther(self):
        # #262 r6 C352 (Codex's probes and more): the M4 totals' arms the RULE 8 line's; distinct contexts some of the bases
        # (at least one); MapClaims, refuse-more and both-refuse edits some of the paired; the both-refuse count its
        # diagnostics', each a whole line of the M4 four-way suite.
        t = '[aiken leg m4]'
        for traced in (False, True):
            leg = self.leg_out('m4', traced)
            rule8 = next(x for x in leg.splitlines() if 'RULE 8 m4:' in x)
            totals = next(x for x in leg.splitlines() if ' edited contexts ' in x)
            both = next(x for x in leg.splitlines() if 'edits both refuse' in x)
            first = next(x for x in leg.splitlines() if BOTH_REFUSE in x)
            fewer_paired = (leg.replace(rule8, rule8.replace('145237 edits', '3090 edits').replace('145147 paired', '3000 paired'))
                            .replace(totals, totals.replace('145147 edited', '3000 edited')))
            bad = {
                'the totals arms not the RULE 8 ones (61 -> 60)': leg.replace(totals, totals.replace(' over 61 arms', ' over 60 arms')),
                'MapClaims above the paired edits': leg.replace(totals, totals.replace('1200 of them', '145148 of them')),
                'both-refuse above the paired edits': leg.replace(both, both.replace('rule 8: 2 edits', 'rule 8: 145148 edits')),
                'no distinct context': leg.replace(rule8, rule8.replace('(434 distinct', '(0 distinct')),
                'more distinct contexts than bases': leg.replace(rule8, rule8.replace('(434 distinct', '(435 distinct')),
                'no mutation run': leg.replace(rule8, rule8.replace('runs 1 per arm', 'runs 0 per arm')),
                'refuse-more above the paired edits': fewer_paired,
                'both-refuse 2 -> 1, the diagnostics kept': leg.replace(both, both.replace('rule 8: 2 edits', 'rule 8: 1 edits')),
                'a diagnostic removed': leg.replace(first + '\n', ''),
                'a third diagnostic': leg + f'{t}   {BOTH_REFUSE}Shop SPEND #0 [inputs 0]\n',
                'a diagnostic without its edit': leg.replace(first, f'{t}   {BOTH_REFUSE.rstrip()}'),
                'a diagnostic under another tag': leg.replace(first, first.replace(t, '[aiken leg m3]')),
            }
            for what, b in bad.items():
                self.assertNotEqual(b, leg, what)
                self.assertTrue(self.run_m('m4', traced, leg=b), (traced, what))
            # A diagnostic printed by another suite counts for nothing and fails.
            moved = leg.replace(first + '\n', '').replace(both, both.replace('rule 8: 2 edits', 'rule 8: 1 edits'))
            for other in ({'AikenToolchainM4ParityTest': first + '\n'},):
                self.assertTrue(any('both-refuse diagnostic' in q for q in self.run_m('m4', traced, leg=moved, others=other)), other)
            self.assertTrue(any('both-refuse diagnostic' in q for q in self.run_m('m4', traced, leg=moved, native=self.native_out('m4', traced) + first + '\n')))
            self.assertEqual([], self.run_m('m4', traced, leg=leg), (traced, 'the control'))
            # M3 prints no both-refuse diagnostic.
            self.assertTrue(any('both-refuse diagnostic' in q for q in self.run_m('m3', traced, leg=self.leg_out('m3', traced) + first.replace(t, '[aiken leg m3]') + '\n')))
            m3 = self.leg_out('m3', traced)
            rule8 = next(x for x in m3.splitlines() if 'RULE 8 m3:' in x)
            totals = next(x for x in m3.splitlines() if ' edited contexts ' in x)
            for what, b in {'m3: no distinct context': m3.replace(rule8, rule8.replace('(434 distinct', '(0 distinct')),
                            'm3: more distinct contexts than bases': m3.replace(rule8, rule8.replace('(434 distinct', '(435 distinct')),
                            'm3: no contract': m3.replace(totals, totals.replace(' of 12 contracts', ' of 0 contracts'))}.items():
                self.assertNotEqual(b, m3, what)
                self.assertTrue(self.run_m('m3', traced, leg=b), (traced, what))

    def test_c353_aTotalsCopy_withItsCountRemovedDisplacedOrSpacedOff_fails(self):
        # #262 r6 C353 (Codex's probes): a second totals line still a candidate when its count is removed, moved after
        # "edited contexts" or spaced off; so is a both-refuse copy on M4. Each is "printed 2 times".
        for m in ('m3', 'm4'):
            for traced in (False, True):
                leg = self.leg_out(m, traced)
                t = f'[aiken leg {m}]'
                totals = next(x for x in leg.splitlines() if ' edited contexts ' in x)
                rest = totals.split(' edited contexts', 1)[1]
                copies = [f'{t} rule 8: edited contexts{rest}', f'{t} rule 8: edited contexts 145147{rest}', f'{t} rule 8:  145147 edited contexts{rest}']
                if m == 'm4':
                    copies += [f'{t} rule 8: edits both refuse 2, the Aiken validator untraced at entry (D12 class 1/2 or 2)',
                               f'{t} rule 8:  2 edits both refuse, the Aiken validator untraced at entry (D12 class 1/2 or 2)']
                for c in copies:
                    p = self.run_m(m, traced, leg=leg + c + '\n')
                    self.assertTrue(any('printed 2 times' in q for q in p), (m, traced, c, p))
                    # Alone (the real one replaced), the copy is malformed.
                    real = totals if 'edited' in c else next(x for x in leg.splitlines() if 'edits both refuse' in x)
                    self.assertTrue(any('malformed' in q for q in self.run_m(m, traced, leg=leg.replace(real, c))), (m, traced, c))

    def test_c354_aClassEntryWithoutItsCount_cannotRunIntoTheNext(self):
        # #262 r6 C354 (Codex's probe): "D12 class 2: a creation, " before the first class, or between two; an empty name;
        # a class listed twice. The fixture's own class names keep their commas ("the spent input, carried into ...").
        for m in ('m3', 'm4'):
            for traced in (False, True):
                leg = self.leg_out(m, traced)
                rule8 = next(x for x in leg.splitlines() if f'RULE 8 {m}:' in x)
                second = CLASSES.split(', D12 class ')[1]
                bad = {
                    'an entry without its count before the first': rule8.replace('{D12 class ', '{D12 class 2: a creation, D12 class '),
                    'an entry without its count between two': rule8.replace(', D12 class ' + second, ', D12 class 2: a creation, D12 class ' + second),
                    'an entry without its count at the end': rule8.replace('=4}', '=4, D12 class 2: a creation}'),
                    'an empty class name': rule8.replace('=4}', '=4, D12 class 2: =1').replace('refuse-more 3289', 'refuse-more 3290'),
                    'a class listed twice': rule8.replace('=4}', '=2, D12 class 4: the Voting purpose\'s voter\'s vote=2}'),
                    'a trailing separator': rule8.replace('=4}', '=4, }'),
                }
                for what, b in bad.items():
                    self.assertNotEqual(b, rule8, what)
                    p = self.run_m(m, traced, leg=leg.replace(rule8, b))
                    self.assertTrue(any('class entry' in q or 'malformed' in q for q in p), (m, traced, what, p))
                self.assertIn(', carried into', rule8)
                self.assertEqual([], self.run_m(m, traced, leg=leg), (m, traced, 'the control'))
        self.assertEqual([4, 1], check.rule8_classes('D12 class 2: a, b=4, D12 class 1/2: c=1'))
        self.assertIsNone(check.rule8_classes('D12 class 2: a creation, D12 class 2: b=4'))

    def test_c356_everyScan_seesTheSameLines_whateverTheSeparator(self):
        # #262 r7 C356 (Codex's probe): "progress<sep>[aiken native mN]   FAILED UNTRANSLATED" appended to a suite's output,
        # the separator U+2028, U+0085, a CR (as the XML reference &#13;, which the parser keeps) or LF. The problem scan
        # and the UNTRANSLATED inventory must split it alike, so the FAILED line is reported, in every suite.
        for m in ('m3', 'm4'):
            for traced in (False, True):
                n = f'[aiken native {m}]'
                spec = check.MILESTONE_LEGS[m]
                for c in spec['leg'][1] + spec['native'][1]:
                    base = {'leg': self.leg_out(m, traced), 'native': self.native_out(m, traced)}
                    for sep in ('\n', '\u2028', '\u0085', 'CR'):
                        line = f'progress{"@CR@" if sep == "CR" else sep}{n}   FAILED UNTRANSLATED\n'
                        args = dict(base)
                        if c == spec['leg'][1][0]:
                            args['leg'] = base['leg'] + line
                        elif c == spec['native'][1][0]:
                            args['native'] = base['native'] + line
                        else:
                            args['others'] = {c: line}
                        post = (lambda x: x.replace('@CR@', '&#13;')) if sep == 'CR' else None
                        p = self.run_m(m, traced, post=post, **args)
                        self.assertTrue(any('a problem line' in q and 'FAILED UNTRANSLATED' in q for q in p), (m, traced, c, repr(sep), p))
                self.assertEqual([], self.run_m(m, traced), (m, traced, 'the control'))

    def test_c359_aSplitContractRow_failsAsAMalformedCandidate(self):
        # #262 r8 C359 (Codex's probe and more): a failing row (mismatches 1) split by U+2028, U+2029, U+0085, &#13; or LF,
        # after "92 refused;" (the probe) and at other places: after the tag, inside the name, before and inside
        # "contexts on both validators", inside the count, before "mismatches". The fragments must not drop out of the
        # rows while the other row stays valid: each candidate fragment fails, and a non-LF boundary fails anyway.
        for m in ('m3', 'm4'):
            for traced in (False, True):
                leg = self.leg_out(m, traced)
                t = f'[aiken leg {m}]'
                row = next(x for x in leg.splitlines() if 'Ledger: ' in x)
                bad = row.replace('mismatches 0', 'mismatches 1')
                self.assertTrue(any('mismatches on the Aiken leg' in q for q in self.run_m(m, traced, leg=leg.replace(row, bad))))
                cuts = [bad.index('refused;') + len('refused;'), len(t), bad.index('Ledger') + 3, bad.index(' contexts'),
                        bad.index('on both'), bad.index('both validators') + 4, bad.index('251') + 1, bad.index(', mismatches')]
                for sep in ('\u2028', '\u2029', '\u0085', 'CR', '\n'):
                    for i in cuts:
                        b = bad[:i] + ('@CR@' if sep == 'CR' else sep) + (bad[i + 1:] if bad[i] == ' ' else bad[i:])
                        post = (lambda x: x.replace('@CR@', '&#13;')) if sep == 'CR' else None
                        p = self.run_m(m, traced, leg=leg.replace(row, b), post=post)
                        self.assertTrue(any('malformed contract row' in q for q in p), (m, traced, repr(sep), i, p))
                        if sep != '\n':
                            self.assertTrue(any('a line boundary other than LF' in q for q in p), (m, traced, repr(sep), i, p))
                # A non-LF boundary fails in a passing line too, in every suite.
                for c in check.MILESTONE_LEGS[m]['leg'][1] + check.MILESTONE_LEGS[m]['native'][1]:
                    line = f'{t} something\u2028else\n'
                    args = ({'leg': leg + line} if c == check.MILESTONE_LEGS[m]['leg'][1][0] else
                            {'native': self.native_out(m, traced) + line} if c == check.MILESTONE_LEGS[m]['native'][1][0] else {'others': {c: line}})
                    self.assertTrue(any('a line boundary other than LF' in q and c in q for q in self.run_m(m, traced, **args)), (m, traced, c))
                # An unknown "<name>:" line under the tag fails; the known kinds pass.
                self.assertTrue(any('malformed contract row' in q for q in self.run_m(m, traced, leg=leg + f'{t}   Armory: 12 contexts somewhere\n')))
                known = (f'{t}   JscV2M3MatrixTest: 12 passed, 0 failed, 0 aborted, 0 skipped\n'
                         f'{t} observations: Observations[started=1441, completed=1441, failed=0]\n'
                         f'{t}   Steward: 2 contexts the leg cannot translate (compared by the native pass only):\n')
                self.assertEqual([], self.run_m(m, traced, leg=leg + known), (m, traced, 'the known kinds'))

    def test_c355_rawUntranslated_failsInEverySuite_andNoPayloadHidesALine(self):
        # #262 r6 C355 (Codex's probes): a plain UNTRANSLATED line whose payload names RAW UNTRANSLATED is inventoried (and
        # fails); a problem line in the toolchain parity suite fails like one in the four-way or the native suite.
        for m in ('m3', 'm4'):
            for traced in (False, True):
                t, n = f'[aiken leg {m}]', f'[aiken native {m}]'
                parity = check.MILESTONE_LEGS[m]['leg'][1][1]
                p = self.run_m(m, traced, native=self.native_out(m, traced) + f'{n} UNTRANSLATED RAW UNTRANSLATED\n')
                self.assertTrue(any('not the four-way suite' in q for q in p), (m, traced, p))
                p = self.run_m(m, traced, leg=self.leg_out(m, traced) + f'{t}     UNTRANSLATED Counter SPEND #0 RAW UNTRANSLATED\n')
                self.assertTrue(any('not expected' in q for q in p), (m, traced, p))
                for line in (f'{t}   RAW UNTRANSLATED Counter SPEND #0 [inputs 0]', f'{t}   RAW PROBLEM: Counter SPEND #0',
                             f'{n}   RAW UNTRANSLATED Counter SPEND #0 [inputs 0]'):
                    p = self.run_m(m, traced, others={parity: line + '\n'})
                    self.assertTrue(any('a problem line' in q and parity in q for q in p), (m, traced, line, p))
                self.assertEqual([], self.run_m(m, traced, others={parity: f'{t} toolchain: 12 contracts, the same bytes\n'}), (m, traced))


class M4MutantsTest(unittest.TestCase):
    """#262 r12 (ADR-0026 D10 on M4): --m4-mutants, the run of :examples:dsl-aiken:aikenMutantsM4."""
    ROWS = ''.join(f'[aiken mutants] M4 row {c}: 30 mutants, 28 killed (20 by a verdict, 8 by a trace, 0 by a unit test), 2 equivalent,'
                   ' 0 of an exempt kind, 0 did not compile\n' for c in check.M4_RUN_CONTRACTS) \
        + '[aiken mutants] M4 row bigmap.ak: 40 mutants, 40 killed (30 by a verdict, 6 by a trace, 4 by a unit test), 0 equivalent,' \
          ' 0 of an exempt kind, 0 did not compile\n'
    SCOPE = "[aiken mutants] scope: M4, 12 contracts (12 on the toolchain's four-way tests), 1 support modules (bigmap in full; 3 cited mutants of the M1/M2 modules)\n"
    INVENTORY = '[aiken mutants] 370 mutants: 280 validator checks, 40 support-library checks, 50 transition requires (traced validators, -t compact)\n'
    BASE = '[aiken mutants] four-way scenarios (toolchain), unmutated: ' + ', '.join(f'{c} 4 tests/90 evaluations' for c in check.M4_RUN_CONTRACTS) + '\n'
    SUMMARY = '[aiken mutants] 370 mutants, 348 killed, 22 survived (22 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only,' \
              ' 0 unexplained), 0 did not compile, 0 broken runs\n' \
              '[aiken mutants] baseline untranslated: 0 contexts skipped in the unmutated run (retarget refuses them)\n' \
              '[aiken mutants] untranslated: 0 contexts skipped in the baseline and mutant runs (retarget refuses them)\n' \
              '[aiken mutants] non-injective bases: 0 contexts skipped in the mutant runs (C338: no rule-8 base; never a broken run)\n' \
              '[aiken mutants] D10: 300 killed by a verdict, 44 by a trace class alone (I8), 4 by a support-library unit test alone' \
              ' (F21 boundary); 2 group mutants, 2 killed by a verdict\n'

    # #262 r12 (ruling 1): the unmutated scripts' hashes, and two identities (a MapVotes point and a bigmap point, identical in
    # both builds); #262 r13 (V718): both on the reviewed list (LISTED, written as d10-m4-identities.tsv).
    H = dict((c, f'{i + 1:02x}' * 28) for i, c in enumerate(check.M4_RUN_CONTRACTS))
    S = dict((c, f'{i + 0x41:02x}' * 28) for i, c in enumerate(check.M4_RUN_CONTRACTS))
    UNMUTATED = ''.join(f'[aiken mutants] unmutated script {c}: compact {h} silent {u}\n'
                        for c, h, u in zip(check.M4_RUN_CONTRACTS, H.values(), S.values()))
    POINT = 'MapVotes purpose:CERTIFY check:allowed'
    IDENTITY = (f"[aiken mutants] not made: identical script {H['MapVotes']}: MapVotes {POINT}\tMapVotes compact {H['MapVotes']}"
                f" unmutated {H['MapVotes']} silent {S['MapVotes']} unmutated {S['MapVotes']}\n")
    LIB_POINT = 'bigmap.get: if entry_present(e) { -> if True {'
    LIB_CONTRACTS = [c for c in check.M4_RUN_CONTRACTS if c != 'Shop']

    @classmethod
    def lib_identity(cls, contracts=None, point=None):
        cs = cls.LIB_CONTRACTS if contracts is None else contracts
        return (f"[aiken mutants] not made: identical script {'+'.join(cls.H[c] for c in cs)}: bigmap.ak {point or cls.LIB_POINT}"
                + ''.join(f"\t{c} compact {cls.H[c]} unmutated {cls.H[c]} silent {cls.S[c]} unmutated {cls.S[c]}" for c in cs) + '\n')

    COUNT = '[aiken mutants] 2 identical scripts, not counted as mutants (#262 r12)\n'

    @classmethod
    def listed(cls, extra=''):
        return ('# the reviewed identity points\n'
                f"{cls.POINT}\tMapVotes\tMapVotes\tregister is the literal True\n"
                f"{cls.LIB_POINT}\tbigmap.ak\t{','.join(cls.LIB_CONTRACTS)}\tno validator calls bigmap.get\n" + extra)

    def out(self):
        return (self.SCOPE + self.UNMUTATED + self.INVENTORY + self.BASE + self.SUMMARY + self.IDENTITY + self.lib_identity()
                + self.COUNT + self.ROWS)

    def test_an_identity_line_is_accepted_and_reported(self):
        problems, summary = self.run_with()
        self.assertEqual([], problems)
        self.assertIn('2 identical scripts not counted', summary)

    # #262 r13 (V718): the reviewed list pins the identity set.
    def test_an_identity_not_on_the_reviewed_list_fails(self):
        # Fable's neutered operator: a mutation of `continues` that changes nothing would be an unlisted identity.
        point = 'Points spend:Award continues:in'
        neutered = (f"[aiken mutants] not made: identical script {self.H['Points']}: Points {point}\tPoints compact {self.H['Points']}"
                    f" unmutated {self.H['Points']} silent {self.S['Points']} unmutated {self.S['Points']}\n")
        out = self.out().replace(self.COUNT, neutered + self.COUNT.replace('2 identical', '3 identical'))
        problems, _ = self.run_with(out=out)
        self.assertTrue(any(f'{point} is an identity not on the reviewed list' in p for p in problems), problems)

    def test_a_listed_identity_the_run_did_not_report_fails(self):
        out = self.out().replace(self.IDENTITY, '').replace(self.COUNT, self.COUNT.replace('2 identical', '1 identical'))
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('listed identities the run did not report' in p and self.POINT in p for p in problems), problems)

    def test_a_malformed_identity_list_fails(self):
        problems, _ = self.run_with(identities=self.listed(f"{self.POINT}\tMapVotes\tMapVotes\ttwice\n"))
        self.assertTrue(any('listed twice' in p for p in problems), problems)
        problems, _ = self.run_with(identities=self.listed("Points spend:X ok\tPoints\n"))
        self.assertTrue(any('not point, row, contracts and reason' in p for p in problems), problems)
        problems, _ = self.run_with(identities=None)
        self.assertTrue(any('no identity list' in p for p in problems), problems)

    # #262 r13 (C406): Codex's altered reports, each accepted by r12's checker.
    def test_an_identity_over_fewer_contracts_than_listed_fails(self):
        out = self.out().replace(self.lib_identity(), self.lib_identity(['Points']))
        problems, _ = self.run_with(out=out)
        self.assertTrue(any(f'the identity of {self.LIB_POINT} is over' in p and 'listed over' in p for p in problems), problems)

    def test_an_identity_repeating_one_contracts_evidence_fails(self):
        out = self.out().replace(self.lib_identity(), self.lib_identity(['Points'] * len(self.LIB_CONTRACTS)))
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('names a contract twice' in p for p in problems), problems)

    def test_an_identity_of_a_fictitious_point_fails(self):
        fake = 'MapVotes purpose:FAKE check:FAKE'
        problems, _ = self.run_with(out=self.out().replace(self.POINT, fake))
        self.assertTrue(any(f'{fake} is an identity not on the reviewed list' in p for p in problems), problems)

    def test_an_identity_renamed_to_a_point_that_ran_by_a_unit_test_fails(self):
        ran = 'bigmap.commit: expect after.root == root'
        out = self.out().replace(self.lib_identity(), self.lib_identity(point=ran)) \
            + f'[aiken mutants]   outcome boundary: {ran} by commit_refuses_a_map_of_another_root\n'
        problems, _ = self.run_with(out=out)
        self.assertTrue(any(f'{ran} is both an identity and a mutant run' in p for p in problems), problems)
        self.assertTrue(any(f'{ran} is an identity not on the reviewed list' in p for p in problems), problems)

    def test_a_second_unmutated_declaration_fails(self):
        first = f"[aiken mutants] unmutated script MapVotes: compact {'9a' * 28} silent {'9b' * 28}\n"
        problems, _ = self.run_with(out=first + self.out())
        self.assertTrue(any('the unmutated script line of MapVotes twice' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out() + f"[aiken mutants] unmutated script Nowhere: compact {'9a' * 28} silent {'9b' * 28}\n")
        self.assertTrue(any('outside the run' in p for p in problems), problems)

    def test_every_outcome_format_counts_as_a_run(self):
        for line in (f'[aiken mutants]   outcome verdict: {self.POINT} on MapVotes\n',
                     f'[aiken mutants]   outcome verdict: {self.POINT} on MapVotes; members confirmed 2 of 2\n',
                     f'[aiken mutants]   outcome trace: {self.POINT} on MapVotes (trace) [x]\n',
                     f'[aiken mutants]   outcome boundary: {self.POINT} by some_test\n',
                     f'[aiken mutants]   outcome survived: {self.POINT}\n'):
            problems, _ = self.run_with(out=self.out() + line)
            self.assertTrue(any('both an identity and a mutant run' in p for p in problems), (line, problems))

    # #262 r13 (C410): exactly one D10 summary, with the M4 groups run.
    def test_a_second_d10_summary_fails(self):
        second = ('[aiken mutants] D10: 300 killed by a verdict, 44 by a trace class alone (I8), 4 by a support-library unit test alone'
                  ' (F21 boundary); 2 group mutants, 1 killed by a verdict\n')
        problems, _ = self.run_with(out=self.out() + second)
        self.assertTrue(any('2 D10 lines, not one' in p for p in problems), problems)

    def test_a_d10_summary_with_no_group_fails(self):
        out = self.out().replace('2 group mutants, 2 killed by a verdict', '0 group mutants, 0 killed by a verdict')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('reports no group mutant' in p for p in problems), problems)

    def test_an_identity_line_whose_script_differs_fails(self):
        other = '9a' * 28
        bad = self.IDENTITY.replace(f"MapVotes compact {self.H['MapVotes']}", f"MapVotes compact {other}") \
            .replace(f"identical script {self.H['MapVotes']}", f"identical script {other}")
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any('its script on MapVotes differs' in p for p in problems), problems)
        bad = self.IDENTITY.replace(f"silent {self.S['MapVotes']} unmutated", f"silent {other} unmutated")
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any('its script on MapVotes differs' in p for p in problems), problems)

    def test_an_identity_line_not_backed_by_the_runs_unmutated_hashes_fails(self):
        other = '9a' * 28
        bad = self.IDENTITY.replace(self.H['MapVotes'], other)
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any("are not the run's" in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out().replace(f"[aiken mutants] unmutated script MapVotes: compact {self.H['MapVotes']} silent {self.S['MapVotes']}\n", ''))
        self.assertTrue(any('MapVotes has no unmutated script line' in p for p in problems), problems)

    def test_a_malformed_identity_line_fails(self):
        for bad in (f"[aiken mutants] not made: identical script {self.H['MapVotes']}: MapVotes {self.POINT}\n",   # no hashes
                    self.IDENTITY.replace(' unmutated ', ' original ', 1),
                    self.IDENTITY.replace(f"compact {self.H['MapVotes']}", 'compact xyz')):
            problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
            self.assertTrue(any('malformed identity' in p for p in problems), (bad, problems))

    def test_an_identity_line_of_an_unknown_point_fails(self):
        bad = self.IDENTITY.replace(f': MapVotes {self.POINT}', f': Nowhere Nowhere spend:X ok')
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any('names no row of the run' in p for p in problems), problems)
        bad = self.IDENTITY.replace(f': MapVotes {self.POINT}', ': MapVotes Shop spend:Buy ok')
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any('names no point of its row MapVotes' in p for p in problems), problems)
        bad = self.IDENTITY.replace(f'\tMapVotes compact', '\tShop compact').replace(self.H['MapVotes'], self.H['Shop']) \
            .replace(self.S['MapVotes'], self.S['Shop'])
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, bad))
        self.assertTrue(any('not its contract alone' in p for p in problems), problems)

    def test_an_identity_that_also_ran_or_repeats_fails(self):
        problems, _ = self.run_with(out=self.out() + f'[aiken mutants]   outcome verdict: {self.POINT} on MapVotes\n')
        self.assertTrue(any('both an identity and a mutant run' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out().replace(self.IDENTITY, self.IDENTITY * 2).replace(self.COUNT, self.COUNT.replace('2 identical', '3 identical')))
        self.assertTrue(any('twice' in p for p in problems), problems)

    def test_the_identity_count_must_match(self):
        problems, _ = self.run_with(out=self.out().replace(self.COUNT, self.COUNT.replace('2 identical', '1 identical')))
        self.assertTrue(any('1 identical scripts counted, 2 identity lines' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out().replace(self.COUNT, ''))
        self.assertTrue(any('0 identity count lines' in p for p in problems), problems)

    def run_with(self, out=None, case='ran', extra=None, tests=None, identities=''):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / check.M4_RESULTS
            d.mkdir(parents=True)
            if identities is not None:
                listed = Path(root) / check.M4_IDENTITIES
                listed.parent.mkdir(parents=True, exist_ok=True)
                listed.write_text(identities or self.listed())
            text = self.out() if out is None else out
            suite(d, 'state.examples.dsl.AikenMutationTest', out=text, cases={'everyAikenCheckIsKilledBySomeScenario()': case})
            if extra:
                suite(d, extra, out='')
            return check.check_m4_mutants(root)

    def test_a_clean_run_passes(self):
        problems, summary = self.run_with()
        self.assertEqual([], problems)
        self.assertIn('M4 mutants (traced)', summary)

    def test_no_report_fails(self):
        with tempfile.TemporaryDirectory() as root:
            problems, _ = check.check_m4_mutants(root)
        self.assertTrue(any('no report' in p for p in problems), problems)

    def test_the_case_failed_or_skipped_fails(self):
        for case in ('failed', 'skipped'):
            problems, _ = self.run_with(case=case)
            self.assertTrue(any('did not run and pass' in p for p in problems), problems)

    def test_another_class_in_the_report_fails(self):
        problems, _ = self.run_with(extra='state.examples.dsl.AikenParityTest')
        self.assertTrue(any('other classes' in p for p in problems), problems)

    def test_another_scope_fails(self):
        problems, _ = self.run_with(out=self.out().replace(self.SCOPE, '[aiken mutants] scope: M1+M2, 40 contracts\n'))
        self.assertTrue(any('M4 scope did not run alone' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out().replace("12 on the toolchain's", "11 on the toolchain's"))
        self.assertTrue(any('expected 12, 12 and 1' in p for p in problems), problems)

    def test_the_traced_build_is_required(self):
        problems, _ = self.run_with(out=self.out().replace(' (traced validators, -t compact)', ''))
        self.assertTrue(any('not the traced build' in p for p in problems), problems)

    def test_main_refuses_m4_mutants_without_traced(self):
        # #262 r12: the traced run is M4's D10 gate; a default-mode check is refused before any report is read.
        import contextlib, io
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / check.M4_RESULTS
            d.mkdir(parents=True)
            suite(d, 'state.examples.dsl.AikenMutationTest', out=self.out(), cases={'everyAikenCheckIsKilledBySomeScenario()': 'ran'})
            listed = Path(root) / check.M4_IDENTITIES
            listed.parent.mkdir(parents=True, exist_ok=True)
            listed.write_text(self.listed())
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                self.assertEqual(1, check.main(['--m4-mutants', '--root', root]))
            self.assertIn('--m4-mutants needs --traced', buf.getvalue())
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, check.main(['--m4-mutants', '--traced', '--root', root]))

    def test_zero_mutants_fails(self):
        out = self.out().replace('370 mutants, 348 killed, 22 survived (22 equivalent', '0 mutants, 0 killed, 0 survived (0 equivalent')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('no mutant' in p for p in problems), problems)

    def test_an_unexplained_survivor_fails(self):
        out = self.out().replace('348 killed, 22 survived (22 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only, 0 unexplained)',
                                 '347 killed, 23 survived (22 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only, 1 unexplained)')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('not listed as equivalent' in p for p in problems), problems)

    def test_an_uncompilable_mutant_fails(self):
        out = self.out().replace('348 killed, 22 survived (22 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only, 0 unexplained), 0 did not compile',
                                 '347 killed, 22 survived (22 equivalent, 0 deferred to aikenLegM3NativeTest as pinned M3-only, 0 unexplained), 1 did not compile')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('1 did not compile' in p for p in problems), problems)

    def test_a_broken_run_fails(self):
        problems, _ = self.run_with(out=self.out().replace('0 broken runs', '2 broken runs'))
        self.assertTrue(any('2 broken runs' in p for p in problems), problems)

    def test_a_d10_problem_fails(self):
        problems, _ = self.run_with(out=self.out() + 'D10 PROBLEM: a stale equivalent: Points spend:Award signed:admin\n')
        self.assertTrue(any('a stale equivalent' in p for p in problems), problems)

    def test_a_group_not_killed_by_a_verdict_fails(self):
        problems, _ = self.run_with(out=self.out().replace('2 group mutants, 2 killed', '2 group mutants, 1 killed'))
        self.assertTrue(any('group mutants not killed by a verdict' in p for p in problems), problems)

    def test_the_d10_line_missing_fails(self):
        out = ''.join(l + '\n' for l in self.out().splitlines() if 'D10:' not in l)
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('D10 line is missing' in p for p in problems), problems)

    def test_an_untranslated_context_fails(self):
        problems, _ = self.run_with(out=self.out().replace('baseline untranslated: 0', 'baseline untranslated: 3'))
        self.assertTrue(any('could not compare' in p for p in problems), problems)

    def test_a_contract_the_baseline_did_not_reach_fails(self):
        problems, _ = self.run_with(out=self.out().replace('Armory 4 tests/90 evaluations', 'Armory 4 tests/0 evaluations'))
        self.assertTrue(any("no four-way test or evaluation" in p and 'Armory' in p for p in problems), problems)

    def test_rows(self):
        out = ''.join(l + '\n' for l in self.out().splitlines() if 'M4 row Safes:' not in l)
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('no row for Safes' in p for p in problems), problems)
        out = self.out().replace('M4 row bigmap.ak: 40 mutants, 40 killed (30 by a verdict, 6 by a trace, 4 by a unit test), 0 equivalent',
                                 'M4 row bigmap.ak: 40 mutants, 39 killed (30 by a verdict, 5 by a trace, 4 by a unit test), 0 equivalent')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('bigmap.ak: 1 of 40 mutants neither killed nor listed equivalent' in p for p in problems), problems)
        out = self.out().replace('M4 row bigmap.ak: 40 mutants, 40 killed (30 by a verdict, 6 by a trace, 4 by a unit test), 0 equivalent,'
                                 ' 0 of an exempt kind, 0 did not compile',
                                 'M4 row bigmap.ak: 0 mutants, 0 killed (0 by a verdict, 0 by a trace, 0 by a unit test), 0 equivalent,'
                                 ' 0 of an exempt kind, 0 did not compile')
        problems, _ = self.run_with(out=out)
        self.assertTrue(any('bigmap.ak: no mutant' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out() + self.ROWS.splitlines()[0] + '\n')
        self.assertTrue(any('the row of Points twice' in p for p in problems), problems)
        problems, _ = self.run_with(out=self.out().replace('M4 row Shop:', 'M4 row Vault:'))
        self.assertTrue(any('rows outside M4' in p for p in problems) and any('no row for Shop' in p for p in problems), problems)
        # A cited mutant of an M1/M2 module has its module's row, held to the same rule.
        cited = '[aiken mutants] M4 row payout.ak: 1 mutants, 1 killed (1 by a verdict, 0 by a trace, 0 by a unit test), 0 equivalent,' \
                ' 0 of an exempt kind, 0 did not compile\n'
        problems, _ = self.run_with(out=self.out() + cited)
        self.assertEqual([], problems)
        problems, _ = self.run_with(out=self.out() + cited.replace('1 killed (1 by a verdict', '0 killed (0 by a verdict'))
        self.assertTrue(any('payout.ak: 1 of 1 mutants neither killed' in p for p in problems), problems)

    def test_main_dispatches(self):
        with tempfile.TemporaryDirectory() as root:
            self.assertEqual(1, check.main(['--m4-mutants', '--traced', '--root', root]))


if __name__ == '__main__':
    unittest.main()
