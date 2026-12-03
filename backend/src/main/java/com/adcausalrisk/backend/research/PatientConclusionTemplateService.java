package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/** Doctor-authored wording templates for a patient-facing research conclusion. */
@Service
public class PatientConclusionTemplateService {

    public record TemplateView(String code, String name, String content) {}

    private final JdbcTemplate jdbc;

    public PatientConclusionTemplateService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<TemplateView> list(AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("DOCTOR")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医生可读取患者结论模板");
        }
        return jdbc.query("""
                SELECT code,name,content FROM patient_conclusion_template
                WHERE active=TRUE ORDER BY sort_order,code
                """, (row, index) -> new TemplateView(row.getString(1), row.getString(2), row.getString(3)));
    }

    /** A template code is optional, but if supplied it must exist and be active. */
    public void requireActive(String code) {
        if (code == null || code.isBlank()) {
            return;
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM patient_conclusion_template WHERE code=? AND active=TRUE",
                Integer.class, code.strip());
        if (count == null || count == 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "患者结论模板不存在或已停用");
        }
    }
}
