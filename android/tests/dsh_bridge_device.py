#!/usr/bin/env python3
"""Exercise the real root scripts in an isolated, emulator-only fixture home."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument('--serial', required=True)
parser.add_argument('--adb', default='adb')
args = parser.parse_args()
if not args.serial.startswith('emulator-'):
    raise SystemExit('Root bridge fixtures are restricted to Android emulators')
root = Path(__file__).resolve().parents[1]
env = dict(os.environ)
if not env.get('JAVA_HOME'):
    env['JAVA_HOME'] = subprocess.check_output(['/usr/libexec/java_home', '-v', '17'], text=True).strip()
env['PATH'] = env['JAVA_HOME'] + '/bin:' + env.get('PATH', '')
adb = [args.adb, '-s', args.serial]
subprocess.run(adb + ['root'], check=True, stdout=subprocess.DEVNULL)
subprocess.run(adb + ['wait-for-device'], check=True)
(root / '.local').mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(prefix='dsh-test-', dir=root / '.local') as folder:
    folder = Path(folder)
    stub = folder / 'Context.java'
    stub.write_text('package android.content; public abstract class Context { public abstract java.io.File getFilesDir(); }')
    subprocess.run(['javac', '-d', str(folder), str(stub), str(root / 'app/src/main/java/ai/magpie/android/DshGoBridge.java'), str(root / 'tests/DshGoBridgeTest.java')], env=env, check=True)
    subprocess.run(['java', '-Djava.io.tmpdir=' + str(folder), '-cp', str(folder), 'ai.magpie.android.DshGoBridgeTest', args.adb, args.serial], env=env, check=True)
