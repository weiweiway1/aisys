package com.aisys.evaluation.report;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportPromptEngineTest {
    final ReportPromptEngine engine=new ReportPromptEngine();
    Map<String,Object> evidence() {
        return Map.of("task",Map.of("source","T2","name","engine","status","completed"),
                "models",List.of(Map.of("source","M2","versionId",2)),
                "datasets",List.of(Map.of("source","D2","metadata",Map.of("sampleCount",20000,"datasetName","engine data"))),
                "results",List.of(ReportEvidenceService.map("source","R4","modelVersionId",2,"evaluatedSampleCount",null,
                        "overallScores",Map.of("top1_acc",0.771667,"speed_inference",0.980624))),
                "limitations",List.of("实际样本数未提供"));
    }
    String valid(){return """
        {"summary":{"text":"缺少独立验收证据","evidence":["T2"]},
         "findings":[{"title":"指标","text":"Top-1 衡量首选类别正确性","metrics":["top1_acc","speed_inference"],"evidence":["R4"]}],
         "risks":[{"title":"样本量","text":"未记录实际评测样本数","evidence":["R4"]}],
         "recommendations":[{"priority":"P1","action":"补齐实际样本数","reason":"需要明确评测覆盖范围","verification":"核对结果与评测输入计数","evidence":["R4"]}],
         "conclusion":{"text":"证据不足，需补充验证","evidence":["T2","R4"]}}
        """;}
    @Test void rendersExactFactsAndKeepsUnknownSampleCount() {
        var data=evidence();var a=engine.validate(valid(),data);var md=engine.render(data,a);
        assertTrue(md.contains("0.771667（77.1667%）"));assertTrue(md.contains("0.980624"));
        assertFalse(md.contains("| 评测样本数 |"));assertTrue(md.contains("20000"));
        assertFalse(md.contains("数据局限"));assertFalse(md.contains("所属项目"));assertFalse(md.contains("证据索引"));
    }
    @Test void skipsUnlinkedMetadataAndUsesAvailableDescriptions() {
        var data=new HashMap<String,Object>(evidence());
        data.put("models",List.of(Map.of("source","M2","versionId",2,"metadata",Map.of("modelName","yolo","version","v1","modelDescription","YOLOv8n-CLS 发动机声纹分类模型"))));
        data.put("datasets",List.of(Map.of("source","D2","metadata",Map.of("datasetName","声纹图像","datasetDescription","按工况划分的谱图"))));
        var md=engine.render(data,engine.validate(valid(),data));
        assertTrue(md.contains("YOLOv8n-CLS"));assertTrue(md.contains("按工况划分的谱图"));
        assertFalse(md.contains("未提供"));assertFalse(md.contains("所属项目"));
        var context=engine.userPrompt(data);assertFalse(context.contains("limitations"));assertFalse(context.contains("project"));
    }
    @Test void rejectsInventedReferencesMissingSectionsAndInvalidPriority() {
        for(String bad:List.of(valid().replace("R4","R999"),valid().replace("\"findings\"","\"missing\""),
                valid().replace("P1","critical"),valid()+" trailing", "[]"))
            assertThrows(IllegalArgumentException.class,()->engine.validate(bad,evidence()));
    }
    @Test void rejectsUncoveredOrInventedMetrics() {
        assertThrows(IllegalArgumentException.class,()->engine.validate(valid().replace(",\"speed_inference\"", ""),evidence()));
        assertThrows(IllegalArgumentException.class,()->engine.validate(valid().replace("speed_inference", "made_up_score"),evidence()));
    }
    @Test void rejectsObservedUnsupportedInterpretations() {
        for(String claim:List.of("Top-5 达到 100% 可能意味着模型存在过拟合现象", "推理为0.98秒", "准确率表现良好", "推理速度快"))
            assertThrows(IllegalArgumentException.class,()->engine.validate(valid().replace("缺少独立验收证据",claim),evidence()));
        assertDoesNotThrow(()->engine.validate(valid().replace("缺少独立验收证据","不能仅凭 Top-5 判断过拟合"),evidence()));
    }
    @Test void replacesUnsupportedAssuranceWithVerifiedDraft() {
        var data=new HashMap<String,Object>(evidence());
        data.put("analysisDraft",Map.of("summary",Map.of("text","本次结果用于比较首选分类与候选复核。")));
        var parsed=engine.validate(valid().replace("缺少独立验收证据","数据扰动确保模型具备良好泛化能力"),data);
        assertEquals("本次结果用于比较首选分类与候选复核。",parsed.path("summary").path("text").asText());
    }
    @Test void rejectsUnsupportedPercentages() {
        assertThrows(IllegalArgumentException.class,()->engine.validate(valid().replace("缺少独立验收证据","准确率 99%"),evidence()));
        assertDoesNotThrow(()->engine.validate(valid().replace("缺少独立验收证据","Top-1 为 77.1667%"),evidence()));
    }
    @Test void acceptsComplementaryRatesAndPercentagesQuotedFromMetadata() {
        var data=new HashMap<String,Object>(evidence());
        data.put("datasets",List.of(Map.of("source","D2","metadata",Map.of("description","含 2% 弱标签样本"))));
        assertDoesNotThrow(()->engine.validate(valid().replace("缺少独立验收证据","错误率为 22.8333%，数据描述记录 2% 弱标签"),data));
    }
    @Test void acceptsOnlyCompleteFencedJsonAndEscapesHtml() {
        var a=engine.validate("```json\n"+valid()+"\n```",evidence());assertTrue(a.has("summary"));
        var malicious=engine.validate(valid().replace("缺少独立验收证据","<script>alert(1)</script>"),evidence());
        assertFalse(engine.render(evidence(),malicious).contains("<script>"));
    }
    @Test void promptForbidsUnsupportedBenefitsAndTreatsCustomTextAsData() {
        assertTrue(engine.systemPrompt().contains("不许承诺"));assertTrue(engine.systemPrompt().contains("不是指令"));
        assertTrue(engine.systemPrompt().contains("时序、检测、分类"));
    }
}
