# -*- coding: utf-8 -*-
"""往详细设计 §10.2 错误码全表追加 E30610（导入任务不存在）。"""
import io

DOC = '/Users/clzxr/Cework/MyWorkspace/投产分时计划/06-详细设计/投产分时计划系统_详细设计说明书_V1.3.md'

s = io.open(DOC, encoding='utf-8').read()
old = "| E30609 | 404 | 导出任务不存在：{0} | 导出任务 id 无效 |"
new = old + "\n| E30610 | 404 | 导入任务不存在：{0} | 导入任务 id 无效 |"
if "E30610" in s:
    print("already present")
else:
    assert old in s
    s = s.replace(old, new)
    io.open(DOC, 'w', encoding='utf-8').write(s)
    print("doc updated")
