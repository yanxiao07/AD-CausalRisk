package com.adcausalrisk.backend.research;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ValidationReportExtensionsParseTest {
    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false);

    @Test
    void parsesExtendedMetricsFromPythonReply() throws Exception {
        String replyJson = """
                {
                  "status": "COMPLETED",
                  "reason": null,
                  "metrics": {
                    "knownSubsetBrier": 0.2,
                    "knownSubsetAuc": 0.8,
                    "meanPrediction": 0.4,
                    "brierBounds": {"lower": 0.1, "upper": 0.3},
                    "observedRateBounds": {
                      "lower": 0.2, "upper": 0.8,
                      "denominatorMayBeZero": false,
                      "denominatorAlwaysZero": false
                    },
                    "eceBounds": {"lower": 0.0, "upper": 0.2},
                    "knownCases": 3,
                    "unknownCases": 0,
                    "extensions": {
                      "schemaVersion": "cohort-validation-extensions-v1",
                      "calibrationBins": [],
                      "bootstrap": {"samples": 1000, "seed": 20261203},
                      "subgroups": {},
                      "decisionCurve": {},
                      "missingOutcomeSensitivity": {}
                    }
                  }
                }
                """;

        ValidationReportService.CalculatorReply reply = mapper
                .readerFor(ValidationReportService.CalculatorReply.class)
                .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .readValue(replyJson);

        assertTrue(reply.valid(3));
        assertEquals("cohort-validation-extensions-v1",
                reply.metrics().extensions().path("schemaVersion").asText());
        assertEquals(1000, reply.metrics().extensions().path("bootstrap").path("samples").asInt());
    }
}
