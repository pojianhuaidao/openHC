#!/usr/bin/env python3
"""校验 APK 的签名证书指纹是否等于 docs/signing-fingerprint.txt 里的期望值。

用来回答一个问题：这台电脑（本机 gradlew 或 CI）出的包，和别的电脑出的是不是同一个签名。
不一致直接失败，避免悄悄换签名导致设备上必须卸载重装。

用法：
    python3 tools/check_signing.py app/build/outputs/apk/release/app-release.apk --variant release
    python3 tools/check_signing.py app/build/outputs/apk/debug/app-debug.apk --variant debug
"""

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SHA_PATTERN = re.compile(r"([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){31})")


def read_expected(path):
    data = {}
    if path.is_file():
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                data[key.strip()] = value.strip()
    return data


def find_apksigner():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    candidates = []
    if sdk:
        build_tools = Path(sdk) / "build-tools"
        if build_tools.is_dir():
            candidates += sorted(build_tools.iterdir(), reverse=True)
    for item in [r"D:\project\rea-main\tools\android-sdk"]:
        build_tools = Path(item) / "build-tools"
        if build_tools.is_dir():
            candidates += sorted(build_tools.iterdir(), reverse=True)
    for item in candidates:
        for name in ("apksigner.bat", "apksigner"):
            exe = item / name
            if exe.is_file():
                return exe
    parsed = shutil.which("apksigner")
    return Path(parsed) if parsed else None


def digest_with_apksigner(apksigner, apk):
    result = subprocess.run([str(apksigner), "verify", "--print-certs", str(apk)],
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    output = (result.stdout or "") + (result.stderr or "")
    match = re.search(r"certificate SHA-256 digest:\s*([0-9A-Fa-f:]{95})", output)
    return match.group(1).upper() if match else None


def digest_with_keytool(apk):
    keytool = None
    java_home = os.environ.get("JAVA_HOME")
    candidates = []
    if java_home:
        candidates.append(Path(java_home) / "bin" / ("keytool.exe" if os.name == "nt" else "keytool"))
    candidates.append(Path(r"D:\project\rea-main\tools\jdk17\bin\keytool.exe"))
    for item in candidates:
        if item.is_file():
            keytool = item
            break
    if keytool is None:
        parsed = shutil.which("keytool")
        keytool = Path(parsed) if parsed else None
    if keytool is None:
        return None
    result = subprocess.run([str(keytool), "-J-Duser.language=en", "-printcert", "-jarfile", str(apk)],
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    output = (result.stdout or "") + (result.stderr or "")
    match = re.search(r"SHA256:\s*([0-9A-Fa-f:]{95})", output)
    return match.group(1).upper() if match else None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--variant", default="release", choices=["release", "debug"])
    parser.add_argument("--expected", default=str(ROOT / "docs" / "signing-fingerprint.txt"))
    args = parser.parse_args()

    apk = Path(args.apk)
    if not apk.is_file():
        print(f"::error::没有找到 {apk}")
        return 1

    expected = read_expected(Path(args.expected)).get(f"{args.variant}-sha256")
    apksigner = find_apksigner()
    digest = digest_with_apksigner(apksigner, apk) if apksigner else None
    source = "apksigner"
    if not digest:
        digest = digest_with_keytool(apk)
        source = "keytool"
    if not digest:
        print("::error::读不出签名指纹（没找到 apksigner 或 keytool）")
        return 1

    print(f"签名指纹（{source}）：{digest}")
    if not expected:
        print(f"::warning::{args.expected} 里没有 {args.variant}-sha256，跳过比对")
    elif digest == expected.upper():
        print(f"签名一致：{args.variant} 包与期望指纹相同")
    else:
        print(f"::error::{args.variant} 包签名 {digest} 与期望 {expected} 不一致，"
              f"这台机器出的包不是同一个签名，装到已有旧包的设备上必须先卸载")
        return 1

    print(f"SIGNING|{args.variant}|{digest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
