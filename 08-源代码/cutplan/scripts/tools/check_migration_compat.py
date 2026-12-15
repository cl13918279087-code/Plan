# -*- coding: utf-8 -*-
"""迁移脚本向后兼容红线扫描（灰度硬前提：新旧版本会同时在线，Flyway 按新版本改库）。

判据（详见 T-S5-07 4.3）：
  禁止 DROP COLUMN / DROP TABLE / RENAME / ALTER COLUMN ... TYPE 收窄 /
      SET NOT NULL（无 DEFAULT 时）/ 迁移里写业务数据（UPDATE/DELETE/INSERT）
允许 ADD COLUMN（可空或带 DEFAULT）、CREATE INDEX [CONCURRENTLY]、新建表。

退出码：0 全部合规；1 有命中（需人工确认）；2 找不到迁移目录。
"""
import re
import sys
from pathlib import Path

PATTERNS = [
    (re.compile(r"\bDROP\s+COLUMN\b", re.I), "DROP COLUMN：旧版本仍会读写该列，灰度期必炸"),
    (re.compile(r"\bDROP\s+TABLE\b", re.I), "DROP TABLE：旧版本代码仍会查它"),
    (re.compile(r"\bRENAME\s+(COLUMN|TO)\b", re.I), "RENAME：旧版本 SQL 里还是旧名字"),
    (re.compile(r"\bALTER\s+COLUMN\s+\w+\s+SET\s+NOT\s+NULL\b", re.I), "SET NOT NULL：旧版本可能写 NULL"),
    (re.compile(r"\bSET\s+NOT\s+NULL\b", re.I), "SET NOT NULL（同上，未带 DEFAULT 时尤其危险）"),
    (re.compile(r"\bALTER\s+COLUMN\s+\w+\s+TYPE\b", re.I), "改类型：旧版本按旧类型绑定参数"),
    (re.compile(r"^\s*(UPDATE|DELETE|INSERT)\s+", re.I | re.M), "迁移里写业务数据：回滚时无法还原"),
    (re.compile(r"CREATE\s+INDEX\s+(?!CONCURRENTLY)", re.I), "非 CONCURRENTLY 建索引：大表上锁表（提示级）"),
]

def strip_comments(sql: str) -> str:
    sql = re.sub(r"/\*.*?\*/", "", sql, flags=re.S)
    return re.sub(r"--[^\n]*", "", sql)

def main() -> int:
    root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(".")
    mig = [p for p in root.rglob("db/migration/*.sql") if "target" not in p.parts]
    if not mig:
        print("找不到 db/migration/*.sql，检查路径")
        return 2
    mig.sort(key=lambda p: p.name)
    hits = 0
    warned = 0
    for f in mig:
        sql = strip_comments(f.read_text(encoding="utf-8", errors="replace"))
        for pat, why in PATTERNS:
            for m in pat.finditer(sql):
                line = sql[: m.start()].count("\n") + 1
                snippet = sql[m.start(): m.start() + 80].split("\n")[0].strip()
                level = "WARN" if "提示级" in why else "BLOCK"
                if level == "BLOCK":
                    hits += 1
                else:
                    warned += 1
                print(f"[{level}] {f.name}:{line}  {snippet}\n        → {why}")
    print(f"\n扫描 {len(mig)} 个迁移脚本：BLOCK {hits} 处，WARN {warned} 处")
    return 0 if hits == 0 else 1

if __name__ == "__main__":
    sys.exit(main())
