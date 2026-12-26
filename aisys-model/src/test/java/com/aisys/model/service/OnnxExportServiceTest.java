package com.aisys.model.service;

import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import com.aisys.common.redis.lock.DistributedLock;
import com.aisys.common.s3.service.S3StorageService;
import com.aisys.model.entity.ModelVersion;
import com.aisys.model.mapper.ModelVersionMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnnxExportServiceTest {
    final ModelVersionMapper versions = mock(ModelVersionMapper.class);
    final S3StorageService s3 = mock(S3StorageService.class);
    final DistributedLock locks = mock(DistributedLock.class);
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> values = mock(ValueOperations.class);
    final OnnxConverter converter = mock(OnnxConverter.class);
    final OnnxExportService service = new OnnxExportService(versions, s3, locks, redis, converter);
    final ModelVersion version = new ModelVersion();
    final String target = "5/models/1/exports/2/123.onnx";
    final String lock = "lock:onnx:" + target;

    @BeforeEach
    void setup() {
        UserContext.set(new UserContext.CurrentUser(8L, 5L, List.of(), "test", "trace", false));
        version.setId(2L);
        version.setTenantId(5L);
        version.setModelId(1L);
        version.setModelName("YOLO");
        version.setStatus("ready");
        version.setVersion("v1");
        version.setStoragePath("models/1/v1/model.bin");
        version.setUpdatedAt(Instant.ofEpochMilli(123));
        when(versions.selectById(2L)).thenReturn(version);
        when(redis.opsForValue()).thenReturn(values);
        when(s3.bucket()).thenReturn("bucket");
        when(locks.tryLock(eq(lock), any())).thenReturn("job");
    }

    @AfterEach
    void cleanup() {
        service.shutdown();
        UserContext.clear();
    }

    @Test
    void rejectsOtherModelOtherTenantAndUnfinishedUploads() {
        assertThrows(BusinessException.class, () -> service.start(7L, 2L, false));
        version.setStatus("creating");
        assertThrows(BusinessException.class, () -> service.start(1L, 2L, false));
        version.setStatus("ready");
        version.setTenantId(9L);
        assertThrows(BusinessException.class, () -> service.download(1L, 2L));
        assertThrows(BusinessException.class, () -> service.status(1L, 2L));
        verifyNoInteractions(locks, converter, s3);
    }

    @Test
    void startsWorkerWithExistingUploadedObjectAndVersionSpecificTarget() throws Exception {
        assertEquals("idle", service.status(1L, 2L).status());
        assertThrows(BusinessException.class, () -> service.download(1L, 2L));
        assertEquals("running", service.start(1L, 2L, false).status());
        verify(locks, timeout(3000)).unlock(lock, "job");
        verify(converter).convert("5/models/1/v1/model.bin", target);
        version.setUpdatedAt(Instant.ofEpochMilli(456));
        assertNotEquals(target, "5/" + OnnxExportService.exportPath(version));
    }

    @Test
    void returnsCachedArtifactAndSignsOnlyTheCheckedObject() {
        when(s3.objectExists("bucket", target)).thenReturn(true);
        when(s3.presignDownload("bucket", target, Duration.ofMinutes(10))).thenReturn("signed");
        assertEquals("ready", service.start(1L, 2L, false).status());
        assertEquals(new OnnxExportService.Download("signed", "YOLO-v1.onnx"), service.download(1L, 2L));
        verify(locks).unlock(lock, "job");
        verifyNoInteractions(converter);
    }

    @Test
    void concurrentRequestDoesNotLaunchAnotherJob() {
        when(locks.tryLock(eq(lock), any())).thenReturn(null);
        when(redis.hasKey(lock)).thenReturn(true);
        assertEquals("running", service.start(1L, 2L, true).status());
        assertEquals("running", service.status(1L, 2L).status());
        verifyNoInteractions(converter);
    }

    @Test
    void failedRefreshKeepsLastSuccessfulFile() throws Exception {
        when(s3.objectExists("bucket", target)).thenReturn(true);
        doThrow(new OnnxConverter.InvalidModel("missing weights")).when(converter).convert(any(), any());
        service.start(1L, 2L, true);
        verify(locks, timeout(3000)).unlock(lock, "job");
        verify(values).set("error:onnx:" + target, "missing weights", Duration.ofDays(1));
        when(values.get("error:onnx:" + target)).thenReturn("missing weights");
        assertEquals(new OnnxExportService.Status("failed", "missing weights", true), service.status(1L, 2L));
        verify(s3, never()).deleteObject(any(), any());
    }
}
