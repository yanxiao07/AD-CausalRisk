package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;

/** Validates the separate graph readback before the host result reaches the browser. */
final class ResearchGraphReceipt {
    private static final Set<String> FEATURES = Set.of("age_years", "education_years", "mmse", "cdr_sb",
            "cdr_global", "adas__total13", "faq__faqtotal", "apoe4_count",
            "mri_left_hippocampus_volume", "mri_right_hippocampus_volume");
    private static final Set<String> COMMON_FIELDS = Set.of("indexDate", "snapshotAvailabilityPolicy",
            "graphProtocolSha256", "nodes", "edges", "issues", "dataScope", "status", "cif", "explanation", "blockers");
    private static final Set<String> NODE_METADATA = Set.of("measuredDate", "availableDate", "sourceRef",
            "evidenceRef", "qc", "completion", "dateBasis");

    private ResearchGraphReceipt() {}

    static JsonNode validate(JsonNode result, JsonNode lookup, String scope, String indexDate, String policy) {
        boolean example = lookup.has("example");
        Set<String> fields = new HashSet<>(COMMON_FIELDS);
        if (example) {
            fields.addAll(Set.of("example", "snapshotSha256"));
        } else {
            fields.add("binding");
        }
        require(fields(result, fields));
        require(scope.equals(result.path("dataScope").asText())
                && policy.equals(result.path("snapshotAvailabilityPolicy").asText())
                && result.path("indexDate").asText().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                && (indexDate == null || indexDate.equals(result.path("indexDate").asText()))
                && sha(result.path("graphProtocolSha256")));
        String expectedStatus = "EVIDENCE_ONLY";
        if (example) {
            require(result.path("example").equals(lookup.path("example")) && sha(result.path("snapshotSha256")));
            expectedStatus = "before-index".equals(lookup.path("example").asText()) ? "COMPUTED_CONSTRUCTED" : "BLOCKED";
        } else {
            JsonNode binding = result.path("binding");
            require(fields(binding, Set.of("snapshotId", "subjectId", "runId", "requestSha256",
                    "inputSha256", "contextSha256")));
            for (String key : Set.of("snapshotId", "subjectId")) {
                require(binding.path(key).isIntegralNumber() && binding.path(key).canConvertToLong()
                        && binding.path(key).longValue() == lookup.path(key).longValue());
            }
            for (String key : Set.of("runId", "requestSha256", "inputSha256", "contextSha256")) {
                require(binding.path(key).equals(lookup.path(key)));
            }
        }
        require(expectedStatus.equals(result.path("status").asText()));
        boolean computed = "COMPUTED_CONSTRUCTED".equals(expectedStatus);
        validateProjection(result, computed);
        if (computed) {
            JsonNode cif = result.path("cif");
            require(cif.isArray() && cif.size() == 3);
            double total = 0;
            for (JsonNode probability : cif) {
                require(probability.isNumber() && probability.asDouble() >= 0 && probability.asDouble() <= 1);
                total += probability.asDouble();
            }
            require(Math.abs(total - 1) <= 1e-12 && result.path("blockers").isEmpty());
            JsonNode explanation = result.path("explanation");
            require(fields(explanation, Set.of("source", "target", "semantics", "active", "inputObserved",
                    "effectiveCrossRoutes", "attention", "adAndOtherCifDeltaWithoutRoute", "calculationSha256"))
                    && sha(explanation.path("calculationSha256")));
        } else {
            require(result.path("cif").isNull() && result.path("explanation").isNull()
                    && !result.path("blockers").isEmpty());
        }
        return result;
    }

    private static void validateProjection(JsonNode result, boolean computed) {
        JsonNode nodes = result.path("nodes");
        require(nodes.isArray() && nodes.size() == FEATURES.size());
        Set<String> seen = new HashSet<>();
        Set<String> nodeFields = new HashSet<>(NODE_METADATA);
        nodeFields.addAll(Set.of("feature", "status"));
        for (JsonNode node : nodes) {
            String feature = node.path("feature").asText();
            require(fields(node, nodeFields) && FEATURES.contains(feature) && seen.add(feature)
                    && node.path("status").isTextual());
            for (String field : NODE_METADATA) {
                require(node.path(field).isNull() || node.path(field).isTextual());
            }
        }
        JsonNode edges = result.path("edges");
        require(edges.isArray() && edges.size() == 11);
        seen.clear();
        Set<String> statuses = computed ? Set.of("USED", "INACTIVE") : Set.of("CANDIDATE_ONLY", "EVIDENCE_UNAVAILABLE");
        for (JsonNode edge : edges) {
            String source = edge.path("source").asText();
            String target = edge.path("target").asText();
            require(fields(edge, Set.of("source", "target", "status")) && FEATURES.contains(source)
                    && FEATURES.contains(target) && !source.equals(target) && seen.add(source + "/" + target)
                    && statuses.contains(edge.path("status").asText()));
        }
        require(result.path("issues").isArray() && result.path("blockers").isArray());
        for (JsonNode issue : result.path("issues")) {
            require(fields(issue, Set.of("code", "severity", "feature", "count"))
                    && issue.path("code").isTextual()
                    && Set.of("BLOCK", "WARN").contains(issue.path("severity").asText())
                    && (issue.path("feature").isNull() || FEATURES.contains(issue.path("feature").asText()))
                    && issue.path("count").isIntegralNumber() && issue.path("count").asInt() > 0);
        }
        for (JsonNode blocker : result.path("blockers")) require(blocker.isTextual());
    }

    private static boolean fields(JsonNode node, Set<String> expected) {
        return node != null && node.isObject() && node.size() == expected.size() && expected.stream().allMatch(node::has);
    }

    private static boolean sha(JsonNode node) {
        return node.isTextual() && node.textValue().matches("[0-9a-f]{64}");
    }

    private static void require(boolean condition) {
        if (!condition) throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "时点图谱回执与冻结快照不一致");
    }
}
