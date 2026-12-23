package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.infrastructure.support.PostgresTestSupport;
import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.MappingConfig;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 字段映射配置持久化（T-S4-01）。
 *
 * <p>映射配置决定「模板的哪个单元格对应哪个业务字段」，它是导入的唯一解释器：
 * 读错一格，整份导入的数据就错位一格，而且**不会报错**（都能写进去）。
 * 所以这里钉住三件事：jsonb 往返不丢顺序、指纹不匹配时不复用旧配置、脏 JSON 明确报错。
 */
@DisplayName("MappingConfigMapper")
class MappingConfigMapperIT {

    private static SqlSessionFactory factory;

    private SqlSession session;
    private MappingConfigMapper mapper;

    @BeforeAll
    static void initSchema() {
        PostgresTestSupport.migrate();
        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver",
            PostgresTestSupport.url(), PostgresTestSupport.username(),
            PostgresTestSupport.password());
        Configuration cfg = new Configuration(
            new Environment("it", new JdbcTransactionFactory(), ds));
        try (InputStream in = MappingConfigMapperIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(MappingConfigMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement()) {
            st.execute("TRUNCATE TABLE io_mapping_config RESTART IDENTITY CASCADE");
            // 映射配置有外键指向导出模板：先造两张模板（模板 7、8）
            st.execute("TRUNCATE TABLE io_export_template RESTART IDENTITY CASCADE");
            for (long id = 7; id <= 8; id++) {
                st.execute("INSERT INTO io_export_template (id, template_name, file_token,"
                    + " fingerprint, created_by) VALUES (" + id + ", '模板" + id + "',"
                    + " 'templates/" + id + ".xlsx', '" + FP_A + "', 1001)");
            }
        }
        session = factory.openSession(true);
        mapper = session.getMapper(MappingConfigMapper.class);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private static final String FP_A =
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    private MappingConfig sample(String fingerprint) {
        return MappingConfig.of(7L, fingerprint, List.of(
            new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT),
            new MappingConfig.CellMapping("D5", "name", CellType.TEXT),
            new MappingConfig.CellMapping("E5", "plan_start", CellType.DATETIME)), 1001L);
    }

    private Long save(MappingConfig config) {
        MappingConfigMapper.MappingConfigRow row = MappingConfigMapper.MappingConfigRow.of(config);
        mapper.insert(row);
        return row.id;
    }

    @Test
    @DisplayName("新增：主键回填，jsonb 往返保序（顺序即导出列序）")
    void insertAndReadBack() {
        Long id = save(sample(FP_A));
        assertThat(id).isNotNull();

        List<MappingConfigMapper.MappingConfigRow> rows = mapper.findByTemplate(7L);

        assertThat(rows).hasSize(1);
        MappingConfig loaded = rows.get(0).toDomain();
        assertThat(loaded.id()).isEqualTo(id);
        assertThat(loaded.templateId()).isEqualTo(7L);
        assertThat(loaded.templateFingerprint()).isEqualTo(FP_A);
        assertThat(loaded.cells()).extracting(MappingConfig.CellMapping::cell)
            .containsExactly("C5", "D5", "E5");
        assertThat(loaded.cells().get(2).type()).isEqualTo(CellType.DATETIME);
    }

    @Test
    @DisplayName("按指纹取最新一份：同一模板改版多次后不能拿到旧映射")
    void findsLatestByFingerprint() {
        save(sample(FP_A));
        MappingConfig newer = MappingConfig.of(7L, FP_A, List.of(
            new MappingConfig.CellMapping("F5", "owner", CellType.TEXT)), 1001L);
        Long newerId = save(newer);

        MappingConfigMapper.MappingConfigRow row = mapper.findByTemplateAndFingerprint(7L, FP_A);

        assertThat(row.id).isEqualTo(newerId);
        assertThat(row.toDomain().cells()).extracting(MappingConfig.CellMapping::field)
            .containsExactly("owner");
    }

