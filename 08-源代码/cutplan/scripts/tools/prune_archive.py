# -*- coding: utf-8 -*-
"""归档目录清理：只保留最近三代（66da6f0 / fe4ce3a / 51c1f05）。
旧包移入 ~/.Trash 下可恢复目录，不直接删除；随后按剩余文件重建 SHA256SUMS。
"""
import os
import re
import shutil
import hashlib
import time

ROOT = "/Users/clzxr/Cework/MyWorkspace/投产分时计划/交付归档"
KEEP = {"66da6f0", "fe4ce3a", "51c1f05"}
TRASH = os.path.expanduser("~/.Trash/cutplan-archive-cleanup-%s" % time.strftime("%Y%m%d-%H%M%S"))

pat = re.compile(r"^cutplan-([0-9a-f]{7})-src\.(tar\.gz|zip)$")
man = re.compile(r"^MANIFEST-([0-9a-f]{7})\.txt$")

moved, kept = [], []
for name in sorted(os.listdir(ROOT)):
    path = os.path.join(ROOT, name)
    if not os.path.isfile(path):
        continue
    m = pat.match(name) or man.match(name)
    if not m:
        continue
    rev = m.group(1)
    if rev in KEEP:
        kept.append(name)
        continue
    os.makedirs(TRASH, exist_ok=True)
    shutil.move(path, os.path.join(TRASH, name))
    moved.append(name)

# 重建 SHA256SUMS
lines = []
for name in sorted(os.listdir(ROOT)):
    path = os.path.join(ROOT, name)
    if not os.path.isfile(path) or name == "SHA256SUMS":
        continue
    if not (pat.match(name) or man.match(name)):
        continue
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    lines.append("%s  %s" % (h.hexdigest(), name))

with open(os.path.join(ROOT, "SHA256SUMS"), "w", encoding="utf-8") as f:
    f.write("\n".join(lines) + "\n")

print("移到回收站 %d 个：" % len(moved))
for n in moved:
    print("  -", n)
print("保留 %d 个：" % len(kept))
for n in kept:
    print("  +", n)
print("回收站目录：%s" % TRASH)
print("SHA256SUMS 重建：%d 条" % len(lines))