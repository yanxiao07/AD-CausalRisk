package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.report.ReportPdf;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Exports a persisted research task. It never runs inference or changes a task. */
@Service
class ResearchReportExportService {
    record Export(byte[] bytes, String contentType, String filename) {}

    private final ResearchTableAssessmentService tasks;
    private final ObjectMapper json;
    private final AuditService audit;

    ResearchReportExportService(
            ResearchTableAssessmentService tasks, ObjectMapper json, AuditService audit) {
        this.tasks = tasks;
        this.json = json;
        this.audit = audit;
    }

    Export export(long taskId, String format, AppUserPrincipal principal) {
        String normalized = format == null ? "pdf" : format.toLowerCase(Locale.ROOT);
        if (!List.of("pdf", "html", "json").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "仅支持 PDF、HTML、JSON 导出");
        }
        var task = tasks.report(taskId, principal);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("title", "AD-CausalRisk 模型验证报告");
        report.put("taskId", task.taskId());
        report.put("snapshotId", task.snapshotId());
        report.put("subjectId", task.subjectId());
        report.put("subjectCode", task.subjectCode());
        report.put("subjectAlias", task.subjectAlias());
        report.put("runId", task.runId());
        report.put("status", task.status());
        report.put("createdAt", task.createdAt() == null ? null : task.createdAt().toString());
        report.put("reviewStatus", task.reviewStatus());
        report.put("reviewComment", task.reviewComment());
        report.put("generatedAt", Instant.now().toString());
        report.put("notice", "研究验证用途，不可用于临床决策；百分比为未校准的 24 个月累积发生率，不等同临床风险或个体因果效应。");
        report.put("result", task.result());
        audit.recordQuietly(principal.userId(), "RESEARCH_REPORT_EXPORT",
                "taskId=" + taskId + " format=" + normalized);
        try {
            String pretty = json.writerWithDefaultPrettyPrinter().writeValueAsString(report);
            return switch (normalized) {
                case "json" -> new Export(
                        pretty.getBytes(StandardCharsets.UTF_8),
                        "application/json",
                        "research-task-" + taskId + ".json");
                case "html" -> new Export(
                        html(report, task).getBytes(StandardCharsets.UTF_8),
                        "text/html;charset=UTF-8",
                        "research-task-" + taskId + ".html");
                default -> new Export(
                        pdf(report, task, principal.roleCodes().contains("DOCTOR")
                                && !principal.roleCodes().contains("RESEARCHER")
                                && !principal.roleCodes().contains("ADMIN")),
                        "application/pdf",
                        "research-task-" + taskId + ".pdf");
            };
        } catch (IOException error) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "研究报告生成失败");
        }
    }

    private String html(Map<String, Object> report, ResearchTableAssessmentService.Task task) {
        String readable = readable(report, task);
        return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">"
                + "<title>模型验证报告</title><style>"
                + "body{max-width:900px;margin:40px auto;font:16px/1.7 sans-serif;color:#183440}"
                + "pre{white-space:pre-wrap;overflow-wrap:anywhere}@media print{body{margin:0}}"
                + "</style><h1>AD-CausalRisk 模型验证报告</h1><pre>"
                + escape(readable)
                + "</pre></html>";
    }

    private String readable(Map<String, Object> report, ResearchTableAssessmentService.Task task) {
        JsonNode result = task.result();
        JsonNode prediction = result == null ? null : result.path("prediction");
        JsonNode model = result == null ? null : result.path("model");
        JsonNode explanation = result == null ? null : result.path("explanation");
        StringBuilder text = new StringBuilder("AD-CausalRisk 模型验证报告\n");
        text.append(report.get("notice")).append("\n\n");
        text.append("任务: ").append(task.taskId())
                .append(" / 快照: ").append(task.snapshotId())
                .append(" / 受试者: ").append(task.subjectCode())
                .append(" (#").append(task.subjectId()).append(")\n");
        text.append("runId: ").append(task.runId()).append('\n');
        text.append("状态: ").append(task.status())
                .append(" / 复核: ").append(task.reviewStatus()).append('\n');
        text.append("生成时间: ").append(report.get("generatedAt")).append('\n');
        if (result != null) {
            text.append("数据范围: ").append(result.path("dataScope").asText("—"))
                    .append(" / clinicalUse: ").append(result.path("clinicalUse").asBoolean(false))
                    .append(" / predictionAllowed: ")
                    .append(result.path("admission").path("predictionAllowed").asBoolean(false))
                    .append('\n');
        }
        text.append("\nAD 24个月风险: ").append(percent(prediction, "adCif24m"))
                .append(" / 其他痴呆 24个月: ").append(percent(prediction, "otherDementiaCif24m"))
                .append('\n');
        if (model != null) {
            text.append("模型: ").append(model.path("family").asText("—"))
                    .append(" / ").append(model.path("specification").asText("—"))
                    .append(" / artifact ").append(model.path("artifactSha256").asText("—"))
                    .append('\n');
        }
        text.append("复核意见: ").append(task.reviewComment() == null ? "—" : task.reviewComment()).append('\n');
        if (explanation != null && explanation.path("groups").isArray()) {
            text.append("\n分组贡献（同次模型归因，不是个体因果效应）\n");
            var groups = explanation.path("groups");
            var contributions = explanation.path("contributions").path(0);
            for (int i = 0; i < groups.size(); i++) {
                text.append(groups.get(i).asText()).append(" | AD ")
                        .append(contribution(contributions, i, 0)).append(" | 其他 ")
                        .append(contribution(contributions, i, 1)).append('\n');
            }
        }
        return text.toString();
    }

    private static String percent(JsonNode prediction, String field) {
        if (prediction == null || !prediction.path(field).isNumber()) return "不可用";
        return String.format(Locale.ROOT, "%.2f%% (%.6f)",
                prediction.path(field).asDouble() * 100, prediction.path(field).asDouble());
    }

    private static String contribution(JsonNode contributions, int group, int outcome) {
        if (contributions == null) return "—";
        JsonNode row = contributions.path(group);
        if (!row.isArray()) return "—";
        // The explanation contract stores one number per outcome, not a nested pair per value.
        JsonNode value = row.path(outcome);
        return value.isNumber() ? String.format(Locale.ROOT, "%+.6f", value.asDouble()) : "—";
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private byte[] pdf(Map<String, Object> report, ResearchTableAssessmentService.Task task,
                       boolean doctor) throws IOException {
        var pdf = new ReportPdf(doctor ? "认知风险评估与复核报告" : "个体预测与模型验证报告",
                "Task #" + task.taskId() + "  /  Snapshot #" + task.snapshotId());
        JsonNode result = task.result() == null ? json.createObjectNode() : task.result();
        JsonNode model = result.path("model");
        pdf.text(report.get("notice").toString())
                .section("01   资料与任务")
                .text("档案 " + task.subjectCode() + "   /   " + task.dataScope()
                        + "   /   索引访视 " + result.path("indexDate").asText("—"))
                .text("状态 " + task.status() + "   /   资料版本 " + result.path("dataVersion").asText("—"))
                .text("导出时间 " + ReportPdf.timestamp(report.get("generatedAt")))
                .section("02   24 个月累计发生概率");
        boolean completed = "COMPLETED".equals(task.status());
        if (completed) {
            var prediction = result.path("prediction");
            pdf.text("阿尔茨海默病   " + percent(prediction, "adCif24m"))
                    .text("其他痴呆   " + percent(prediction, "otherDementiaCif24m"));
        } else {
            pdf.text("当前状态无可用预测。");
            for (var issue : result.path("admission").path("issues")) {
                pdf.text(issue.path("feature").asText("—") + "   /   " + issue.path("code").asText("—"));
            }
        }
        pdf.section("03   复核记录")
                .text("复核状态 " + (task.reviewStatus() == null ? "—" : task.reviewStatus()))
                .text("复核时间 " + ReportPdf.timestamp(task.reviewedAt()))
                .text(task.reviewComment() == null ? "暂无复核意见" : task.reviewComment());
        var explanation = result.path("explanation");
        var groups = explanation.path("groups");
        if (completed && task.dataScope() != null
                && task.dataScope().equals(result.path("dataScope").asText())
                && ("CONSTRUCTED_VALIDATION".equals(task.dataScope()) || "CONTROLLED_RESEARCH".equals(task.dataScope()))
                && groups.isArray() && !groups.isEmpty()) {
            var values = explanation.path("contributions");
            if (values.path(0).path(0).isArray()) values = values.path(0);
            if (validPairs(values, groups.size())) {
                pdf.section("04   分组贡献（概率单位）")
                    .text("同次模型归因，正值提高估计，负值降低估计，不代表个体因果效应。");
                for (int i = 0; i < groups.size(); i++) {
                    var group = groups.path(i);
                    String label = group.isTextual() ? group.asText()
                            : group.path("label").asText(group.path("name").asText("分组 " + (i + 1)));
                    pdf.text(label + "     AD " + contribution(values, i, 0)
                            + "     其他痴呆 " + contribution(values, i, 1));
                }
            } else {
                pdf.text("分组与贡献值不匹配，未展示归因。");
            }
            if (!doctor) {
                pdf.text("方法 " + explanation.path("method").asText("—")
                        + "   /   重构误差 " + explanation.path("reconstructionMaxError").asText("—"));
                pdf.text("参照标识 " + result.path("binding").path("referenceSha256").asText("未提供"));
            }
        }
        pdf.section("模型与运行记录")
                .text(model.path("family").asText("—") + "   /   " + model.path("specification").asText("—")
                        + "   /   " + model.path("predictionPolicy").asText("—"))
                .text("模型 SHA-256   " + model.path("artifactSha256").asText("—"))
                .text("运行标识 " + (task.runId() == null ? "—" : task.runId()));
        return pdf.render();
    }

    private static boolean validPairs(JsonNode rows, int size) {
        if (!rows.isArray() || rows.size() != size) return false;
        for (JsonNode row : rows) {
            if (!row.isArray() || row.size() != 2) return false;
            for (JsonNode value : row) {
                if (!value.isNumber() || !Double.isFinite(value.asDouble())) return false;
            }
        }
        return true;
    }
}
