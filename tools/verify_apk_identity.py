#!/usr/bin/env python3
"""校验 APK 里的 hicar-identity.json 真的可用，并写出同目录的 BUILD_INFO.txt。

只打印结论与短哈希，不打印连接参数内容。

用法：python3 tools/verify_apk_identity.py app/build/outputs/apk/release/app-release.apk
"""

import base64
import hashlib
import json
import os
import re
import sys
import zipfile

apk = sys.argv[1]
name = "assets/hicar-identity.json"

if not os.path.isfile(apk):
    sys.exit("::error::没有找到 " + apk)

with zipfile.ZipFile(apk) as z:
    if name not in z.namelist():
        sys.exit("::error::APK 里没有 " + name + "，连接参数没有打进去")
    raw = z.read(name)
if len(raw) > 64 * 1024:
    sys.exit("::error::" + name + " 超过 64 KB")
try:
    data = json.loads(raw.decode("utf-8-sig").strip())
except json.JSONDecodeError as exc:
    sys.exit("::error::" + name + " 不是合法 JSON：" + str(exc))
if data.get("format") != 1:
    sys.exit("::error::format 必须是 1，实际 " + repr(data.get("format")))
host = data.get("host") or {}
keys = data.get("nearbyKeys") or {}
auth = data.get("authService") or {}
if not re.fullmatch(r"[0-9A-Fa-f]{6}", str(host.get("modelId", ""))):
    sys.exit("::error::host.modelId 必须是 6 位十六进制")
if not re.fullmatch(r"[0-9A-Fa-f]{2}", str(host.get("subModelId", ""))):
    sys.exit("::error::host.subModelId 必须是 2 位十六进制")
lengths = []
for key in ("rootKey", "constA", "constB"):
    try:
        lengths.append(len(base64.b64decode(str(keys.get(key, "")), validate=True)))
    except Exception:
        sys.exit("::error::nearbyKeys." + key + " 不是合法 Base64")
if len(set(lengths)) != 1 or lengths[0] < 5:
    sys.exit("::error::rootKey/constA/constB 长度必须相同且不少于 5 字节，实际 " + repr(lengths))
for key in ("brand", "deviceName"):
    if not str(host.get(key, "")).strip():
        sys.exit("::error::host." + key + " 不能为空")
for key in ("packageName", "serviceType", "envelopeVersion"):
    if not str(auth.get(key, "")).strip():
        sys.exit("::error::authService." + key + " 不能为空")

digest = hashlib.sha256(raw).hexdigest()
print("APK 里的连接参数可用：%d 字节，sha256 %s" % (len(raw), digest[:12]))
print("车身 %s%s / %s，密钥 %d 字节 ×3"
      % (host["modelId"].upper(), host["subModelId"].upper(), host["deviceName"], lengths[0]))

with open("app/build.gradle.kts", encoding="utf-8") as f:
    gradle = f.read()
version_name = re.search(r'versionName\s*=\s*"([^"]+)"', gradle)
version_code = re.search(r'versionCode\s*=\s*(\d+)', gradle)

info = [
    "版本 %s（%s）" % (version_name.group(1) if version_name else "?",
                     version_code.group(1) if version_code else "?"),
    "变体 %s" % ("release" if "/release/" in apk.replace("\\", "/") else "debug"),
    "提交 %s" % os.environ.get("GITHUB_SHA", "?"),
    "构建 run %s" % os.environ.get("GITHUB_RUN_ID", "?"),
    "APK 大小 %d 字节" % os.path.getsize(apk),
    "连接参数 %d 字节，sha256 %s" % (len(raw), digest),
]
out = os.path.join(os.path.dirname(apk), "BUILD_INFO.txt")
with open(out, "w", encoding="utf-8") as f:
    f.write("\n".join(info) + "\n")
print("已写入 " + out + "：" + " / ".join(info[:3]))
