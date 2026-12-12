package com.bank.cutplan.task.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;

/**
 * WBS 位置编号，如 {@code "1.2.3"}。与 {@link TaskId} 的分工：
 * TaskId 是身份证（永不变），WbsCode 是门牌号（结构一改就变）。
 *
 * <p>为什么可变还要做成值对象：可变的是「任务指向哪个 WbsCode」，
 * 不是 WbsCode 自身。WbsCode 一旦算出就不可变，重排时整体替换引用，
 * 这样依赖关系、审计记录都用不着跟着改。
 *
 * <p>段为 1 起始的正整数，层级上限见 {@link #MAX_DEPTH}。
 */
public final class WbsCode implements Comparable<WbsCode> {

    /** 最大层级。8 层足够表达「阶段-子系统-模块-功能-任务」再留余量，再深人眼也读不动。 */
    public static final int MAX_DEPTH = 8;

    private static final String SEP = ".";

    private final String value;
    private final int level;

    private WbsCode(String value, int level) {
        this.value = value;
        this.level = level;
    }

    /** 解析。空串、非法段抛 E30223；层级超过 {@link #MAX_DEPTH} 抛 E30202。 */
    public static WbsCode of(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.E30223, String.valueOf(raw));
        }
        String[] segs = raw.split("\\.", -1);
        for (String seg : segs) {
            if (!isPositiveInt(seg)) {
                throw new BusinessException(ErrorCode.E30223, raw);
            }
        }
        if (segs.length > MAX_DEPTH) {
            // 超深不是"格式写错"而是"结构越界"，用 E30202 与 I-4 对齐，
            // 否则前端无法区分"输错字符"与"层级已满"，提示无法给建议。
            throw new BusinessException(ErrorCode.E30202, String.valueOf(MAX_DEPTH));
        }
        return new WbsCode(raw, segs.length);
    }

    /** 根节点，如 "1"。 */
    public static WbsCode root(int index) {
        if (index < 1) {
            throw new BusinessException(ErrorCode.E30224, String.valueOf(index));
        }
        return new WbsCode(String.valueOf(index), 1);
    }

    /** 取第 index 个子节点（index 从 1 起）。超深抛 E30202。 */
    public WbsCode child(int index) {
        if (index < 1) {
            throw new BusinessException(ErrorCode.E30224, String.valueOf(index));
        }
        if (level >= MAX_DEPTH) {
            throw new BusinessException(ErrorCode.E30202, String.valueOf(MAX_DEPTH));
        }
        return new WbsCode(value + SEP + index, level + 1);
    }

    /** this 是否为 other 的祖先（严格上层，不含自身）。 */
    public boolean isAncestorOf(WbsCode other) {
        return other.value.startsWith(prefix());
    }

    /** 是否同一节点或上下级关系。 */
    public boolean isSelfOrAncestorOf(WbsCode other) {
        return value.equals(other.value) || isAncestorOf(other);
    }

    /** 子树前缀，用于 LIKE 查询，末尾带点避免 "1.2" 误匹配 "1.20"。 */
    public String prefix() {
        return value + SEP;
    }

    /** 父节点。根节点无父，返回 null。 */
    public WbsCode parent() {
        int idx = value.lastIndexOf('.');
        if (idx < 0) {
            return null;
        }
        return new WbsCode(value.substring(0, idx), level - 1);
    }

    public String value() {
        return value;
    }

    public int level() {
        return level;
    }

    @Override
    public int compareTo(WbsCode o) {
        String[] a = value.split("\\.");
        String[] b = o.value.split("\\.");
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int cmp = Integer.compare(Integer.parseInt(a[i]), Integer.parseInt(b[i]));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof WbsCode other && value.equals(other.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }

    private static boolean isPositiveInt(String s) {
        if (s.isEmpty() || s.length() > 9) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return s.charAt(0) != '0';
    }
}
