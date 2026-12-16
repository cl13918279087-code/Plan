# -*- coding: utf-8 -*-
"""修正 findByIds：公共片段自带前导 AND，拼在 WHERE 后面会变成 WHERE AND。"""
from pathlib import Path

P = Path("/Users/clzxr/Cework/MyWorkspace/投产分时计划/08-源代码/cutplan/"
         "cutplan-infrastructure/src/main/resources/mapper/TaskMapper.xml")
s = P.read_text(encoding="utf-8")

OLD = 'WHERE <include refid="notDeleted"/> AND id IN'
NEW = 'WHERE id IN'
assert s.count(OLD) == 1
s = s.replace(OLD, NEW)

# 在 findByIds 的 ORDER BY 前补回软删条件
start = s.index('<select id="findByIds"')
end = s.index("</select>", start)
block = s[start:end]
assert "ORDER BY id ASC" in block
block2 = block.replace(
    "ORDER BY id ASC",
    '<include refid="notDeleted"/>\n    ORDER BY id ASC',
)
assert block2 != block
s = s[:start] + block2 + s[end:]

P.write_text(s, encoding="utf-8")
t = P.read_text(encoding="utf-8")
print("剩余 WHERE <include:", t.count('WHERE <include'))
print("fetchByIds 段:")
print(t[t.index('<select id="findByIds"'):t.index("</select>", t.index('<select id="findByIds"'))])