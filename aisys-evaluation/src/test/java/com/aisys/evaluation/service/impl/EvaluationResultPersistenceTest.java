package com.aisys.evaluation.service.impl;

import com.aisys.evaluation.entity.EvaluationTask;
import com.aisys.evaluation.entity.EvaluationSubtask;
import com.aisys.evaluation.entity.EvaluationResult;
import com.aisys.evaluation.mapper.EvaluationTaskMapper;
import com.aisys.evaluation.mapper.EvaluationSubtaskMapper;
import com.aisys.evaluation.mapper.EvaluationResultMapper;
import com.aisys.evaluation.mq.TaskStatusMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EvaluationResultPersistenceTest {
    @Test
    void receivedCountAndScoresReachResultInsert() {
        var tasks = mock(EvaluationTaskMapper.class);
        var subtasks = mock(EvaluationSubtaskMapper.class);
        var results = mock(EvaluationResultMapper.class);
        var task = new EvaluationTask();
        task.setId(10L);
        task.setBenchmarkId(2L);
        var subtask = new EvaluationSubtask();
        subtask.setId(20L);
        subtask.setParentTaskId(10L);
        subtask.setModelVersionId(3L);
        when(subtasks.selectByIdAndTenant(20L, 1L)).thenReturn(subtask);
        when(tasks.selectByIdAndTenant(10L, 1L)).thenReturn(task, null);
        when(results.selectByTaskId(10L, 1L)).thenReturn(List.of());
        var service = new EvaluationTaskServiceImpl(tasks, subtasks, results, null, null, null, null, null, null);
        var message = new TaskStatusMessage();
        message.setTenantId(1L);
        message.setSubtaskId(20L);
        message.setStatus("completed");
        message.setSampleCount(3000);
        message.setOverallScores(Map.of("top1_acc", 0.8, "top5_acc", 0.99));
        service.handleSubtaskStatus(message);
        var inserted = ArgumentCaptor.forClass(EvaluationResult.class);
        verify(results).insert(inserted.capture());
        assertEquals(3000, inserted.getValue().getSampleCount());
        assertTrue(inserted.getValue().getOverallScores().contains("top1_acc"));
        assertEquals(3L, inserted.getValue().getModelVersionId());
    }
}
