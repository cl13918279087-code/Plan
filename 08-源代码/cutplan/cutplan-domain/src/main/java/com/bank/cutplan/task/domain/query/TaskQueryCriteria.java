package com.bank.cutplan.task.domain.query;

import java.time.Instant;
import java.util.List;

/**
 * 任务列表的服务端查询条件（需求 V2.0 · 4.17.1~4.17.3）。
 *
 * <p>为什么筛选/排序/分页打包成一个对象：三者必须一起传——只筛不排会让深翻页
 * 每次重排全量；只排不分页在 10 万行计划上会把数 MB 的响应塞回浏览器。
 * 拆成三个参数后总会有人只传其中一个，打包后「漏传」在编译期就暴露。
 *
 * <p>排序只接受 {@link SortSpec} 里的枚举字段：ORDER BY 无法用占位符绑定，
 * 必须拼成 SQL 文本；白名单是这件事唯一的防线（见 {@link #orderBy()}）。
 *
 * @param filters 筛选条件（null 视为不限）
 * @param sort    排序键，按顺序生效；空表示沿用旧的 WBS 顺序（level, sort_no）
 * @param page    分页；{@code size<=0} 表示不分页（旧调用方行为）
 * @param keyword 关键词（S-32a）：名称/任务编号/WBS 不分大小写模糊匹配；null 或空=不限
 * @param customField 自定义字段筛选（S-36a）：按某一列的值文本模糊匹配；null=不限
 */
