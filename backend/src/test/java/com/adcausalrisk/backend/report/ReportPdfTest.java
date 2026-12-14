package com.adcausalrisk.backend.report;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReportPdfTest {
    @Test
    void repeatsIdentificationOnA4AndPreservesLongText() throws Exception {
        byte[] bytes = new ReportPdf("历史评估复核单", "DEMO-001")
                .section("复核记录").text("人工长文本".repeat(900) + "末段标识").render();
        try (var doc = Loader.loadPDF(bytes)) {
            assertThat(doc.getNumberOfPages()).isGreaterThan(1);
            var reader = new PDFTextStripper();
            for (int i = 1; i <= doc.getNumberOfPages(); i++) {
                assertThat(doc.getPage(i - 1).getMediaBox().getWidth()).isEqualTo(PDRectangle.A4.getWidth());
                reader.setStartPage(i);
                reader.setEndPage(i);
                String page = reader.getText(doc);
                assertThat(page).contains("DEMO-001", "第 " + i + " 页");
                if (i == doc.getNumberOfPages()) assertThat(page).contains("末段标识");
            }
        }
    }
}
