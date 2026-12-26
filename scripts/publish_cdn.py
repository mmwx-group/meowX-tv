#!/usr/bin/env python3
"""把安卓电视版安装包推到 Cloudflare R2（dl.miaomiaowux.com/meowx/android-tv/），并更新 latest.json 的 android-tv 一项。

安装包取自本仓库的 GitHub Release v<版本>（草稿也行），由 .github/workflows/build.yaml 打出来并签好名。
latest.json 是各端共用的一份：别的平台的条目由各自的脚本写，这里原样保留。App 内更新（core/Updates.kt）、
app.meowx.net 与 miaomiaowux.com/docs 的下载页都读它。

顺序：先核对包，再传包，最后改清单（清单永远不会指向还没传完的包）；传完逐个校验公网地址。
rclone 不能条件写，所以写清单前重读一次，写完再读回来核对别的平台没被同时改动。

依赖：rclone（远端与桶名见 ~/.config/meowx/publish.env 的 R2_REMOTE / R2_BUCKET）、gh、安卓 SDK 的 build-tools。
用法：
  python3 scripts/publish_cdn.py 0.2.0 --dry-run   # 只核对、打印，不上传
  python3 scripts/publish_cdn.py 0.2.0
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

PUBLIC_BASE = 'https://dl.miaomiaowux.com'
PREFIX = 'meowx'
KEY = 'android-tv'
REPO = 'mmwx-group/meowX-tv'
APP_ID = 'net.meowx.tv'
# 发布签名（~/.config/meowx/android-tv-release.jks）的证书 SHA-256。换了签名，装过的电视就更新不了
CERT = 'd3872e0762b583bc0becc9c9436d18e808700ce01452418158b51e4a5a613c5b'


def run(*args: str) -> str:
    return subprocess.run(args, check=True, text=True, capture_output=True).stdout


def env_file() -> dict:
    p = Path.home() / '.config/meowx/publish.env'
    lines = p.read_text().splitlines() if p.exists() else []
    pairs = (line.split('=', 1) for line in lines if '=' in line and not line.lstrip().startswith('#'))
    return {k.strip(): v.strip().strip('"') for k, v in pairs}


def version_key(v: str) -> tuple[int, ...]:
    return tuple(int(x) for x in v.split('.'))


def build_tool(name: str) -> str:
    sdk = Path(os.environ.get('ANDROID_HOME') or Path.home() / 'Library/Android/sdk')
    found = sorted(sdk.glob(f'build-tools/*/{name}'), key=lambda p: [int(x) for x in re.findall(r'\d+', p.parent.name)])
    if not found:
        sys.exit(f'找不到 {name}：装安卓 SDK 的 build-tools，或设好 ANDROID_HOME')
    return str(found[-1])


def inspect(apk: Path, version: str) -> str:
    """核对签名、应用 ID、版本与架构，返回 versionCode。"""
    os.environ.setdefault('JAVA_HOME', '/opt/homebrew/opt/openjdk@17')
    signer = run(build_tool('apksigner'), 'verify', '--verbose', '--print-certs', '--min-sdk-version', '23', str(apk))
    if CERT not in signer:
        sys.exit('不是发布签名，不能发')
    if 'v1 scheme (JAR signing): true' not in signer:
        sys.exit('没有 v1 签名，安卓 6 装不上')
    badging = run(build_tool('aapt2'), 'dump', 'badging', str(apk))
    m = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not m or (m[1], m[3]) != (APP_ID, version):
        sys.exit(f'应用 ID 或版本号不对：{m and m.groups()}')
    if "native-code: 'arm64-v8a' 'armeabi-v7a'" not in badging:
        sys.exit('少了一种架构')
    return m[2]


def merge(doc: dict, entry: dict) -> dict:
    """并进清单。不发更旧的；同一版本换了内容也不发：装过的电视不会再更新，CDN 边缘还可能留着旧包。"""
    prev = doc.setdefault('platforms', {}).get(KEY)
    if prev:
        old, new = version_key(prev['version']), version_key(entry['version'])
        if new < old:
            sys.exit(f"线上已是 {prev['version']}，不发更旧的 {entry['version']}")
        if new == old:
            if prev['files'][0]['sha256'] != entry['files'][0]['sha256']:
                sys.exit(f"{entry['version']} 已经发过，内容和这次的不同，请换个版本号")
            entry = prev  # 重跑：发布时间不变
    doc['platforms'][KEY] = entry
    doc['updatedAt'] = max(doc.get('updatedAt', ''), entry['releasedAt'])
    return doc


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument('version', help='版本号，例如 0.2.0')
    ap.add_argument('--dry-run', action='store_true', help='只核对、打印，不上传')
    args = ap.parse_args()
    version = args.version.removeprefix('v')
    if not re.fullmatch(r'\d+\.\d+\.\d+', version):
        sys.exit(f'版本号要写成 1.2.3：{version}')

    cfg = {**env_file(), **os.environ}
    if not cfg.get('R2_BUCKET'):
        sys.exit('缺 R2_BUCKET（写在 ~/.config/meowx/publish.env）')
    root = f"{cfg.get('R2_REMOTE') or 'r2'}:{cfg['R2_BUCKET']}/{PREFIX}"

    work = Path(tempfile.mkdtemp(prefix='meowx-tv-cdn-'))
    name = f'MeowX-TV-{version}.apk'
    run('gh', 'release', 'download', f'v{version}', '-R', REPO, '-p', name, '-D', str(work))
    apk = work / name
    code = inspect(apk, version)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    now = dt.datetime.now(dt.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')
    url = f'{PUBLIC_BASE}/{PREFIX}/{KEY}/{name}'
    entry = {'version': version, 'build': code, 'releasedAt': now, 'files': [
        {'kind': 'apk', 'arch': 'universal', 'name': name, 'url': url, 'size': apk.stat().st_size, 'sha256': digest}]}

    def manifest() -> dict:
        return json.loads(run('rclone', 'cat', f'{root}/latest.json'))

    print(json.dumps({KEY: merge(manifest(), entry)['platforms'][KEY]}, ensure_ascii=False, indent=2))
    if args.dry_run:
        return print('只核对，没有上传')

    run('rclone', 'copyto', str(apk), f'{root}/{KEY}/{name}', '--s3-no-check-bucket',
        '--header-upload', 'Content-Type: application/vnd.android.package-archive',
        '--header-upload', 'Cache-Control: public, max-age=31536000, immutable')
    doc = merge(manifest(), entry)  # 重读：上传期间别的端可能刚发过版
    out = work / 'latest.json'
    out.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + '\n')
    run('rclone', 'copyto', str(out), f'{root}/latest.json', '--s3-no-check-bucket',
        '--header-upload', 'Content-Type: application/json', '--header-upload', 'Cache-Control: no-cache')

    # 用 curl 取：本机代理做 TLS 拦截时，Python 自带的 ssl 不认它的证书
    body = subprocess.run(['curl', '-fsSL', url], check=True, capture_output=True).stdout
    live = json.loads(run('curl', '-fsSL', f'{PUBLIC_BASE}/{PREFIX}/latest.json?t={now}'))['platforms']
    changed = sorted(k for k in {*doc['platforms'], *live} if doc['platforms'].get(k) != live.get(k))
    print(f"{'✓' if hashlib.sha256(body).hexdigest() == digest else '✗ 公网上的包内容不对'} {url}")
    print(f"✗ 清单里这些平台和写入的不一致，可能有人同时发版：{'、'.join(changed)}" if changed else '✓ latest.json')
    sys.exit(1 if changed or hashlib.sha256(body).hexdigest() != digest else 0)


if __name__ == '__main__':
    main()
