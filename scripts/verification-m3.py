#!/usr/bin/env python3
"""Run the ADR-0025 Reset experiment with a local JuLC installDist and pinned local Lean/Z3."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('julc', type=Path)
parser.add_argument('--timeout', type=int, default=600, help='wall time in seconds per backend run')
parser.add_argument('--packages', type=Path, help='optional warmed Lake packages directory to copy')
parser.add_argument('--example', choices=['Counter', 'Counter2'])
args = parser.parse_args()
cli = args.julc.resolve()
if args.timeout < 1:
    parser.error('--timeout must be positive')
out = root / 'build/verification-m3'
out.mkdir(parents=True, exist_ok=True)
api = root / 'julc-state-api/build/generated/julc-state/onchain-sources/META-INF/plutus-sources/org'


# Reviewed schema-1 guarantee hashes differ because the compiler nominal IDs differ.
guarantees = {
    'Counter': '0e896c6c14d59bf6fb1328ab44024a8e50a7e427cd6575963665dc072ff7ec84',
    'Counter2': 'e8e1b252b4bddce665b328a6139d614cd428a9a08dc123c2bfd00423509bb864',
}
dependencies = {
    'Lean-blaster': '083bae7971414d894b56b5bbf4108c63e17bc42a',
    'PlutusCoreBlaster': '7cf5a78c54b9694ef093bf49edb5d3799b2a49c9',
    'CardanoLedgerApiBlaster': '5dab3c43f042b8735b6d067223baaa8d32ed28a1',
}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def pilot(module, name):
    project = root / 'examples' / module
    generated = project / 'build/generated/sources'
    sources = project / 'src/main/java' if module == 'counter' else generated / 'jsc/java/main'
    package = Path('org/julclang/state/examples') / module
    state = '.'.join((*package.parts, name, 'State'))
    if module == 'dsl':
        jsc = project / 'src/main/jsc' / package / (name + '.jsc')
        ir = json.loads((sources / package / (name + '.ir.json')).read_text())
        if digest(jsc) != ir['sourceSha256']:
            raise ValueError('Counter2 build is stale. Rebuild :examples:dsl:classes')
    target = name + 'Validator'
    script = json.loads((project / 'build/classes/java/main/META-INF/plutus' / package /
                         (target + '.plutus.json')).read_text())
    work = Path(tempfile.mkdtemp(prefix=name + '-', dir=out))
    print(name, script['hash'], work, flush=True)
    (work / 'julc.toml').write_text(f'[project]\nname = "{module}"\nversion = "0.1.0"\ncompiler = "workspace"\n')
    shutil.copytree(api, work / 'src/org')
    for path, file in [(sources, name), (generated / 'annotationProcessor/java/main', target)]:
        shutil.copy(path / package / (file + '.java'), work / 'src')
    expected = work / 'deployment.hex'
    expected.write_text(script['cborHex'] + '\n')
    common = [work, '--validator', target, '--purpose', 'spending', '--include-type', state,
              '--expected-cbor', expected]
    model = work / 'PilotModel.java'
    spec = work / 'ResetOwner.java'
    classes = work / 'classes'
    shutil.copy(root / 'docs/research/formal-verification/ResetOwnerM3.java.template', spec)
    subprocess.run([cli, 'verify', 'dsl-init', *common, '--package', 'verification', '--class', 'PilotModel',
                    '--out', model], check=True)
    subprocess.run(['javac', '-proc:none', '-cp', str(cli.parent.parent / 'lib/*'), '-d', classes,
                    model, spec], check=True)
    ws = work / 'workspace'
    if args.packages:
        shutil.copytree(args.packages, ws / '.lake/packages', symlinks=True)
    command = [cli, 'verify', 'dsl', *common, '--spec-class', 'verification.ResetOwner',
               '--spec-classpath', classes, '--source', spec, '--backend', 'local', '--out-dir', ws,
               '--fuel', '1500', '--recursive-depth', '4']
    if args.packages:
        command.append('--force')  # fresh directory contains only the private copy of Lake packages
    with (work / 'backend.log').open('w') as log:
        process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = process.wait(args.timeout)
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()
            code = None
    return review(work, name, state, script, code)


def review(work, name, state, script, code):
    ws = work / 'workspace'
    target = name + 'Validator'
    if code is None:
        print(name, 'external timeout, no verdict', flush=True)
    if not (ws / 'verification-manifest.json').is_file():
        raise ValueError(f'No manifest. See {work / "backend.log"}')
    bp = work / 'build/plutus/plutus.json'
    entry, = [v for v in json.loads(bp.read_text())['validators'] if v['title'] == target + '.spend']
    manifest = json.loads((ws / 'verification-manifest.json').read_text())
    artifact = ws / 'artifacts' / (manifest['artifactId'] + '.compiledCode.hex')
    checks = {'blueprintSha256': digest(bp), 'dependencies': dependencies,
              'compiledCodeSha256': hashlib.sha256(bytes.fromhex(script['cborHex'])).hexdigest(),
              'leanVersion': '4.24.0', 'z3Version': '4.15.2',
              'compilerTarget': 'plutus-v3-pv11-uplc-1.1.0', 'optimizationProfile': 'pv11-safe',
              'costProfile': None, 'verificationRecordRoots': [state], 'scriptPurpose': 'spending',
              'blueprintEntryTitle': target + '.spend', 'cardanoScriptHash': script['hash'],
              'fuel': 1500, 'recursiveDepth': 4}
    for key, value in checks.items():
        if manifest[key] != value:
            raise ValueError(f'Unexpected {key}: {manifest[key]}')
    if (entry['compiledCode'] != script['cborHex'] or artifact.read_text().strip() != script['cborHex']
            or entry['hash'] != script['hash'] or script['params']):
        raise ValueError('Deployment candidate differs from rebuilt script or workspace')
    claim, = manifest['claims']
    if (claim['id'] != 'counter.reset-owner' or claim['domain'] != 'NONE'
            or claim['guaranteeSha256'] != guarantees[name]):
        raise ValueError('Unexpected Reset claim. Review mapping before changing the digest')
    print(name, 'artifact, profile and Reset claim match', flush=True)
    # Exercise the generated predicate separately, outside the hash-bound Lean tree.
    controls = root / 'docs/research/formal-verification/ResetControls.lean'
    subprocess.run(['lake', 'env', 'lean', controls], cwd=ws, check=True, timeout=90)
    print(name, 'Lean predicate controls passed', flush=True)
    if code is None:
        return False
    result = json.loads((ws / 'verification-result.json').read_text())
    print(name, result['outcome'], result['reason'], flush=True)
    if code != 0 or result['outcome'] not in ('SMT-VALID', 'KERNEL-PROVED'):
        return False
    if (result['inputs']['verificationManifestSha256'] != digest(ws / 'verification-manifest.json')
            or result['dependencyCommits'] != dependencies or result['toolchain']['lean'] != '4.24.0'
            or result['toolchain']['z3'] != '4.15.2'):
        raise ValueError('Result manifest or toolchain differs')
    proof, = [p for p in result['properties'] if p['id'] == claim['id']]
    witness, = [p for p in result['properties'] if p['id'] == claim['id'] + '.non-vacuity']
    if (proof['outcome'] != result['outcome'] or proof['guaranteeSha256'] != guarantees[name]
            or proof['envelopeSha256'] != claim['envelopeSha256']
            or witness['outcome'] != 'REFUTED' or witness['reason'] != 'expected-negative-control'):
        raise ValueError('Unconfirmed property or non-vacuity evidence')
    print(name, 'pilot only. A successful Reset witness under the same bounds is still required.')
    return True


results = []
for module, name in [('counter', 'Counter'), ('dsl', 'Counter2')]:
    if args.example and args.example != name:
        continue
    try:
        results.append(pilot(module, name))
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print(name, 'pilot failed', error, flush=True)
        results.append(False)
raise SystemExit(0 if all(results) else 1)
