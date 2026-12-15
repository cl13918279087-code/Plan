# -*- coding: utf-8 -*-
"""把三个 Redis 预览存储包上降级外壳（T-S5-06）。"""
import io

EDITS = [
    ("cutplan-bootstrap/src/main/java/com/bank/cutplan/bootstrap/config/ScheduleWiring.java",
     "        return RedisPreviewStore.of(redis, SchedulePreview.class);",
     "        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, SchedulePreview.class));"),
    ("cutplan-bootstrap/src/main/java/com/bank/cutplan/bootstrap/config/ScheduleWiring.java",
     "        return RedisPreviewStore.of(redis, UndoTicket.class);",
     "        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, UndoTicket.class));"),
    ("cutplan-bootstrap/src/main/java/com/bank/cutplan/bootstrap/config/ImportWiring.java",
     "        return RedisPreviewStore.of(redis, ImportDiff.class);",
     "        return new ResilientPreviewStore<>(RedisPreviewStore.of(redis, ImportDiff.class));"),
]

IMPORTS = [
    ("cutplan-bootstrap/src/main/java/com/bank/cutplan/bootstrap/config/ScheduleWiring.java",
     "import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;",
     "import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;\n"
     "import com.bank.cutplan.infrastructure.schedule.preview.ResilientPreviewStore;"),
]

for path, old, new in IMPORTS:
    with io.open(path, encoding="utf-8") as fh:
        text = fh.read()
    if "ResilientPreviewStore;" not in text:
        text = text.replace(old, new, 1)
        with io.open(path, "w", encoding="utf-8") as fh:
            fh.write(text)
        print("import added:", path)

for path, old, new in EDITS:
    with io.open(path, encoding="utf-8") as fh:
        text = fh.read()
    assert old in text, (path, old)
    text = text.replace(old, new, 1)
    with io.open(path, "w", encoding="utf-8") as fh:
        fh.write(text)
    print("wrapped:", path, "->", new.strip())

# ImportWiring 需要导入
path = "cutplan-bootstrap/src/main/java/com/bank/cutplan/bootstrap/config/ImportWiring.java"
with io.open(path, encoding="utf-8") as fh:
    text = fh.read()
if "ResilientPreviewStore;" not in text:
    anchor = "import com.bank.cutplan.infrastructure.schedule.preview.RedisPreviewStore;"
    assert anchor in text
    text = text.replace(anchor, anchor + "\n"
                        "import com.bank.cutplan.infrastructure.schedule.preview.ResilientPreviewStore;", 1)
    with io.open(path, "w", encoding="utf-8") as fh:
        fh.write(text)
    print("import added:", path)