package com.aisys.training.service.impl;
import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.response.ApiResponse;
import com.aisys.common.mq.outbox.EventPublisher;
import com.aisys.training.client.ModelClient;
import com.aisys.training.entity.TrainingTask;
import com.aisys.training.mapper.TrainingTaskMapper;
import com.aisys.training.mq.TaskCommandMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class TrainingDispatchConfigTest {
 @Test void versionOptionsAreReadEvenWhenContainerAlreadyHasAnImage() {
  var tasks=mock(TrainingTaskMapper.class);var models=mock(ModelClient.class);var events=mock(EventPublisher.class);
  var t=new TrainingTask();t.setId(10L);t.setTenantId(1L);t.setStatus("pending");t.setName("test");t.setModelVersionId(20L);
  t.setContainerSpec("{\"imageName\":\"vit:v1\",\"imageTarRelPath\":\"models/2/v1/model.bin\",\"datasetRelPath\":\"data.zip\"}");
  t.setResourceSpec("{\"gpuCount\":1,\"cpu\":2,\"memoryBytes\":2147483648}");
  when(tasks.selectById(10L)).thenReturn(t);when(tasks.resetForRequeue(10L)).thenReturn(1);
  when(models.getVersionById(20L)).thenReturn(ApiResponse.success(Map.of("config",Map.of("imageName","vit:v1","datasetMount","root","evalSplit","test","maxGpuCount",1))));
  var service=new TrainingTaskServiceImpl(tasks,null,null,null,events,new tools.jackson.databind.ObjectMapper(),models);
  UserContext.set(new UserContext.CurrentUser(1L,1L,List.of(),"test",null,false));
  try {
   service.start(10L);
   var c=ArgumentCaptor.forClass(TaskCommandMessage.class);verify(events).publish(c.capture(),anyString(),anyString(),anyString(),anyString());
   assertEquals("root",c.getValue().getEnv().get("AISYS_DATASET_MOUNT"));
   assertEquals("cuda:0",c.getValue().getEnv().get("AISYS_DEVICE"));
   assertEquals("vit:v1",c.getValue().getImageName());
   t.setResourceSpec("{\"gpuCount\":2,\"cpu\":2,\"memoryBytes\":2147483648}");
   assertThrows(com.aisys.common.core.exception.BusinessException.class,()->service.start(10L));
  } finally {UserContext.clear();}
 }
}
