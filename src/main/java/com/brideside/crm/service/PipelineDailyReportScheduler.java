package com.brideside.crm.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class PipelineDailyReportScheduler {

    private static final Logger log = LoggerFactory.getLogger(PipelineDailyReportScheduler.class);

    private final PipelineDailyReportService reportService;

    @Value("${app.reports.pipeline.enabled:false}")
    private boolean enabled;

    public PipelineDailyReportScheduler(PipelineDailyReportService reportService) {
        this.reportService = reportService;
    }

    @PostConstruct
    public void logConfig() {
        log.info("Pipeline daily report scheduler config: enabled={}", enabled);
    }

    @Scheduled(cron = "${app.reports.pipeline.cron:0 0 11 * * *}", zone = "${app.reports.timezone:Asia/Kolkata}")
    public void sendReport() {
        if (!enabled) {
            return;
        }
        List<String> recipients = reportService.recipientEmails();
        if (recipients.isEmpty()) {
            log.warn("Pipeline daily report enabled but no recipient is configured");
            return;
        }
        log.info("Sending pipeline daily report to {} recipient(s)", recipients.size());
        try {
            reportService.sendReportToAdmins();
        } catch (Exception ex) {
            log.error("Failed to send pipeline daily report", ex);
        }
    }
}
