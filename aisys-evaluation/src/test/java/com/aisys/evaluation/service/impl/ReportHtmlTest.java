package com.aisys.evaluation.service.impl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReportHtmlTest {
    @Test void rendersMultipleHeadingsTablesAndEscapedContent() {
        String html=EvaluationReportServiceImpl.markdownToHtml("# Report\n\n## Facts\n\n| Name | Value |\n| --- | --- |\n| A\\|B | &lt;script&gt; |\n\n## Findings\n\n- Safe\n");
        assertTrue(html.contains("<h2>Facts</h2>"));assertTrue(html.contains("<h2>Findings</h2>"));
        assertTrue(html.contains("<table border='1'><tr><th>Name</th><th>Value</th></tr>"));
        assertTrue(html.contains("<td>A|B</td><td>&lt;script&gt;</td>"));
        assertFalse(html.contains("<script>"));assertFalse(html.contains("<td>---</td>"));
        assertTrue(html.contains("</table>"));assertTrue(html.contains("<ul><li>Safe</li></ul>"));
    }
}
