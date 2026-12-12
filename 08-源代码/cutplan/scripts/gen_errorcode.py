# -*- coding: utf-8 -*-
"""从详细设计 §10.2 错误码全表生成 ErrorCode.java（T-S0-07）。
保证代码与文档一致：文档是唯一事实来源，代码由脚本生成，不手抄。
"""
import re
from pathlib import Path

DOC = Path("/Users/clzxr/研究室/cework/投产分时计划项目/06-详细设计/投产分时计划系统_详细设计说明书_V1.3.md")
OUT = Path("/Users/clzxr/研究室/cework/投产分时计划项目/08-源代码/cutplan/"
           "cutplan-domain/src/main/java/com/bank/cutplan/domain/shared/ErrorCode.java")

rows = []
for line in DOC.read_text(encoding="utf-8").splitlines():
    m = re.match(r"^\| (E\d{5}) \| (\d{3}) \| (.+?) \| (.+?) \|$", line)
    if m:
        code, http, msg, cond = m.groups()
        rows.append((code, int(http), msg.strip(), cond.strip()))

assert len(rows) >= 50, len(rows)

# 枚举名：E30101 -> E30101，直接用码做枚举名更稳（避免语义名与码脱节）
lines = []
lines.append("package com.bank.cutplan.domain.shared;")
lines.append("")
lines.append("/**")
lines.append(" * 错误码枚举。由 06-详细设计 §10.2 错误码全表生成，禁止手工修改。")
lines.append(" * 生成方式：scripts/gen_errorcode.py")
lines.append(" *")
lines.append(" * <p>消息中含 {0} 占位符的，由 BusinessException 的 args 填充。")
lines.append(" */")
lines.append("public enum ErrorCode {")
lines.append("")
for i, (code, http, msg, cond) in enumerate(rows):
    sep = "," if i < len(rows) - 1 else ";"
    esc = msg.replace('"', '\\"')
    lines.append(f'    /** {cond} */')
    lines.append(f'    {code}({http}, "{esc}"){sep}')
lines.append("")
lines.append("    private final int httpStatus;")
lines.append("    private final String message;")
lines.append("")
lines.append("    ErrorCode(int httpStatus, String message) {")
lines.append("        this.httpStatus = httpStatus;")
lines.append("        this.message = message;")
lines.append("    }")
lines.append("")
lines.append("    public int httpStatus() {")
lines.append("        return httpStatus;")
lines.append("    }")
lines.append("")
lines.append("    public String message() {")
lines.append("        return message;")
lines.append("    }")
lines.append("")
lines.append("    /** 按码值查找，找不到返回 null（用于导入历史码或前端透传）。 */")
lines.append("    public static ErrorCode of(String code) {")
lines.append("        for (ErrorCode c : values()) {")
lines.append("            if (c.name().equals(code)) {")
lines.append("                return c;")
lines.append("            }")
lines.append("        }")
lines.append("        return null;")
lines.append("    }")
lines.append("}")
lines.append("")

OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text("\n".join(lines), encoding="utf-8")
print("generated:", OUT)
print("error code count:", len(rows))