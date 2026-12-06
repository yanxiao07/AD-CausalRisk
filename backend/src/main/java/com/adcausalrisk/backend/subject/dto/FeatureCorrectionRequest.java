package com.adcausalrisk.backend.subject.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/** One append-only correction of a structured feature (observation) row. */
public record FeatureCorrectionRequest(
        @DecimalMin(value = "0.0", inclusive = true) @DecimalMax(value = "2.0", inclusive = true)
                BigDecimal featureValue,
        String recordedAt,
        String unit,
        @NotBlank @Size(max = 500) String reason) {}