public record TaskQueryCriteria(Filters filters, List<SortSpec> sort, Page page, String keyword,
                                CustomFieldFilter customField) {

    public TaskQueryCriteria {
        filters = filters == null ? Filters.none() : filters;
        sort = sort == null ? List.of() : List.copyOf(sort);
        page = page == null ? Page.unpaged() : page;
        keyword = keyword == null || keyword.isBlank() ? null : keyword.trim();
    }

    /**
     * 兼容旧 4 参构造（无自定义字段筛选）。
     */
    public TaskQueryCriteria(Filters filters, List<SortSpec> sort, Page page, String keyword) {
        this(filters, sort, page, keyword, null);
    }

    /**
     * 兼容旧 3 参构造（无关键词）。
     *
     * <p>关键词放在 {@code Filters} 里就会把那个 record 推到 9 个分量，
     * 而 checkstyle 的 ParameterNumber 上限是 7（旧 8 参的兼容构造也不让写）；
     * 放在外层只影响 Web 解析与 SQL 两个调用点，旧调用方一行不用改。
     */
    public TaskQueryCriteria(Filters filters, List<SortSpec> sort, Page page) {
        this(filters, sort, page, null, null);
    }

    /** 带关键词的条件（S-32a）。 */
    public TaskQueryCriteria withKeyword(String kw) {
        return new TaskQueryCriteria(filters, sort, page, kw, customField);
    }

    /** 带自定义字段筛选的条件（S-36a）：{@code value} 为空只要求该列有值。 */
    public TaskQueryCriteria withCustomField(String key, String value) {
        return new TaskQueryCriteria(filters, sort, page, keyword,
            key == null || key.isBlank() ? null : new CustomFieldFilter(key, value));
    }

    /** 不限条件、不分页（等价于旧的全量列表调用）。 */
    public static TaskQueryCriteria unpaged() {
        return new TaskQueryCriteria(Filters.none(), List.of(), Page.unpaged());
    }

    /** 是否分页取数；false 时仓储返回整计划。 */
    public boolean paged() {
        return page.paged();
    }

    /** 分页条数上限 {@code limit}；不分页返回 0（SQL 不拼 LIMIT）。 */
    public int limit() {
        return page.paged() ? page.limit() : 0;
    }

    /** 偏移量（不分页恒为 0）。 */
    public int offset() {
        return page.offset();
    }

    /**
     * 拼 ORDER BY 文本：只由枚举列名与固定关键字（ASC/DESC/NULLS LAST）组成，
     * 用户输入的任何字符都进不来。
     *
     * <p>末尾一定追加 {@code id ASC}：只按 plan_start 排序时同一时刻有几百行，
     * 没有唯一的破平键，翻页会重复/漏行（PG 对等值行的顺序不保证稳定）。
     *
     * <p>空值一律排最后：未排期任务（plan_start 为 null）按时间排序时不该占满第一页。
     */
    public String orderBy() {
        StringBuilder sb = new StringBuilder();
        for (SortSpec spec : sort) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(spec.field().column()).append(spec.desc() ? " DESC" : " ASC")
                .append(" NULLS LAST");
        }
        if (sb.length() == 0) {
            sb.append("level ASC, sort_no ASC");
        }
        return sb.append(", id ASC").toString();
    }

    /**
     * 筛选条件。
     *
     * <p>布尔项用包装类型而不是 boolean：{@code null}=不限，{@code false}=只看非。
     * 用基本类型会把「不限」和「只看非」混成一件事，里程碑筛选永远返回错的一半。
     *
     * @param statuses   状态多选（空=不限）
     * @param ownerId    负责人
     * @param stageId    阶段
     * @param milestone  是否里程碑
     * @param timeLocked 是否被锁定
     * @param critical   是否关键任务
     * @param planStart  计划开始时间区间（含两端）
     * @param deadline   截止时间区间（含两端；「本周到期」「已逾期」在 Web 层换算成区间）
     */
    public record Filters(List<String> statuses, Long ownerId, Long stageId,
                          Boolean milestone, Boolean timeLocked, Boolean critical,
                          Range planStart, Range deadline) {

        public Filters {
            statuses = statuses == null ? List.of() : List.copyOf(statuses);
            planStart = planStart == null ? Range.all() : planStart;
            deadline = deadline == null ? Range.all() : deadline;
        }

        /** 不限条件。 */
        public static Filters none() {
            return new Filters(List.of(), null, null, null, null, null, null, null);
        }

        /** 只按状态筛选（列表页最常用的一组）。 */
        public static Filters ofStatus(List<String> statuses) {
            return new Filters(statuses, null, null, null, null, null, null, null);
        }

        /** 只按负责人筛选。 */
        public static Filters ofOwner(Long ownerId) {
            return new Filters(List.of(), ownerId, null, null, null, null, null, null);
        }
    }

    /**
     * 自定义字段筛选（S-36a，需求 4.17.1「自定义字段」一项）。
     *
     * <p>口径：按该列**显示文本**做不分大小写的包含匹配（{@code value} 为空=该列有非空值）；
     * 列键长度与 {@code meta_custom_field.field_key varchar(50)} 一致，超长一律拒。
     * 键与值都只以绑定参数进 SQL（{@code values ->> #{cf.key}}），不参与文本拼接。
     *
     * @param key   列键（必填）
     * @param value 值文本片段；null 或空白=只要该列有值
     */
    public record CustomFieldFilter(String key, String value) {

        /** 列键长度上限，与 {@code meta_custom_field.field_key} 一致。 */
        public static final int MAX_KEY_LENGTH = 50;

        /** 值片段长度上限：与关键词同数量级，过长只会拖慢全表扫描。 */
        public static final int MAX_VALUE_LENGTH = 100;

        public CustomFieldFilter {
            key = key == null ? null : key.trim();
            if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
                throw new IllegalArgumentException("自定义字段列键不能为空且不超过 50 字符");
            }
            value = value == null || value.isBlank() ? null : value.trim();
            if (value != null && value.length() > MAX_VALUE_LENGTH) {
                throw new IllegalArgumentException("自定义字段值片段不超过 100 字符");
            }
        }
    }

    /**
     * 闭区间（两端均可为 null=不限）。
     *
     * @param from 起点（含）
     * @param to   终点（含）
     */
    public record Range(Instant from, Instant to) {

        /** 不限。 */
        public static Range all() {
            return new Range(null, null);
        }
    }

    /**
     * 排序键。
     *
     * @param field 字段（白名单枚举）
     * @param desc  true=降序
     */
    public record SortSpec(Field field, boolean desc) {

        public SortSpec {
            if (field == null) {
                throw new IllegalArgumentException("排序字段不能为空");
            }
        }
    }

    /**
     * 可排序字段白名单：枚举名对外（Web 参数），列名对内（SQL）。
     */
    public enum Field {
        STAGE("stage_id"),
        OWNER("owner_id"),
        STATUS("status"),
        START("plan_start"),
        FINISH("plan_finish"),
        DEADLINE("deadline"),
        DURATION("duration_minutes"),
        PROGRESS("progress"),
        NAME("name");

        private final String column;

        Field(String column) {
            this.column = column;
        }

        /** 对应的物理列名。 */
        public String column() {
            return column;
        }
    }

    /**
     * 分页参数。
     *
     * <p>{@code size<=0} 表示不分页：旧的甘特/导出调用方不传分页，行为必须与改造前一致。
     * 超过 {@link #MAX_SIZE} 的 size 夹到上限而不是报错——翻页请求夹住只是少给几行，
     * 报错会把整页打成空白。
     *
     * @param page 页码（从 1 起）
     * @param size 每页条数（0=不分页）
     */
    public record Page(int page, int size) {

        /** 单页上限：10 万行计划下 500 行响应约 300KB，再大首屏就守不住 2s。 */
        public static final int MAX_SIZE = 500;

        public Page {
            page = page < 1 ? 1 : page;
            size = size > MAX_SIZE ? MAX_SIZE : size;
        }

        /** 不分页。 */
        public static Page unpaged() {
            return new Page(1, 0);
        }

        /** 是否分页。 */
        public boolean paged() {
            return size > 0;
        }

        /** 偏移量。 */
        public int offset() {
            return paged() ? (page - 1) * size : 0;
        }

        /** 每页条数。 */
        public int limit() {
            return size;
        }
    }
}
