# -*- coding: utf-8 -*-
import glob, os, time
import xml.etree.ElementTree as ET

d = "/Users/clzxr/Cework/MyWorkspace/投产分时计划/08-源代码/cutplan/cutplan-infrastructure/target/failsafe-reports"
tot = f = e = sk = 0
rows = []
for p in glob.glob(os.path.join(d, "TEST-*.xml")):
    r = ET.parse(p).getroot()
    t = int(r.get("tests", 0)); fa = int(r.get("failures", 0))
    er = int(r.get("errors", 0)); s = int(r.get("skipped", 0))
    tot += t; f += fa; e += er; sk += s
    mt = time.strftime("%H:%M:%S", time.localtime(os.path.getmtime(p)))
    rows.append((r.get("name", "").split(".")[-1], t, fa, er, s, mt))
for n, t, fa, er, s, mt in sorted(rows):
    flag = "OK " if (fa == 0 and er == 0 and t > 0) else "!! "
    print(f"{flag}{n:36s} tests={t:3d} fail={fa} err={er} skip={s}  mtime={mt}")
print(f"\n合计 tests={tot} failures={f} errors={e} skipped={sk}")