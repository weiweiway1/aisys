package com.aisys.evaluation.service.impl;

import com.aisys.evaluation.client.LlmClient;
import com.aisys.evaluation.entity.*;
import com.aisys.evaluation.mapper.*;
import com.aisys.evaluation.report.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class EvaluationReportGenerationTest {
    @Test void commitsGeneratingBeforeLlmAndPersistsFailureInNewTransaction() {
        var reports=mock(EvaluationReportMapper.class);var tasks=mock(EvaluationTaskMapper.class);
        var tx=mock(PlatformTransactionManager.class);var inTransaction=new AtomicBoolean();
        when(tx.getTransaction(any())).thenAnswer(i->{assertFalse(inTransaction.getAndSet(true));return new SimpleTransactionStatus();});
        doAnswer(i->{inTransaction.set(false);return null;}).when(tx).commit(any());
        when(tasks.selectByIdAndTenantForUpdate(2L,1L)).thenReturn(new EvaluationTask());
        doAnswer(i->{((EvaluationReport)i.getArgument(0)).setId(9L);return null;}).when(reports).insert(any());
        var evidence=mock(ReportEvidenceService.class);when(evidence.assemble(any())).thenReturn(Map.of("task","example"));
        var llm=mock(LlmClient.class);
        when(llm.generate(anyString(),anyString())).thenAnswer(i->{
            assertFalse(inTransaction.get());
            verify(tx,atLeastOnce()).commit(any());
            verify(reports).updateStatusAndContent(eq(9L),eq(1L),eq("generating"),isNull(),isNull(),isNull(),anyString(),isNull());
            throw new IllegalStateException("LLM unavailable");
        });
        var service=new EvaluationReportServiceImpl(reports,tasks,tx,llm,evidence,new ReportPromptEngine());
        service.generateReportAsync(2L,true,1L);
        verify(reports).updateStatusAndContent(eq(9L),eq(1L),eq("failed"),isNull(),isNull(),isNull(),anyString(),eq("LLM unavailable"));
        verify(tx,never()).rollback(any());assertFalse(inTransaction.get());
    }
    @Test void forceDoesNotDuplicateAnInFlightGeneration() {
        var reports=mock(EvaluationReportMapper.class);var tasks=mock(EvaluationTaskMapper.class);var llm=mock(LlmClient.class);
        var tx=mock(PlatformTransactionManager.class);when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(tasks.selectByIdAndTenantForUpdate(2L,1L)).thenReturn(new EvaluationTask());
        var current=new EvaluationReport();current.setStatus("generating");when(reports.selectByTaskId(2L,1L)).thenReturn(current);
        new EvaluationReportServiceImpl(reports,tasks,tx,llm,mock(ReportEvidenceService.class),new ReportPromptEngine()).generateReportAsync(2L,true,1L);
        verify(reports,never()).deleteByTaskId(anyLong(),anyLong());verify(reports,never()).insert(any());verifyNoInteractions(llm);
    }
}
