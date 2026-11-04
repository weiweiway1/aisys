package com.aisys.evaluation.service.impl;

import com.aisys.evaluation.client.LlmClient;
import com.aisys.evaluation.entity.*;
import com.aisys.evaluation.mapper.*;
import com.aisys.evaluation.report.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ReportGenerationFallbackTest {
    @Test void invalidModelAnswersFallBackToValidatedDraftWithAudit() {
        var reports=mock(EvaluationReportMapper.class);var tasks=mock(EvaluationTaskMapper.class);
        var tx=mock(PlatformTransactionManager.class);when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(tasks.selectByIdAndTenantForUpdate(7L,1L)).thenReturn(new EvaluationTask());
        doAnswer(i->{((EvaluationReport)i.getArgument(0)).setId(90L);return null;}).when(reports).insert(any());
        var paragraph=Map.of("text","本次结果可作为后续对比的参照。","evidence",List.of("T7"));
        var draft=Map.of("summary",paragraph,"findings",List.of(Map.of("title","结果解读","metrics",List.of(),"text","先核对本次任务的执行情况。","evidence",List.of("T7"))),"risks",List.of(),
                "recommendations",List.of(Map.of("priority","P1","action","核对执行结果","reason","分析以实际结果为依据","verification","检查任务记录","evidence",List.of("T7"))),"conclusion",paragraph);
        Map<String,Object> data=Map.of("task",Map.of("source","T7","name","测试任务"),"results",List.of(),"analysisDraft",draft);
        var evidence=mock(ReportEvidenceService.class);when(evidence.assemble(any())).thenReturn(data);
        var llm=mock(LlmClient.class);when(llm.generate(anyString(),anyString())).thenReturn(new LlmClient.Completion("invalid json","test-model"));
        new EvaluationReportServiceImpl(reports,tasks,tx,llm,evidence,new ReportPromptEngine()).generateReportAsync(7L,true,1L);
        verify(llm,times(2)).generate(anyString(),anyString());
        verify(reports).updateStatusAndContent(eq(90L),eq(1L),eq("completed"),contains("测试任务"),contains("<html>"),eq("test-model"),contains("verified_draft_fallback"),isNull());
        verify(reports,never()).updateStatusAndContent(anyLong(),anyLong(),eq("failed"),any(),any(),any(),any(),any());
    }
}
