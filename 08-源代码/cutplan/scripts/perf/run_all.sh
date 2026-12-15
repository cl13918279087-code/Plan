#!/bin/sh
# T-S5-03 六场景串行执行，结果落 /tmp/perf_results/
set -u
D="/Users/clzxr/Cework/MyWorkspace/投产分时计划/08-源代码/cutplan/scripts/perf"
OUT="$D/results"
mkdir -p "$OUT"
# 结果落在项目内而不是 /tmp：本机清理会删 /tmp，上一轮数据就是这么丢的。
# （scripts/perf/results/ 已在 .gitignore 里）

cd "$D" || exit 1
python3 load_driver.py tree        --users 30 --seconds 60 > "$OUT/tree.json" 2>&1
python3 load_driver.py gantt       --users 30 --seconds 60 > "$OUT/gantt.json" 2>&1
python3 load_driver.py reschedule  --users 5  --seconds 60 > "$OUT/resched.json" 2>&1
python3 load_driver.py edit        --users 50 --seconds 60 > "$OUT/edit.json" 2>&1
python3 load_driver.py conflict    --users 50                > "$OUT/conflict.json" 2>&1
python3 load_driver.py export      --jobs 100 --concurrency 100 > "$OUT/export.json" 2>&1
python3 load_driver.py soak        --users 30 --minutes 15  > "$OUT/soak.json" 2>&1
echo DONE > "$OUT/all.done"
