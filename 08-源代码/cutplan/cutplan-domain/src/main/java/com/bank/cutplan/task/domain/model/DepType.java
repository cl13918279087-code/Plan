package com.bank.cutplan.task.domain.model;

/**
 * 依赖类型。业务确认（2026-12-12）：一期只支持完成-开始（FS）。
 *
 * <p>为什么用常量而不是枚举：若做成 {@code enum DepType { FS, SS, FF, SF }}，
 * 后续有人加 case 是顺手的事，而正推公式一旦出现 SS/FF/SF 分支，
 * 排程正确性验证成本会翻倍。用常量类把「只有 FS」表达成编译期就没有别的值，
 * 想加必须先改这个类，改类就得提 ADR——这条阻力是刻意留的。
 */
public final class DepType {

    public static final String FS = "FS";

    private DepType() {
    }
}
