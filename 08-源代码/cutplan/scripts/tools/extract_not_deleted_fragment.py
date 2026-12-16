# -*- coding: utf-8 -*-
"""L-19：TaskMapper.xml 内软删过滤抽成公共 sql 片段。

三种写法分别处理：
  A. " AND deleted_at IS NULL"            ×12  → <include refid="notDeleted"/>
  B. "WHERE deleted_at IS NULL AND ..."   ×1   → "WHERE <include/> AND ..."
  C. "t.deleted_at IS NULL"（带表别名）    ×1   → 保留原样，另建别名片段
"""
from pathlib import Path

P = Path("/Users/clzxr/Cework/MyWorkspace/投产分时计划/08-源代码/cutplan/"
         "cutplan-infrastructure/src/main/resources/mapper/TaskMapper.xml")
s = P.read_text(encoding="utf-8")

A_OLD = " AND deleted_at IS NULL"
A_NEW = ' <include refid="notDeleted"/>'
na = s.count(A_OLD)
print("A 命中:", na)
assert na == 12, f"A 期望 12，实际 {na}"
s = s.replace(A_OLD, A_NEW)

B_OLD = "WHERE deleted_at IS NULL AND id IN"
B_NEW = 'WHERE <include refid="notDeleted"/> AND id IN'
nb = s.count(B_OLD)
print("B 命中:", nb)
assert nb == 1, f"B 期望 1，实际 {nb}"
s = s.replace(B_OLD, B_NEW)

C_OLD = "AND t.deleted_at IS NULL"
C_NEW = 'AND <include refid="notDeletedOfT"/>'
nc = s.count(C_OLD)
print("C 命中:", nc)
assert nc == 1, f"C 期望 1，实际 {nc}"
s = s.replace(C_OLD, C_NEW)

idx = s.index("<mapper")
end = s.index(">", idx) + 1
frag = (
    "\n\n  <!-- 软删过滤：14 处查询都要写同一条件，抽成片段是为了「漏写即错」不再靠 review 记忆。\n"
    "       新增查询忘了包含本片段，任务列表就会把已删除任务漏给调用方。\n"
    "       带表别名 t 的那处用 notDeletedOfT，别为了复用去改 SQL 别名。 -->\n"
    "  <sql id=\"notDeleted\">AND deleted_at IS NULL</sql>\n"
    "  <sql id=\"notDeletedOfT\">AND t.deleted_at IS NULL</sql>"
)
s = s[:end] + frag + s[end:]

P.write_text(s, encoding="utf-8")
t = P.read_text(encoding="utf-8")
print("写入完成，字节数:", P.stat().st_size)
print("片段定义数:", t.count('sql id="notDeleted'), " 引用数:", t.count('refid="notDeleted'))
print("剩余裸写:", t.count("deleted_at IS NULL"))