package com.brideside.crm.service;

import com.brideside.crm.entity.DealLostReason;
import com.brideside.crm.entity.DealSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class PipelineDailyReportService {

    private static final Logger log = LoggerFactory.getLogger(PipelineDailyReportService.class);
    private static final DateTimeFormatter PRETTY_DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PRETTY_DATE_TIME = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final JdbcTemplate jdbcTemplate;
    private final EmailService emailService;
    private final ZoneId reportZone;
    private final String recipients;

    public PipelineDailyReportService(
            JdbcTemplate jdbcTemplate,
            EmailService emailService,
            org.springframework.core.env.Environment env
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.emailService = emailService;
        this.reportZone = ZoneId.of(env.getProperty("app.reports.timezone", "Asia/Kolkata"));
        this.recipients = env.getProperty("app.reports.pipeline.recipients", "");
    }

    public void sendReportToAdmins() {
        LocalDate reportDate = LocalDate.now(reportZone).minusDays(1);
        for (String email : recipientEmails()) {
            try {
                sendReportTo(email, reportDate);
            } catch (Exception ex) {
                log.error("Failed to send pipeline daily report to {}", email, ex);
            }
        }
    }

    public List<String> recipientEmails() {
        if (recipients == null || recipients.isBlank()) {
            return List.of();
        }
        java.util.LinkedHashSet<String> emails = new java.util.LinkedHashSet<>();
        for (String part : recipients.split(",")) {
            String email = part.trim();
            if (!email.isEmpty()) {
                emails.add(email);
            }
        }
        return List.copyOf(emails);
    }

    public void sendReportTo(String toEmail, LocalDate reportDate) {
        Objects.requireNonNull(toEmail, "toEmail");
        Objects.requireNonNull(reportDate, "reportDate");
        LocalDateTime start = reportDate.atStartOfDay();
        LocalDateTime end = reportDate.plusDays(1).atStartOfDay();
        String subject = "Daily CRM report — " + reportDate.plusDays(1).format(PRETTY_DATE);
        String html = buildHtml(reportDate, start, end);
        String plain = "Daily CRM report. Open this email in a mail app that shows tables.";
        emailService.sendHtmlEmail(toEmail, subject, html, plain);
    }

    public List<String> adminEmails() {
        return jdbcTemplate.query(
                """
                SELECT u.email
                FROM users u
                INNER JOIN roles r ON r.id = u.role_id
                WHERE r.name = 'ADMIN'
                  AND u.active = 1
                  AND u.email IS NOT NULL
                  AND TRIM(u.email) <> ''
                ORDER BY u.email
                """,
                (rs, rowNum) -> rs.getString(1)
        );
    }

    private String buildHtml(LocalDate reportDate, LocalDateTime start, LocalDateTime end) {
        List<PipelineRow> pipelines = loadPipelines();
        Map<Long, Integer> created = countCreated(start, end);
        Map<Long, Map<String, Integer>> createdBySource = countCreatedBySource(start, end);
        Map<Long, Integer> diverted = countDivertedFrom(start, end);
        Map<Long, int[]> status = countStatus();
        List<WonRow> won = loadWon(start, end);
        LostSection lost = loadLost(start, end);

        String sentOn = reportDate.plusDays(1).format(PRETTY_DATE);
        int createdTotal = created.values().stream().mapToInt(Integer::intValue).sum();
        int divertedTotal = diverted.values().stream().mapToInt(Integer::intValue).sum();
        int lostTotal = lost.rows.stream().mapToInt(row -> row.total).sum();

        StringBuilder html = new StringBuilder();
        html.append("<div style=\"display:none;max-height:0;overflow:hidden;\">Daily CRM report ")
                .append(esc(sentOn)).append(".</div>");
        html.append("<table role=\"presentation\" width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" style=\"background:#f6f5f3;\">");
        html.append("<tr><td align=\"center\" style=\"padding:32px 12px;\">");
        html.append("<table role=\"presentation\" width=\"1100\" cellspacing=\"0\" cellpadding=\"0\" style=\"width:100%;max-width:1100px;background:#ffffff;border:1px solid #e6e4e1;\">");
        html.append("<tr><td style=\"background:#1c1917;height:3px;font-size:0;line-height:0;\">&nbsp;</td></tr>");

        html.append("<tr><td style=\"padding:32px 32px 4px;\">");
        html.append("<div style=\"font-family:Arial,sans-serif;font-size:22px;font-weight:bold;line-height:1.3;color:#1c1917;\">Daily CRM report</div>");
        html.append("<div style=\"font-family:Arial,sans-serif;font-size:15px;font-weight:bold;color:#1c1917;margin-top:8px;\">").append(esc(sentOn)).append("</div>");
        html.append("</td></tr>");

        html.append("<tr><td style=\"padding:22px 32px 0;\">");
        html.append(summaryTable(createdTotal, divertedTotal, won.size(), lostTotal));
        html.append("</td></tr>");

        List<String> sourceKeys = new ArrayList<>();
        List<String> sourceHeaders = new ArrayList<>();
        for (DealSource source : DealSource.values()) {
            if (source == DealSource.TBS) {
                continue;
            }
            sourceKeys.add(source.name());
            sourceHeaders.add(source.getDisplayName());
        }
        boolean unspecifiedSource = createdBySource.values().stream()
                .anyMatch(counts -> counts.getOrDefault("", 0) > 0);
        if (unspecifiedSource) {
            sourceKeys.add("");
            sourceHeaders.add("Not specified");
        }
        List<String> createdHeaders = new ArrayList<>();
        createdHeaders.add("Pipeline");
        createdHeaders.add("Created");
        createdHeaders.addAll(sourceHeaders);
        createdHeaders.add("Diverted");
        boolean[] createdAlign = new boolean[createdHeaders.size()];
        for (int i = 1; i < createdAlign.length; i++) {
            createdAlign[i] = true;
        }
        int[] sourceTotals = new int[sourceKeys.size()];
        List<String[]> createdRows = new ArrayList<>();
        for (PipelineRow pipeline : pipelines) {
            Map<String, Integer> bySource = createdBySource.getOrDefault(pipeline.id, Map.of());
            List<String> cells = new ArrayList<>();
            cells.add(esc(pipeline.name));
            cells.add(String.valueOf(created.getOrDefault(pipeline.id, 0)));
            for (int i = 0; i < sourceKeys.size(); i++) {
                int count = bySource.getOrDefault(sourceKeys.get(i), 0);
                sourceTotals[i] += count;
                cells.add(String.valueOf(count));
            }
            cells.add(String.valueOf(diverted.getOrDefault(pipeline.id, 0)));
            createdRows.add(cells.toArray(String[]::new));
        }
        List<String> createdTotalCells = new ArrayList<>();
        createdTotalCells.add("Total");
        createdTotalCells.add(String.valueOf(createdTotal));
        for (int total : sourceTotals) {
            createdTotalCells.add(String.valueOf(total));
        }
        createdTotalCells.add(String.valueOf(divertedTotal));
        createdRows.add(createdTotalCells.toArray(String[]::new));
        openSection(html, "Deals created and diverted", null);
        appendDataTable(html,
                createdHeaders.toArray(String[]::new),
                createdRows,
                createdAlign,
                true,
                null,
                createdHeaders.size() - 1,
                null);
        closeSection(html, null);

        List<String[]> statusRows = new ArrayList<>();
        int wonNow = 0;
        int inProgressNow = 0;
        int lostNow = 0;
        for (PipelineRow pipeline : pipelines) {
            int[] counts = status.getOrDefault(pipeline.id, new int[3]);
            wonNow += counts[0];
            inProgressNow += counts[1];
            lostNow += counts[2];
            statusRows.add(new String[]{
                    esc(pipeline.name),
                    String.valueOf(counts[0]),
                    String.valueOf(counts[1]),
                    String.valueOf(counts[2])
            });
        }
        statusRows.add(new String[]{"Total", String.valueOf(wonNow), String.valueOf(inProgressNow), String.valueOf(lostNow)});
        openSection(html, "Pipeline status", null);
        appendDataTable(html,
                new String[]{"Pipeline", "Won", "In progress", "Lost"},
                statusRows,
                new boolean[]{false, true, true, true},
                true,
                null,
                -1,
                null);
        closeSection(html, null);

        openSection(html, "Won deals", "#f3faf4");
        if (won.isEmpty()) {
            html.append("<p style=\"font-family:Arial,sans-serif;font-size:13px;color:#44403c;margin:0;\">No deals were won on this date.</p>");
        } else {
            List<String[]> wonRows = new ArrayList<>();
            for (WonRow row : won) {
                wonRows.add(new String[]{
                        esc(row.pipeline),
                        esc(row.dealName),
                        esc(row.weddingDate),
                        esc(row.instagramId),
                        esc(row.phone),
                        esc(row.source),
                        money(row.value),
                        money(row.commission),
                        esc(row.wonAt)
                });
            }
            appendDataTable(html,
                    new String[]{"Pipeline", "Deal", "Wedding date", "Instagram", "Phone", "Source", "Value", "Commission", "Won"},
                    wonRows,
                    new boolean[]{false, false, false, false, false, false, true, true, false},
                    false,
                    null,
                    -1,
                    null);
        }
        closeSection(html, null);

        openSection(html, "Lost deals", "#f6d0d0");
        if (lost.rows.isEmpty()) {
            html.append("<p style=\"font-family:Arial,sans-serif;font-size:13px;color:#44403c;margin:0;\">No deals were lost on this date.</p>");
        } else {
            List<String> headers = new ArrayList<>();
            headers.add("Pipeline");
            headers.add("Lost");
            headers.addAll(lost.reasonHeaders);
            boolean[] right = new boolean[headers.size()];
            for (int i = 1; i < right.length; i++) {
                right[i] = true;
            }
            int[] reasonTotals = new int[lost.reasonKeys.size()];
            List<String[]> lostRows = new ArrayList<>();
            for (LostRow row : lost.rows) {
                List<String> cells = new ArrayList<>();
                cells.add(esc(row.pipeline));
                cells.add(String.valueOf(row.total));
                for (int i = 0; i < lost.reasonKeys.size(); i++) {
                    int count = row.byReason.getOrDefault(lost.reasonKeys.get(i), 0);
                    reasonTotals[i] += count;
                    cells.add(count > 0 ? String.valueOf(count) : "");
                }
                lostRows.add(cells.toArray(String[]::new));
            }
            List<String> totalCells = new ArrayList<>();
            totalCells.add("Total");
            totalCells.add(String.valueOf(lostTotal));
            for (int total : reasonTotals) {
                totalCells.add(total > 0 ? String.valueOf(total) : "");
            }
            lostRows.add(totalCells.toArray(String[]::new));
            appendDataTable(html, headers.toArray(String[]::new), lostRows, right, true, "#f6d0d0", -1, "#f3c4c4");
        }
        closeSection(html, null);

        html.append("<tr><td style=\"padding:0 0 28px;\"></td></tr>");
        html.append("</table></td></tr></table>");
        return html.toString();
    }

    private static String summaryTable(int created, int diverted, int won, int lost) {
        String[] labels = {"Created", "Diverted", "Won", "Lost"};
        int[] values = {created, diverted, won, lost};
        String[] accents = {"#2f7d45", "#c4a035", "#2f7d45", "#b94a4a"};
        String[] numberColors = {"#1c1917", "#1c1917", "#1c1917", "#8f2d2d"};
        StringBuilder table = new StringBuilder();
        table.append("<div style=\"font-family:Arial,sans-serif;font-size:12px;letter-spacing:1px;font-weight:bold;color:#5c6560;margin:0 0 10px;\">SUMMARY</div>");
        table.append("<table width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" style=\"border-collapse:separate;border-spacing:10px 0;width:100%;\">");
        table.append("<tr>");
        for (int i = 0; i < labels.length; i++) {
            table.append("<td width=\"25%\" style=\"width:25%;background:#ffffff;border:1px solid #d7e5da;border-top:4px solid ")
                    .append(accents[i])
                    .append(";padding:14px 16px;font-family:Arial,sans-serif;\">");
            table.append("<div style=\"font-size:11px;letter-spacing:1px;font-weight:bold;color:#5c6560;\">")
                    .append(labels[i].toUpperCase(java.util.Locale.ENGLISH)).append("</div>");
            table.append("<div style=\"font-size:30px;line-height:1.1;font-weight:bold;color:")
                    .append(numberColors[i]).append(";margin-top:8px;\">")
                    .append(values[i]).append("</div>");
            table.append("</td>");
        }
        return table.append("</tr></table>").toString();
    }

    private static void openSection(StringBuilder html, String title, String tint) {
        String accent = "#f6d0d0".equals(tint) ? "#b94a4a" : "#2f7d45";
        String band = tint == null ? "" : "background:" + tint + ";";
        html.append("<tr><td style=\"padding:26px 32px 0;\">");
        html.append("<div style=\"font-family:Arial,sans-serif;font-size:15px;font-weight:bold;color:#1c1917;border-left:4px solid ")
                .append(accent).append(";")
                .append(band)
                .append("padding:7px 12px;margin:0 0 10px;\">")
                .append(esc(title))
                .append("</div>");
    }

    private static void closeSection(StringBuilder html, String note) {
        if (note != null) {
            html.append("<p style=\"font-family:Arial,sans-serif;font-size:12px;line-height:1.5;color:#6f6a64;margin:8px 0 0;\">")
                    .append(note).append("</p>");
        }
        html.append("</td></tr>");
    }

    private static String headerStyle(String tint) {
        String background = tint == null ? "#e7f5ea" : tint;
        String border = tint != null && tint.startsWith("#f") && !"#fff4cc".equals(tint) ? "#e3b4b4" : "#7dbe86";
        return "font-family:Arial,sans-serif;font-size:12px;letter-spacing:0.4px;text-transform:uppercase;font-weight:bold;color:#1c1917;padding:9px 8px;border:1px solid "
                + border + ";background:" + background + ";";
    }

    private static String cellStyle(boolean total, boolean yellow, boolean stripe, String totalTint, boolean redTable) {
        String background;
        if (yellow) {
            background = "background:#fff4cc;";
        } else if (total) {
            background = "background:" + (totalTint == null ? "#f4fbf5" : totalTint) + ";";
        } else if (stripe) {
            background = redTable ? "background:#fdf6f6;" : "background:#f7fbf8;";
        } else {
            background = "background:#ffffff;";
        }
        String border = redTable ? "#e3b4b4" : "#7dbe86";
        return "font-family:Arial,sans-serif;font-size:13px;font-weight:bold;color:#1c1917;padding:8px;border:1px solid "
                + border + ";vertical-align:top;" + background;
    }

    private static void appendDataTable(StringBuilder html, String[] headers, List<String[]> rows, boolean[] right, boolean includeTotal, String headerTint, int yellowColumn, String totalTint) {
        String frame = totalTint == null ? "#7dbe86" : "#e3b4b4";
        html.append("<table width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" style=\"border-collapse:collapse;width:100%;border:1px solid ")
                .append(frame).append(";\">");
        html.append("<tr>");
        for (int i = 0; i < headers.length; i++) {
            String align = alignOf(right, i);
            String tint = i == yellowColumn ? "#fff4cc" : headerTint;
            html.append("<th align=\"").append(align).append("\" style=\"").append(headerStyle(tint))
                    .append("text-align:").append(align).append(";\">")
                    .append(esc(headers[i])).append("</th>");
        }
        html.append("</tr>");
        for (int r = 0; r < rows.size(); r++) {
            boolean total = includeTotal && r == rows.size() - 1;
            html.append("<tr>");
            String[] cells = rows.get(r);
            for (int i = 0; i < cells.length; i++) {
                String align = alignOf(right, i);
                html.append("<td align=\"").append(align).append("\" style=\"")
                        .append(cellStyle(total, i == yellowColumn, !total && r % 2 == 1, total ? totalTint : null, totalTint != null))
                        .append("text-align:").append(align).append(";\">")
                        .append(cells[i]).append("</td>");
            }
            html.append("</tr>");
        }
        html.append("</table>");
    }

    private static String alignOf(boolean[] right, int index) {
        return right != null && index < right.length && right[index] ? "right" : "left";
    }

    private List<PipelineRow> loadPipelines() {
        return jdbcTemplate.query(
                "SELECT id, name FROM pipelines WHERE is_deleted = 0 ORDER BY name",
                (rs, rowNum) -> new PipelineRow(rs.getLong("id"), rs.getString("name"))
        );
    }

    private Map<Long, Integer> countCreated(LocalDateTime start, LocalDateTime end) {
        return toCountMap(jdbcTemplate.query(
                """
                SELECT pipeline_id AS pipeline_id, COUNT(*) AS cnt
                FROM deals
                WHERE is_deleted = 0
                  AND (is_diverted = 0 OR is_diverted IS NULL)
                  AND referenced_deal_id IS NULL
                  AND pipeline_id IS NOT NULL
                  AND created_at >= ? AND created_at < ?
                GROUP BY pipeline_id
                """,
                (rs, rowNum) -> new long[]{rs.getLong("pipeline_id"), rs.getLong("cnt")},
                start, end
        ));
    }

    private Map<Long, Map<String, Integer>> countCreatedBySource(LocalDateTime start, LocalDateTime end) {
        Map<Long, Map<String, Integer>> counts = new LinkedHashMap<>();
        jdbcTemplate.query(
                """
                SELECT pipeline_id, deal_source, COUNT(*) AS cnt
                FROM deals
                WHERE is_deleted = 0
                  AND (is_diverted = 0 OR is_diverted IS NULL)
                  AND referenced_deal_id IS NULL
                  AND pipeline_id IS NOT NULL
                  AND created_at >= ? AND created_at < ?
                GROUP BY pipeline_id, deal_source
                """,
                rs -> {
                    long pipelineId = rs.getLong("pipeline_id");
                    String source = rs.getString("deal_source");
                    counts.computeIfAbsent(pipelineId, id -> new LinkedHashMap<>())
                            .merge(source == null ? "" : source, rs.getInt("cnt"), Integer::sum);
                },
                start, end
        );
        return counts;
    }

    private Map<Long, Integer> countDivertedFrom(LocalDateTime start, LocalDateTime end) {
        return toCountMap(jdbcTemplate.query(
                """
                SELECT pipeline_id, COUNT(*) AS cnt
                FROM (
                    SELECT COALESCE(
                             CAST(JSON_UNQUOTE(JSON_EXTRACT(pipeline_history, CONCAT('$[', JSON_LENGTH(pipeline_history) - 1, ']'))) AS UNSIGNED),
                             referenced_pipeline_id
                           ) AS pipeline_id
                    FROM deals
                    WHERE is_deleted = 0
                      AND is_diverted = 1
                      AND created_at >= ? AND created_at < ?
                ) diverted_from
                WHERE pipeline_id IS NOT NULL
                GROUP BY pipeline_id
                """,
                (rs, rowNum) -> new long[]{rs.getLong("pipeline_id"), rs.getLong("cnt")},
                start, end
        ));
    }

    private Map<Long, int[]> countStatus() {
        Map<Long, int[]> counts = new LinkedHashMap<>();
        jdbcTemplate.query(
                """
                SELECT pipeline_id, status, COUNT(*) AS cnt
                FROM deals
                WHERE is_deleted = 0
                  AND pipeline_id IS NOT NULL
                GROUP BY pipeline_id, status
                """,
                rs -> {
                    long pipelineId = rs.getLong("pipeline_id");
                    int[] row = counts.computeIfAbsent(pipelineId, id -> new int[3]);
                    int count = rs.getInt("cnt");
                    String status = rs.getString("status");
                    if ("WON".equals(status)) {
                        row[0] = count;
                    } else if ("IN_PROGRESS".equals(status)) {
                        row[1] = count;
                    } else if ("LOST".equals(status)) {
                        row[2] = count;
                    }
                }
        );
        return counts;
    }

    private List<WonRow> loadWon(LocalDateTime start, LocalDateTime end) {
        return jdbcTemplate.query(
                """
                SELECT p.name AS pipeline_name,
                       d.name AS deal_name,
                       d.event_date,
                       d.event_dates,
                       d.instagram_id,
                       COALESCE(NULLIF(TRIM(d.phone_number), ''), NULLIF(TRIM(d.contact_number), '')) AS phone,
                       d.deal_source,
                       d.deal_sub_source,
                       d.value,
                       d.commission_amount,
                       COALESCE(d.won_at, d.updated_at) AS won_when
                FROM deals d
                LEFT JOIN pipelines p ON p.id = d.pipeline_id
                WHERE d.is_deleted = 0
                  AND d.status = 'WON'
                  AND (
                        (d.won_at >= ? AND d.won_at < ?)
                     OR (d.won_at IS NULL AND d.updated_at >= ? AND d.updated_at < ?)
                  )
                ORDER BY p.name, won_when, d.name
                """,
                (rs, rowNum) -> new WonRow(
                        blank(rs.getString("pipeline_name")),
                        blank(rs.getString("deal_name")),
                        weddingDate(rs.getDate("event_date") == null ? null : rs.getDate("event_date").toLocalDate(), rs.getString("event_dates")),
                        blank(rs.getString("instagram_id")),
                        blank(rs.getString("phone")),
                        sourceLabel(rs.getString("deal_source"), rs.getString("deal_sub_source")),
                        rs.getBigDecimal("value"),
                        rs.getBigDecimal("commission_amount"),
                        formatDateTime(rs.getTimestamp("won_when") == null ? null : rs.getTimestamp("won_when").toLocalDateTime())
                ),
                start, end, start, end
        );
    }

    private LostSection loadLost(LocalDateTime start, LocalDateTime end) {
        List<LostRaw> raw = jdbcTemplate.query(
                """
                SELECT p.name AS pipeline_name,
                       d.lost_reason,
                       COUNT(*) AS cnt
                FROM deals d
                LEFT JOIN pipelines p ON p.id = d.pipeline_id
                WHERE d.is_deleted = 0
                  AND d.status = 'LOST'
                  AND (
                        (d.lost_at >= ? AND d.lost_at < ?)
                     OR (d.lost_at IS NULL AND d.updated_at >= ? AND d.updated_at < ?)
                  )
                GROUP BY p.name, d.lost_reason
                ORDER BY p.name
                """,
                (rs, rowNum) -> new LostRaw(blank(rs.getString("pipeline_name")), rs.getString("lost_reason"), rs.getInt("cnt")),
                start, end, start, end
        );

        List<String> reasonKeys = new ArrayList<>();
        List<String> reasonHeaders = new ArrayList<>();
        for (DealLostReason reason : DealLostReason.values()) {
            int total = raw.stream().filter(row -> reason.name().equals(row.reason)).mapToInt(row -> row.count).sum();
            if (total > 0) {
                reasonKeys.add(reason.name());
                reasonHeaders.add(reason.getDisplayName());
            }
        }
        int unspecified = raw.stream().filter(row -> row.reason == null || row.reason.isBlank()).mapToInt(row -> row.count).sum();
        if (unspecified > 0) {
            reasonKeys.add("");
            reasonHeaders.add("Not specified");
        }

        Map<String, LostRow> byPipeline = new LinkedHashMap<>();
        for (LostRaw row : raw) {
            LostRow lostRow = byPipeline.computeIfAbsent(row.pipeline, name -> new LostRow(name));
            String key = row.reason == null ? "" : row.reason;
            lostRow.total += row.count;
            lostRow.byReason.merge(key, row.count, Integer::sum);
        }
        return new LostSection(reasonKeys, reasonHeaders, new ArrayList<>(byPipeline.values()));
    }

    private static Map<Long, Integer> toCountMap(List<long[]> rows) {
        Map<Long, Integer> counts = new LinkedHashMap<>();
        for (long[] row : rows) {
            if (row[0] > 0) {
                counts.put(row[0], (int) row[1]);
            }
        }
        return counts;
    }

    private static String weddingDate(LocalDate eventDate, String eventDatesJson) {
        if (eventDatesJson != null && eventDatesJson.contains("-")) {
            String trimmed = eventDatesJson.replace("[", "").replace("]", "").replace("\"", "");
            String[] parts = trimmed.split(",");
            List<String> formatted = new ArrayList<>();
            for (String part : parts) {
                String value = part.trim();
                if (value.length() >= 10) {
                    try {
                        formatted.add(LocalDate.parse(value.substring(0, 10)).format(PRETTY_DATE));
                    } catch (Exception ignored) {
                        formatted.add(value);
                    }
                }
            }
            if (!formatted.isEmpty()) {
                return String.join(", ", formatted);
            }
        }
        return eventDate == null ? "" : eventDate.format(PRETTY_DATE);
    }

    private static String sourceLabel(String source, String subSource) {
        if (source == null || source.isBlank()) {
            return "";
        }
        String label = switch (source) {
            case "DIRECT" -> "Direct";
            case "DIVERT" -> "Divert";
            case "REFERENCE" -> "Reference";
            case "PLANNER" -> "Planner";
            case "TBS" -> "TBS";
            default -> source;
        };
        if ("DIRECT".equals(source) && subSource != null && !subSource.isBlank()) {
            String sub = subSource.substring(0, 1).toUpperCase(Locale.ENGLISH) + subSource.substring(1).toLowerCase(Locale.ENGLISH).replace('_', ' ');
            return label + " - " + sub;
        }
        return label;
    }

    private static String formatDateTime(LocalDateTime value) {
        return value == null ? "" : value.format(PRETTY_DATE_TIME);
    }

    private static String money(BigDecimal value) {
        if (value == null) {
            return "";
        }
        NumberFormat format = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN"));
        format.setMaximumFractionDigits(2);
        format.setMinimumFractionDigits(0);
        return "\u20B9" + format.format(value);
    }

    private static String blank(String value) {
        return value == null ? "" : value;
    }

    private static String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private record PipelineRow(long id, String name) {}

    private record WonRow(
            String pipeline,
            String dealName,
            String weddingDate,
            String instagramId,
            String phone,
            String source,
            BigDecimal value,
            BigDecimal commission,
            String wonAt
    ) {}

    private record LostRaw(String pipeline, String reason, int count) {}

    private static final class LostRow {
        private final String pipeline;
        private int total;
        private final Map<String, Integer> byReason = new LinkedHashMap<>();

        private LostRow(String pipeline) {
            this.pipeline = pipeline;
        }
    }

    private record LostSection(List<String> reasonKeys, List<String> reasonHeaders, List<LostRow> rows) {}
}
