# -*- coding: utf-8 -*-
"""移除测试桩里的 ObjectStorage.downloadUrl 实现（接口方法已删除）。"""
import re
import sys

FILES = [
    "cutplan-application/src/test/java/com/bank/cutplan/application/io/ImportServiceTest.java",
    "cutplan-application/src/test/java/com/bank/cutplan/application/io/ExportServiceTest.java",
    "cutplan-infrastructure/src/test/java/com/bank/cutplan/infrastructure/io/persistence/PoiImportFileReaderTest.java",
]

BLOCK = re.compile(
    r"\n *@Override\n *public String downloadUrl\(String fileToken\) \{\n"
    r" *return \"local://\" \+ fileToken;\n *\}\n")

for path in FILES:
    with open(path, encoding="utf-8") as fh:
        text = fh.read()
    new, count = BLOCK.subn("\n", text)
    if count:
        with open(path, "w", encoding="utf-8") as fh:
            fh.write(new)
    print(path, "removed", count)