CREATE TABLE patient_conclusion_template (
    code VARCHAR(50) NOT NULL,
    name VARCHAR(100) NOT NULL,
    content VARCHAR(1000) NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY (code)
);

INSERT INTO patient_conclusion_template(code, name, content, sort_order, active, created_at, updated_at) VALUES
('HIGH_RISK_REVIEW', '建议尽快复查',
 '本次研究评估提示需要尽快复查。建议您尽快预约神经内科门诊，携带既往检查资料，由医生结合面诊判断下一步检查和随访安排。',
 10, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('ROUTINE_FOLLOW_UP', '常规随访',
 '本次研究评估暂未提示需要紧急处理。建议保持规律作息和原有随访计划，如出现记忆力明显下降或其他不适，请及时就诊。',
 20, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('DATA_INCOMPLETE', '需要补充资料',
 '本次研究评估资料尚不完整，暂时无法形成结论。请按医生通知补充量表、影像或既往检查资料后复诊。',
 30, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
('GENERAL_REVIEW', '常规复诊说明',
 '医生已完成本次研究资料复核。请按预约时间复诊，具体诊疗建议以医生面诊为准。',
 40, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);

ALTER TABLE patient_research_publication ADD COLUMN template_code VARCHAR(50) NULL;
