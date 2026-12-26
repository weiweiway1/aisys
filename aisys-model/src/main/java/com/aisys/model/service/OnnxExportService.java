package com.aisys.model.service;

import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import com.aisys.common.redis.lock.DistributedLock;
import com.aisys.common.s3.service.S3StorageService;
import com.aisys.model.constant.ModelConstants;
import com.aisys.model.constant.ModelErrorCode;
import com.aisys.model.entity.ModelVersion;
import com.aisys.model.mapper.ModelVersionMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Service
@Transactional(readOnly = true)
public class OnnxExportService {
    private static final Logger log = LoggerFactory.getLogger(OnnxExportService.class);
    private final ModelVersionMapper versions;
    private final S3StorageService s3;
    private final DistributedLock locks;
    private final StringRedisTemplate redis;
    private final OnnxConverter converter;
    // The converter processes one archive at a time. Queue only object keys, never bytes or credentials.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon().name("onnx-export-", 0).factory());

    public OnnxExportService(ModelVersionMapper versions, S3StorageService s3, DistributedLock locks,
                             StringRedisTemplate redis, OnnxConverter converter) {
        this.versions = versions;
        this.s3 = s3;
        this.locks = locks;
        this.redis = redis;
        this.converter = converter;
    }

    public record Status(String status, String message, boolean downloadable) {}
    public record Download(String url, String fileName) {}

    private record Job(String source, String target, String fileName) {
        String lock() { return "lock:onnx:" + target; }
        String failure() { return "error:onnx:" + target; }
    }

    public static String exportPath(ModelVersion version) {
        return "models/" + version.getModelId() + "/exports/" + version.getId()
                + "/" + version.getUpdatedAt().toEpochMilli() + ".onnx";
    }

    private Job resolve(Long modelId, Long versionId) {
        ModelVersion v = versions.selectById(versionId);
        if (v == null || !modelId.equals(v.getModelId()) || v.getTenantId() == null
                || !(v.getTenantId().equals(UserContext.getTenantId()) || UserContext.isPlatformAdmin())) {
            throw new BusinessException(ModelErrorCode.MODEL_VERSION_NOT_FOUND);
        }
        if (!ModelConstants.VERSION_STATUS_READY.equals(v.getStatus()) ||
                v.getStoragePath() == null || v.getStoragePath().isBlank()) {
            throw new BusinessException(ModelErrorCode.VERSION_NOT_READY);
        }
        String prefix = v.getTenantId() + "/";
        String name = (v.getModelName() + "-" + v.getVersion()).replaceAll("[^\\p{L}\\p{N}._-]", "_");
        return new Job(prefix + v.getStoragePath(), prefix + exportPath(v), name + ".onnx");
    }

    public Status status(Long modelId, Long versionId) {
        Job job = resolve(modelId, versionId);
        if (Boolean.TRUE.equals(redis.hasKey(job.lock()))) {
            return new Status("running", null, false);
        }
        boolean ready = s3.objectExists(s3.bucket(), job.target());
        String failure = redis.opsForValue().get(job.failure());
        if (failure != null) return new Status("failed", failure, ready);
        return new Status(ready ? "ready" : "idle", null, ready);
    }

    public Download download(Long modelId, Long versionId) {
        Job job = resolve(modelId, versionId);
        if (!s3.objectExists(s3.bucket(), job.target())) {
            throw new BusinessException(ModelErrorCode.BAD_REQUEST, "ONNX 文件尚未生成，请先导出");
        }
        return new Download(s3.presignDownload(s3.bucket(), job.target(), Duration.ofMinutes(10)), job.fileName());
    }

    public Status start(Long modelId, Long versionId, boolean refresh) {
        Job job = resolve(modelId, versionId);
        String token = locks.tryLock(job.lock(), Duration.ofMinutes(2));
        if (token == null) return new Status("running", null, false);
        boolean submitted = false;
        try {
            redis.delete(job.failure());
            if (!refresh && s3.objectExists(s3.bucket(), job.target())) {
                return new Status("ready", null, true);
            }
            executor.execute(() -> convert(job, token));
            submitted = true;
            return new Status("running", null, false);
        } catch (RejectedExecutionException e) {
            throw new BusinessException(ModelErrorCode.BAD_REQUEST, "导出队列已满，请稍后再试");
        } finally {
            if (!submitted) locks.unlock(job.lock(), token);
        }
    }

    private void convert(Job job, String token) {
        try {
            converter.convert(job.source(), job.target());
        } catch (Exception e) {
            log.warn("ONNX 导出失败 target={}", job.target(), e);
            String message = e instanceof OnnxConverter.InvalidModel ? e.getMessage()
                    : "导出服务或对象存储不可用，请稍后重试或联系管理员";
            redis.opsForValue().set(job.failure(), message, Duration.ofDays(1));
        } finally {
            locks.unlock(job.lock(), token);
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