    @Test
    @DisplayName("指纹不同：查不到（模板换版后旧映射不可套用，必须重新映射）")
    void fingerprintMismatchReturnsNull() {
        save(sample(FP_A));

        String otherFp =
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        assertThat(mapper.findByTemplateAndFingerprint(7L, otherFp)).isNull();
    }

    @Test
    @DisplayName("按模板列出：同模板多版本按时间倒序，最新在前")
    void listsByTemplateDesc() {
        Long first = save(sample(FP_A));
        Long second = save(MappingConfig.of(7L, FP_A, List.of(
            new MappingConfig.CellMapping("G5", "stage", CellType.TEXT)), 1001L));

        assertThat(mapper.findByTemplate(7L)).extracting(r -> r.id)
            .containsExactly(second, first);
    }

    @Test
    @DisplayName("模板隔离：别的模板的映射不串进来（串了就会按错的单元格导入）")
    void isolatedByTemplate() {
        save(sample(FP_A));
        MappingConfigMapper.MappingConfigRow other =
            MappingConfigMapper.MappingConfigRow.of(
                MappingConfig.of(8L, FP_A, List.of(
                    new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT)), 1001L));
        mapper.insert(other);

        assertThat(mapper.findByTemplate(7L)).hasSize(1);
        assertThat(mapper.findByTemplate(8L)).hasSize(1);
    }

    @Test
    @DisplayName("mapping_json 是空数组：还原时被领域校验拒绝（空映射等于全丢，不能当合法配置用）")
    void emptyMappingRejected() throws Exception {
        insertRaw("'[]'::jsonb");

        assertThatThrownBy(() -> mapper.findByTemplate(7L).get(0).toDomain())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("字段映射不能为空");
    }

    @Test
    @DisplayName("mapping_json 存了非数组 JSON：明确抛反序列化失败，不静默当空（空映射导入等于全丢）")
    void malformedJsonFailsLoudly() throws Exception {
        insertRaw("'{\"cell\":\"C5\"}'::jsonb");

        assertThatThrownBy(() -> mapper.findByTemplate(7L).get(0).toDomain())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("反序列化");
    }

    @Test
    @DisplayName("行载体对 null 的兜底：templateId/createdBy 为空时落 0，不 NPE（防御性，真库造不出）")
    void rowCarrierDefaultsOnNulls() {
        MappingConfigMapper.MappingConfigRow row = new MappingConfigMapper.MappingConfigRow();
        row.templateFingerprint = FP_A;
        row.mappingJson = MappingConfigMapper.MappingConfigRow.cellsToJson(List.of(
            new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT)));

        MappingConfig loaded = row.toDomain();

        assertThat(loaded.templateId()).isZero();
        assertThat(loaded.createdBy()).isZero();
        assertThat(loaded.createdAt()).isNull();
    }

    @Test
    @DisplayName("cellsToJson / cellsFromJson 走同一条实现：排查脚本用的就是生产解析器")
    void jsonHelpersRoundTrip() {
        List<MappingConfig.CellMapping> cells = sample(FP_A).cells();

        String json = MappingConfigMapper.MappingConfigRow.cellsToJson(cells);
        List<MappingConfig.CellMapping> back =
            MappingConfigMapper.MappingConfigRow.cellsFromJson(json);

        assertThat(back).isEqualTo(cells);
    }

    /** 直接插一行，绕开领域校验造出「历史/脏数据」形态。 */
    private Long insertRaw(String jsonExpr) throws Exception {
        try (Connection c = DriverManager.getConnection(PostgresTestSupport.url(),
            PostgresTestSupport.username(), PostgresTestSupport.password());
             Statement st = c.createStatement();
             var rs = st.executeQuery("INSERT INTO io_mapping_config (template_id,"
                 + " template_fingerprint, mapping_json, created_by) VALUES (7, '" + FP_A + "', "
                 + jsonExpr + ", 1) RETURNING id")) {
            rs.next();
            return rs.getLong(1);
        }
    }
}