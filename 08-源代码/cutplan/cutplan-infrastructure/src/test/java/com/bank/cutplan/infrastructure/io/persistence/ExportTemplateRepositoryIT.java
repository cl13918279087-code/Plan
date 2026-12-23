package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.io.domain.model.CellType;
import com.bank.cutplan.io.domain.model.ExportTemplate;
import com.bank.cutplan.io.domain.model.MappingConfig;
import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import com.bank.cutplan.io.domain.repository.MappingConfigRepository;
import com.bank.cutplan.shared.BusinessException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出模板与映射配置集成测试（T-S4-01），跑真实 PostgreSQL。
 *
 * <p>要验三件只有真库才能确认的事：jsonb 里的映射数组能原样存取、
 * 按「模板 + 指纹」能唯一定位到当前可用的映射、模板改版后旧映射确实取不到
 * （这就是「模板指纹变更时提示重新映射」的落点）。
 */
class ExportTemplateRepositoryIT {

    private static final String URL = com.bank.cutplan.infrastructure.support.PostgresTestSupport.url();
    private static final String USER = com.bank.cutplan.infrastructure.support.PostgresTestSupport.username();
    private static final String PASSWORD = com.bank.cutplan.infrastructure.support.PostgresTestSupport.password();
    private static final long PLAN_ID = 1024L;
    private static final String FINGERPRINT = "a".repeat(64);
    private static final String OTHER_FINGERPRINT = "b".repeat(64);

    private static SqlSessionFactory factory;

    private SqlSession session;
    private ExportTemplateRepository templateRepo;
    private MappingConfigRepository mappingRepo;

    @BeforeAll
    static void initSchema() {
        Flyway.configure()
            .dataSource(URL, USER, PASSWORD)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .load()
            .migrate();

        UnpooledDataSource ds = new UnpooledDataSource("org.postgresql.Driver", URL, USER, PASSWORD);
        Configuration cfg = new Configuration(
            new Environment("test", new JdbcTransactionFactory(), ds));
        try (InputStream in = ExportTemplateRepositoryIT.class.getClassLoader()
            .getResourceAsStream("mapper/TaskMapper.xml")) {
            new XMLMapperBuilder(in, cfg, "mapper/TaskMapper.xml", cfg.getSqlFragments()).parse();
        } catch (Exception e) {
            throw new IllegalStateException("TaskMapper.xml 加载失败", e);
        }
        cfg.addMapper(ExportTemplateMapper.class);
        cfg.addMapper(MappingConfigMapper.class);
        factory = new SqlSessionFactoryBuilder().build(cfg);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            // 映射有外键指向模板，删模板前先删映射
            st.execute("DELETE FROM io_mapping_config");
            st.execute("DELETE FROM io_export_template");
        }
        session = factory.openSession(true);
        templateRepo = new MyBatisExportTemplateRepository(
            session.getMapper(ExportTemplateMapper.class));
        mappingRepo = new MyBatisMappingConfigRepository(
            session.getMapper(MappingConfigMapper.class));
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    @Test
    @DisplayName("插入模板：主键回填，字段原样落库")
    void insertTemplate() {
        ExportTemplate saved = templateRepo.save(template(PLAN_ID, FINGERPRINT));

        assertThat(saved.id()).isNotNull();
        ExportTemplate loaded = templateRepo.findById(saved.id()).orElseThrow();
        assertThat(loaded.templateName()).isEqualTo("投产分时模板");
        assertThat(loaded.planId()).isEqualTo(PLAN_ID);
        assertThat(loaded.anchorCell()).isEqualTo("A5");
        assertThat(loaded.headerRow()).isEqualTo(4);
        assertThat(loaded.fingerprint()).isEqualTo(FINGERPRINT);
        assertThat(loaded.created().by()).isEqualTo(1001L);
    }

    @Test
    @DisplayName("计划模板与全局模板分开列")
    void listsPlanAndGlobalTemplatesSeparately() {
        templateRepo.save(template(PLAN_ID, FINGERPRINT));
        templateRepo.save(template(null, OTHER_FINGERPRINT));

        assertThat(templateRepo.findByPlan(PLAN_ID)).hasSize(1);
        assertThat(templateRepo.findByPlan(null)).hasSize(1);
        assertThat(templateRepo.findByPlan(null).get(0).planId()).isNull();
    }

    @Test
    @DisplayName("映射存进 jsonb 能原样取回（单元格、字段、类型）")
    void mappingRoundTrip() {
        ExportTemplate saved = templateRepo.save(template(PLAN_ID, FINGERPRINT));
        mappingRepo.save(mapping(saved.id(), FINGERPRINT));

        List<MappingConfig> all = mappingRepo.findByTemplate(saved.id());

        assertThat(all).hasSize(1);
        MappingConfig config = all.get(0);
        assertThat(config.templateFingerprint()).isEqualTo(FINGERPRINT);
        assertThat(config.cells()).hasSize(2);
        assertThat(config.cells().get(0).cell()).isEqualTo("C5");
        assertThat(config.cells().get(0).field()).isEqualTo("task_id");
        assertThat(config.cells().get(0).type()).isEqualTo(CellType.TEXT);
        assertThat(config.cells().get(1).type()).isEqualTo(CellType.DATE);
    }

    @Test
    @DisplayName("按模板 + 指纹取映射：指纹对不上就取不到")
    void findsMappingByFingerprint() {
        ExportTemplate saved = templateRepo.save(template(PLAN_ID, FINGERPRINT));
        mappingRepo.save(mapping(saved.id(), FINGERPRINT));

        assertThat(mappingRepo.findByTemplateAndFingerprint(saved.id(), FINGERPRINT)).isPresent();
        assertThat(mappingRepo.findByTemplateAndFingerprint(saved.id(), OTHER_FINGERPRINT)).isEmpty();
    }

    @Test
    @DisplayName("模板改了：旧映射不再适用，提示重新映射")
    void changedTemplateInvalidatesMapping() {
        ExportTemplate saved = templateRepo.save(template(PLAN_ID, FINGERPRINT));
        mappingRepo.save(mapping(saved.id(), FINGERPRINT));

        // 用户传了一份新模板，指纹变了
        ExportTemplate newVersion = templateRepo.save(template(PLAN_ID, OTHER_FINGERPRINT));

        assertThat(mappingRepo.findByTemplateAndFingerprint(saved.id(), newVersion.fingerprint()))
            .isEmpty();
        MappingConfig stale = mappingRepo.findByTemplateAndFingerprint(saved.id(), FINGERPRINT)
            .orElseThrow();
        assertThatThrownBy(() -> stale.requireApplicable(newVersion.fingerprint()))
            .isInstanceOf(BusinessException.class);
    }

    private static ExportTemplate template(Long planId, String fingerprint) {
        ExportTemplate.Descriptor descriptor = new ExportTemplate.Descriptor("投产分时模板", planId,
            "bucket/template.xlsx", "A5", 4, fingerprint);
        return ExportTemplate.create(descriptor,
            new ExportTemplate.Created(Instant.now(), 1001L));
    }

    private static MappingConfig mapping(long templateId, String fingerprint) {
        return MappingConfig.of(templateId, fingerprint, List.of(
            new MappingConfig.CellMapping("C5", "task_id", CellType.TEXT),
            new MappingConfig.CellMapping("D5", "plan_start", CellType.DATE)), 1001L);
    }
}
