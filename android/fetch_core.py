#!/usr/bin/env python3
"""Download the pinned official core and verify its official SHA-256."""
import argparse
import hashlib
from pathlib import Path
import urllib.request
import os

VERSION = 'v0.1.5194'
SHA256 = 'db1e5d70fe20e5fcb1cc996ce516f8d63334bbf6e0ef5bc69ed60019d40f4102'
URL = 'https://github.com/yetone/magpie-releases/releases/download/'+VERSION+'/magpie-cli-android-arm64'
parser=argparse.ArgumentParser()
parser.add_argument('--mirror',help='Optional public download mirror prefix; the official checksum is always enforced.')
args=parser.parse_args()
target=Path(__file__).resolve().parent/'app/src/main/jniLibs/arm64-v8a/libmagpie.so'
if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest()==SHA256:
    print('Pinned official core already verified.')
else:
    target.parent.mkdir(parents=True,exist_ok=True)
    temp=target.with_suffix('.download')
    try:
        url=args.mirror.rstrip('/')+'/'+URL if args.mirror else URL
        with urllib.request.urlopen(url,timeout=60) as response, temp.open('wb') as output:
            digest=hashlib.sha256()
            while True:
                chunk=response.read(1024*1024)
                if not chunk:break
                output.write(chunk);digest.update(chunk)
        if digest.hexdigest()!=SHA256:raise SystemExit('SHA-256 mismatch. Download rejected.')
        os.replace(temp,target)
    finally:
        if temp.exists():temp.unlink()
    print('Official core verified:',VERSION,SHA256)
