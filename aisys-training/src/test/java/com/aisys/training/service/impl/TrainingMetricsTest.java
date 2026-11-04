package com.aisys.training.service.impl;
import com.aisys.training.mapper.TaskMetricMapper;
import com.aisys.training.mq.TaskMetricsEvent;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.Map;
import static org.mockito.Mockito.*;
class TrainingMetricsTest {
 @Test void fastEpochsAreNotLostToTimeDownsampling() {
  var mapper=mock(TaskMetricMapper.class);
  var service=new TrainingTaskServiceImpl(null,null,mapper,null,null,new tools.jackson.databind.ObjectMapper(),null);
  ReflectionTestUtils.setField(service,"downsampleSeconds",15);
  for(long step:new long[]{1,1,2}) {
   var ev=new TaskMetricsEvent();ev.setTaskId(1L);ev.setTenantId(1L);ev.setStep(step);
   ev.setTs(Instant.parse("2026-11-04T00:00:00Z"));ev.setMetrics(Map.of("loss",0.3));
   service.handleMetricsEvent(ev);
  }
  verify(mapper,times(2)).insert(any());
 }
}
