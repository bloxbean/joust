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


RULE9 = '[aiken parity] rule 9: 49 reader sites, 49 allow-list entries, 0 problems\n'
UNTRANSLATED = '[aiken parity] untranslated: 0 contexts skipped (retarget refuses them)\n'
SKIP = ' Branches | BranchesTest#spend | spend Branches.take | not retargeted: malformed: a credential of another shape | run 7\n'
# #253 r7 C338 (b'): the contexts no rule-8 base, on their own line (none pinned in the default fixture).
NON_INJECTIVE = '[aiken parity] non-injective bases: 0 jointly accepted contexts no rule-8 base (C338: no edit, never evaluated, no coverage)\n'
LEGS = LEGS + raw('parity') + RULE9 + UNTRANSLATED + NON_INJECTIVE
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

    def run_with(self, overrides=None, traced=False, mutants=True, out=LEGS + MUTANTS + SITES, m2=False, m1=False, ni_pins=''):
        with tempfile.TemporaryDirectory() as root:
            d = Path(root) / 'examples/dsl-aiken/build/test-results/test'
            d.mkdir(parents=True)
            for name in check.NEED:
                kw = (overrides or {}).get(name, {} if name != 'AikenMutationTest' else {'cases': self.MUTATION_CASES})
                if kw is None:
                    continue
                suite(d, 'state.examples.dsl.' + name if name == 'AikenMutationTest' else name, out=out if name == 'AikenParityTest' else '', **kw)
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
        self.assertTrue(any('rule 9' in p for p in self.run_with(out=LEGS.replace(RULE9, '') + MUTANTS)))
        self.assertTrue(any('rule 9' in p for p in self.run_with(out=LEGS.replace(RULE9, RULE9.replace('0 problems', '2 problems')) + MUTANTS)))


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
            ' backend; 360 contexts on both validators (123 accepted, 237 refused by the Aiken validator); ill-typed vectors 2856,'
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


if __name__ == '__main__':
    unittest.main()
