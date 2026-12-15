import re, pathlib
p = pathlib.Path("/Users/clzxr/Cework/MyWorkspace/投产分时计划/07-实施计划/投产分时计划系统_实施任务清单_V1.0.md")
lines = p.read_text(encoding="utf-8").splitlines()
tot_t = done_t = 0
tot_pd = done_pd = 0.0
stage = {}
for ln in lines:
    m = re.match(r"^- \[([ x~])\]\s+\*\*(T-S\d+)-(\d+)\*\*", ln)
    if not m:
        continue
    st = m.group(2)
    pd_m = re.search(r"(\d+(?:\.\d+)?)\s*人日", ln)
    pd = float(pd_m.group(1)) if pd_m else 0.0
    stt = stage.setdefault(st, [0, 0, 0.0, 0.0])
    tot_t += 1; tot_pd += pd; stt[0] += 1; stt[2] += pd
    if m.group(1) == "x":
        done_t += 1; done_pd += pd; stt[1] += 1; stt[3] += pd
print(f"任务 {done_t}/{tot_t} = {done_t/tot_t*100:.1f}%")
print(f"人日 {done_pd:.0f}/{tot_pd:.0f} = {done_pd/tot_pd*100:.1f}%")
for k in sorted(stage):
    a, b, c, d = stage[k]
    print(f"{k}: {b}/{a} 项 {d:.0f}/{c:.0f} 人日")
