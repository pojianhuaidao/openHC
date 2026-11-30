#!/usr/bin/env python3
"""在一台新电脑上把项目跑起来，并保证出的是同一个签名的包。

做三件事：
1. 检查 secrets/ 里的正式签名、调试签名、连接参数是否齐全（缺了就停下并说明怎么补）；
2. 探测 Android SDK 与 JDK 17，写/更新 local.properties 的 sdk.dir，不动其他键；
3. 用 keytool 读两个密钥的证书指纹，和 docs/signing-fingerprint.txt 里的期望值比对，
   一致才打印「本机能出同签名包」。

用法：
    python tools/portable_setup.py            # 检查 + 写 local.properties + 比对指纹
    python tools/portable_setup.py --check    # 只检查，不改 local.properties
"""

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SECRETS = ROOT / "secrets"
FINGERPRINT_FILE = ROOT / "docs" / "signing-fingerprint.txt"

OK = "  [OK]  "
BAD = "  [!!]  "


def read_props(path):
    data = {}
    if path.is_file():
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            data[key.strip()] = value.strip()
    return data


def read_expected():
    return read_props(FINGERPRINT_FILE)


def find_keytool():
    candidates = []
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidates.append(Path(java_home) / "bin" / ("keytool.exe" if os.name == "nt" else "keytool"))
    candidates += [
        Path(r"D:\project\rea-main\tools\jdk17\bin\keytool.exe"),
        Path(r"C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe"),
        Path("/usr/lib/jvm/temurin-17-jdk-amd64/bin/keytool"),
    ]
    for item in candidates:
        if item.is_file():
            return item
    from shutil import which
    parsed = which("keytool")
    return Path(parsed) if parsed else None


def keytool_fingerprint(keytool, keystore, password):
    result = subprocess.run(
        [str(keytool), "-J-Duser.language=en", "-J-Duser.country=US",
         "-list", "-v", "-keystore", str(keystore), "-storepass", password],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    output = (result.stdout or "") + (result.stderr or "")
    alias = re.search(r"Alias name:\s*(\S+)", output)
    sha = re.search(r"SHA256:\s*([0-9A-Fa-f:]{95})", output)
    if not sha:
        return None, None, output.strip().splitlines()[:3]
    return (alias.group(1) if alias else "?"), sha.group(1), []


def find_android_sdk(project_local):
    env = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    candidates = [env, project_local.get("sdk.dir"),
                  r"D:\project\rea-main\tools\android-sdk",
                  str(Path.home() / "AppData" / "Local" / "Android" / "Sdk"),
                  str(Path.home() / "Library" / "Android" / "sdk"),
                  str(Path.home() / "Android" / "Sdk")]
    for item in candidates:
        if item and Path(item).is_dir():
            return str(Path(item))
    return None


def find_java():
    candidates = []
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidates.append(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    candidates.append(Path(r"D:\project\rea-main\tools\jdk17\bin" ) / ("java.exe" if os.name == "nt" else "java"))
    for item in candidates:
        if item.is_file():
            return item
    from shutil import which
    parsed = which("java")
    return Path(parsed) if parsed else None


def java_major(java):
    result = subprocess.run([str(java), "-version"], capture_output=True, text=True,
                            encoding="utf-8", errors="replace")
    output = (result.stderr or "") + (result.stdout or "")
    match = re.search(r'version "(\d+)(?:\.(\d+))?', output)
    if not match:
        return None
    major = int(match.group(1))
    return major if major != 1 else int(match.group(2) or 0)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="只检查，不写 local.properties")
    args = parser.parse_args()

    problems = []
    print("== 项目自带凭据 ==")
    release_props_path = SECRETS / "release" / "release-signing.properties"
    identity_path = SECRETS / "identity" / "hicar-identity.json"
    debug_keystore = SECRETS / "debug" / "debug.keystore"
    release_props = read_props(release_props_path)

    for label, path in (("正式签名配置", release_props_path),
                        ("连接参数", identity_path),
                        ("调试签名密钥", debug_keystore)):
        if path.is_file():
            print(OK + f"{label}：{path.relative_to(ROOT)}")
        else:
            print(BAD + f"{label}：缺 {path.relative_to(ROOT)}")
            problems.append(label)

    release_keystore = None
    if release_props:
        store = release_props.get("storeFile")
        if store:
            candidate = Path(store)
            if not candidate.is_absolute():
                candidate = release_props_path.parent / candidate
            if candidate.is_file():
                release_keystore = candidate
                print(OK + f"正式签名密钥：{candidate.relative_to(ROOT)}")
            else:
                print(BAD + f"正式签名密钥：配置指向 {store}，文件不存在")
                problems.append("正式签名密钥")

    print("== 构建环境 ==")
    local_props_path = ROOT / "local.properties"
    local_props = read_props(local_props_path)
    sdk = find_android_sdk(local_props)
    if sdk:
        print(OK + f"Android SDK：{sdk}")
    else:
        print(BAD + "Android SDK：没找到，设置 ANDROID_HOME 或在 local.properties 写 sdk.dir")
        problems.append("Android SDK")

    keytool = find_keytool()
    if keytool:
        print(OK + f"keytool：{keytool}")
    else:
        print(BAD + "keytool：没找到，装 JDK 17 并设置 JAVA_HOME")
        problems.append("JDK 17")

    java = find_java()
    major = java_major(java) if java else None
    if major == 17:
        print(OK + f"JDK：{java}（17，与 CI 一致）")
    elif major:
        print(BAD + f"JDK：{java} 是 {major}，AGP 要求 17；把 JAVA_HOME 指向 JDK 17，否则 gradlew 会报错")
        problems.append(f"JDK {major}（需 17）")
    else:
        print(BAD + "JDK：没找到 java")
        problems.append("JDK 17")

    if not args.check and sdk:
        lines = []
        if local_props_path.is_file():
            lines = local_props_path.read_text(encoding="utf-8", errors="replace").splitlines()
        lines = [ln for ln in lines if not ln.strip().startswith("sdk.dir")]
        lines.insert(0, "sdk.dir=" + sdk.replace("\\", "\\\\"))
        local_props_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
        print(OK + "已把 sdk.dir 写入 local.properties（其他键保持不变）")

    print("== 签名一致性 ==")
    expected = read_expected()
    if not expected:
        print(BAD + f"缺期望指纹文件 {FINGERPRINT_FILE.relative_to(ROOT)}")
        problems.append("期望指纹")
    elif keytool:
        checks = [
            ("release", release_keystore, release_props.get("storePassword")),
            ("debug", debug_keystore, "android"),
        ]
        for variant, keystore, password in checks:
            if not keystore or not password:
                continue
            alias, sha, extra = keytool_fingerprint(keytool, keystore, password)
            want = expected.get(f"{variant}-sha256")
            if not sha:
                print(BAD + f"{variant}：读不出证书指纹 {extra}")
                problems.append(f"{variant} 指纹")
            elif want and sha.upper() == want.upper():
                print(OK + f"{variant}：{sha}（与 docs/signing-fingerprint.txt 一致）")
            else:
                print(BAD + f"{variant}：{sha} 与期望 {want} 不一致，这台机器出的包不是同一个签名")
                problems.append(f"{variant} 签名不一致")

    print()
    if problems:
        print("未就绪：" + "、".join(problems))
        print("补法：把另一台电脑上项目里的 secrets/ 整个目录复制过来（它不进 git，必须随文件夹走），"
              "或者按 docs/portable-build.md 从 GitHub secret 之外的地方索取。")
        return 1
    print("本机就绪：gradlew assembleRelease 出的包与 CI 出的是同一个签名。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
