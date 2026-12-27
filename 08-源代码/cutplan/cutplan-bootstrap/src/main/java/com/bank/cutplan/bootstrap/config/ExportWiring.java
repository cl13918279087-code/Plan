package com.bank.cutplan.bootstrap.config;

import com.bank.cutplan.application.io.ExportService;
import com.bank.cutplan.application.io.PlanPdfExportService;
import com.bank.cutplan.infrastructure.excel.DefaultPlanExporter;
import com.bank.cutplan.infrastructure.excel.PoiTemplateRenderer;
import com.bank.cutplan.infrastructure.io.persistence.ExportJobMapper;
import com.bank.cutplan.infrastructure.io.persistence.ExportTemplateMapper;
import com.bank.cutplan.infrastructure.io.persistence.LocalObjectStorage;
import com.bank.cutplan.infrastructure.io.persistence.MappingConfigMapper;
import com.bank.cutplan.infrastructure.io.persistence.MyBatisExportJobRepository;
import com.bank.cutplan.infrastructure.io.persistence.MyBatisExportTemplateRepository;
import com.bank.cutplan.infrastructure.io.persistence.MyBatisMappingConfigRepository;
import com.bank.cutplan.infrastructure.mq.JacksonMessagePayloadDecoder;
import com.bank.cutplan.infrastructure.pdf.GanttPdfPlanExporter;
import com.bank.cutplan.io.domain.repository.ExportJobRepository;
import com.bank.cutplan.io.domain.repository.ExportTemplateRepository;
import com.bank.cutplan.io.domain.repository.MappingConfigRepository;
import com.bank.cutplan.plan.domain.repository.PlanMemberRepository;
import com.bank.cutplan.io.domain.repository.ObjectStorage;
import com.bank.cutplan.io.domain.repository.PlanExporter;
import com.bank.cutplan.io.domain.repository.PlanPdfExporter;
import com.bank.cutplan.messaging.domain.MessagePayloadDecoder;
import com.bank.cutplan.messaging.domain.MessagePayloadEncoder;
import com.bank.cutplan.messaging.domain.repository.MessageTable;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 组合根：导出相关装配（T-S4-03）。
 *
 * <p>对象存储目前用本地磁盘实现：真实 MinIO 要到 S5-01 联调时才有 endpoint 与凭据，
 * 但「导出 → 存文件 → 下载」这条链路必须先跑通，所以先把同一端口用本地磁盘实现一遍，
 * 生产换成 MinIO 实现即可，用例层一行不用改。
 */
@Configuration
@MapperScan("com.bank.cutplan.infrastructure.io.persistence")
public class ExportWiring {

    @Bean
    public ExportTemplateRepository exportTemplateRepository(ExportTemplateMapper mapper) {
        return new MyBatisExportTemplateRepository(mapper);
    }

    @Bean
    public MappingConfigRepository mappingConfigRepository(MappingConfigMapper mapper) {
        return new MyBatisMappingConfigRepository(mapper);
    }

    @Bean
    public ExportJobRepository exportJobRepository(ExportJobMapper mapper) {
        return new MyBatisExportJobRepository(mapper);
    }

    @Bean
    public ObjectStorage objectStorage(
        @Value("${cutplan.export.storage-dir:./data/exports}") String storageDir) {
        return new LocalObjectStorage(storageDir);
    }

    @Bean
    public PoiTemplateRenderer poiTemplateRenderer(
            @Value("${cutplan.export.tmp-dir:data/tmp/poi}") String tmpDir) {
        return new PoiTemplateRenderer(PoiTemplateRenderer.DEFAULT_WINDOW_SIZE,
                                       java.nio.file.Paths.get(tmpDir));
    }

    @Bean
    public PlanExporter planExporter(TaskRepository taskRepository,
                                     ExportTemplateRepository templateRepository,
                                     ObjectStorage objectStorage,
                                     PoiTemplateRenderer renderer) {
        return new DefaultPlanExporter(taskRepository, templateRepository, objectStorage, renderer);
    }

    @Bean
    public PlanPdfExporter planPdfExporter() {
        return new GanttPdfPlanExporter();
    }

    @Bean
    public PlanPdfExportService planPdfExportService(
        com.bank.cutplan.plan.domain.repository.PlanRepository planRepository,
        TaskRepository taskRepository, PlanPdfExporter planPdfExporter) {
        return new PlanPdfExportService(planRepository, taskRepository, planPdfExporter);
    }

    @Bean
    public MessagePayloadDecoder messagePayloadDecoder() {
        return new JacksonMessagePayloadDecoder();
    }

    @Bean
    public ExportService exportService(ExportJobRepository jobRepository,
                                       MessageTable messageTable,
                                       MessagePayloadEncoder payloadEncoder,
                                       PlanExporter planExporter,
                                       ObjectStorage objectStorage,
                                       PlanMemberRepository memberRepository) {
        return new ExportService(jobRepository, messageTable, payloadEncoder, planExporter,
            objectStorage, memberRepository);
    }
}
