#!/usr/bin/env python3
"""ADR-0026 D10, no silent skip (#234 review D3, D7): after `:examples:dsl-aiken:test` in the aiken job, every parity
class ran, none failed or was skipped (but the mutants in a run that leaves them out), and the Aiken legs evaluated a
non-zero number of transactions with no mismatch. With --traced, refusals were compared by trace class too.

    check-aiken-parity.py [--traced] [--no-mutants]
"""
import glob
import re
import sys
import xml.etree.ElementTree as ET

traced = '--traced' in sys.argv
mutants = '--no-mutants' not in sys.argv
NEED = {'AikenParityTest', 'AikenHashFixtureTest', 'AikenMutationTest', 'M1VectorsAikenTest', 'M1RefusalsAikenTest', 'ProbeAikenTest', 'Dsl2AikenTest',
        'GuardsAikenTest', 'VaultAikenTest', 'EscrowAikenTest', 'VaultDescriptionAikenTest', 'EscrowDescriptionAikenTest'}

tests = failed = 0
classes, skipped, out = set(), [], ''
for f in glob.glob('examples/dsl-aiken/build/test-results/test/*.xml'):
    root = ET.parse(f).getroot()
    name = root.get('name').rsplit('.', 1)[-1]
    classes.add(name)
    tests += int(root.get('tests'))
    failed += int(root.get('failures')) + int(root.get('errors'))
    for case in root.iter('testcase'):
        if case.find('skipped') is not None and not (name == 'AikenMutationTest' and not mutants):
            skipped.append(f"{name}.{case.get('name')}")
    out += ''.join(e.text or '' for e in root.iter('system-out'))

total = re.search(r'total\s+(\d+), mismatches (\d+)', out)
legs, mismatches = (int(total.group(1)), int(total.group(2))) if total else (0, -1)
compared = sum(int(n) for n in re.findall(r'(\d+) trace classes compared', out))
mutation = re.search(r'\[aiken mutants\] (\d+) mutants, (\d+) killed, (\d+) survived \((\d+) equivalent\)', out)
print(f"examples:dsl-aiken: {tests} tests, {failed} failed, {len(skipped)} skipped; Aiken legs: {legs} evaluations on both"
      f" validators, {mismatches} mismatches; {compared} trace classes compared"
      + (f"; mutants: {mutation.group(1)}, {mutation.group(2)} killed, {mutation.group(3)} survived ({mutation.group(4)} equivalent)"
         if mutation else ''))
problems = []
if tests == 0 or failed:
    problems.append(f"{failed} failed of {tests}")
if skipped:
    problems.append(f"skipped: {skipped}")
if not NEED <= classes:
    problems.append(f"did not run: {sorted(NEED - classes)}")
if legs == 0 or mismatches != 0:
    problems.append(f"Aiken legs: {legs} evaluations, {mismatches} mismatches")
if traced and compared == 0:
    problems.append("no trace class compared (-Pjoust.traces)")
if mutants and not mutation:
    problems.append("the mutation summary is missing")
if problems:
    print("::error::examples:dsl-aiken: " + "; ".join(problems))
    sys.exit(1)
