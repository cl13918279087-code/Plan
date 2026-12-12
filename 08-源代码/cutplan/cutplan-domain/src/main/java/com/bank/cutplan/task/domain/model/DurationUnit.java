package com.bank.cutplan.task.domain.model;

/**
 * 工期展示单位。存储永远是分钟，这里只管展示换算（DD-5）。
 */
public enum DurationUnit {
    MINUTE,
    HOUR,
    DAY,
    WEEK
}
