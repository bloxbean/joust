#!/usr/bin/env python3
"""ADR-0025 M0. Run after :examples:counter:classes :examples:dsl:classes, with the pinned julc CLI."""
from pathlib import Path
import json
import shutil
import subprocess
import sys
import tempfile
import time

root = Path(__file__).resolve().parents[1]
cli = sys.argv[1] if len(sys.argv) > 1 else 'julc'
version = subprocess.check_output([cli, '--version'], text=True).splitlines()[0]
if version != 'julc 0.1.0-pre22':
    sys.exit(f'Expected julc 0.1.0-pre22, found {version}')
api = root / 'julc-state-api/build/generated/julc-state/onchain-sources/META-INF/plutus-sources/org'
out = root / 'build/verification-baseline'
out.mkdir(parents=True, exist_ok=True)
for module, name in [('counter', 'Counter'), ('dsl', 'Counter2')]:
    project = root / 'examples' / module
    generated = project / 'build/generated/sources'
    sources = project / 'src/main/java' if module == 'counter' else generated / 'jsc/java/main'
    package = Path('org/julclang/state/examples') / module
    target = name + 'Validator'
    script = json.loads((project / 'build/classes/java/main/META-INF/plutus' / package /
                         (target + '.plutus.json')).read_text())
    work = Path(tempfile.mkdtemp(prefix=name, dir=out))
    (work / 'julc.toml').write_text(f'[project]\nname = "{module}"\nversion = "0.1.0"\ncompiler = "workspace"\n')
    shutil.copytree(api, work / 'src/org')
    for path, file in [(sources, name), (generated / 'annotationProcessor/java/main', target)]:
        shutil.copy(path / package / (file + '.java'), work / 'src')
    start = time.monotonic()
    subprocess.run([cli, 'verify', 'dsl-init', str(work), '--validator', target, '--purpose', 'spending',
                    '--package', 'verification', '--class', 'PilotModel', '--out', str(work / 'PilotModel.java')],
                   check=True)
    bp = json.loads((work / 'build/plutus/plutus.json').read_text())
    spend, = [v for v in bp['validators'] if v['title'] == target + '.spend']
    if (spend['compiledCode'], spend['hash']) != (script['cborHex'], script['hash']):
        sys.exit('Rebuild differs from the Joust deployment candidate')
    print(name, script['hash'], script['sizeBytes'], spend['datum']['schema'],
          f'{time.monotonic() - start:.2f}s', work, flush=True)
    if '--probe' in sys.argv[2:]:
        # Use a local pre22 JVM distribution. Only the reviewed, fixed property builder runs.
        dist = Path(cli).resolve().parent.parent
        if not (dist / 'lib/julc-verification-0.1.0-pre22.jar').is_file():
            sys.exit('The Reset probe needs a JuLC JVM installDist executable path')
        state = '.'.join((*package.parts, name, 'State'))
        spec = work / 'ResetOwner.java'
        template = root / 'docs/research/formal-verification/ResetOwner.java.template'
        spec.write_text(template.read_text().replace('@STATE@', state))
        classes = work / 'probe'
        subprocess.run(['javac', '-proc:none', '-cp', str(dist / 'lib/*'), '-d', str(classes),
                        str(work / 'PilotModel.java'), str(spec)], check=True)
        result = subprocess.run([cli, 'verify', 'dsl', str(work), '--validator', target, '--purpose', 'spending',
                                 '--spec-class', 'verification.ResetOwner', '--spec-classpath', str(classes),
                                 '--source', str(spec)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                timeout=90, text=True)
        (work / 'probe.log').write_text(result.stdout)
        expected = 'Unknown or mismatched compiler-owned nominal type ' + state
        if result.returncode != 1 or expected not in result.stdout:
            sys.exit(f'Unexpected JuLC result. Review {work / "probe.log"} before changing the capability gate')
        print('UNSUPPORTED:', expected, flush=True)
