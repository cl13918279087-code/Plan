# -*- coding: utf-8 -*-
"""统计 surefire 报告的测试数（按模块分组）。"""
import glob
import os
import re
import xml.etree.ElementTree as ET

ROOT = '/Users/clzxr/Cework/MyWorkspace/投产分时计划/08-源代码/cutplan'
MODULES = [
    'cutplan-domain', 'cutplan-application', 'cutplan-infrastructure',
    'cutplan-adapter-web', 'cutplan-adapter-job', 'cutplan-bootstrap',
]
total = 0
for m in MODULES:
    d = os.path.join(ROOT, m, 'target', 'surefire-reports')
    if not os.path.isdir(d):
        continue
    t = f = e = 0
    for x in glob.glob(os.path.join(d, 'TEST-*.xml')):
        root = ET.parse(x).getroot()
        t += int(root.get('tests', 0))
        f += int(root.get('failures', 0))
        e += int(root.get('errors', 0))
    total += t
    print('%-26s %4d 例  failures=%d errors=%d' % (m, t, f, e))
print('TOTAL %d' % total)
