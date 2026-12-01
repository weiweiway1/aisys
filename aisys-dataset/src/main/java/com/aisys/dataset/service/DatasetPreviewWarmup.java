package com.aisys.dataset.service;

import com.aisys.common.core.context.UserContext;
import com.aisys.dataset.entity.DatasetVersion;
import com.aisys.dataset.mapper.DatasetVersionMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/** 服务就绪后，从最新创建的就绪版本开始预热图片预览。 */
@Component
class DatasetPreviewWarmup {
    private static final Logger log = LoggerFactory.getLogger(DatasetPreviewWarmup.class);
    private static final int BATCH_SIZE = 32;

    private final DatasetVersionMapper versions;
    private final DatasetPreviewService preview;
    private volatile Thread worker;

    DatasetPreviewWarmup(DatasetVersionMapper versions, DatasetPreviewService preview) {
        this.versions = versions;
        this.preview = preview;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        worker = Thread.ofVirtual().name("dataset-preview-warmup").start(this::warm);
    }

    @PreDestroy
    void stop() {
        if (worker != null) worker.interrupt();
    }

    private void warm() {
        int warmedVersions = 0;
        int warmedImages = 0;
        Long beforeId = null;
        try {
            while (warmedVersions < DatasetPreviewService.CACHED_VERSION_COUNT && !Thread.currentThread().isInterrupted()) {
                List<DatasetVersion> batch = candidates(beforeId);
                for (DatasetVersion version : batch) {
                    if (warmedVersions == DatasetPreviewService.CACHED_VERSION_COUNT
                            || Thread.currentThread().isInterrupted()) break;
                    int count = preview.warmImagePreview(DatasetVersionService.previewSource(version, version.getFormat()));
                    if (count > 0) {
                        warmedVersions++;
                        warmedImages += count;
                    }
                }
                if (batch.size() < BATCH_SIZE) break;
                beforeId = batch.getLast().getId();
            }
        } catch (Exception e) {
            log.warn("启动预缓存数据集图片失败: {}", e.getMessage());
        }
        log.info("启动预缓存数据集图片完成 versions={} images={}", warmedVersions, warmedImages);
    }

    private List<DatasetVersion> candidates(Long beforeId) {
        // 仅跨租户列举待预热版本。预览请求仍通过自己的租户上下文校验版本。
        UserContext.set(new UserContext.CurrentUser(null, null, List.of("ROLE_PLATFORM_ADMIN"),
                "dataset-preview-warmup", null, true));
        try {
            return versions.listImagePreviewCandidates(beforeId, BATCH_SIZE);
        } finally {
            UserContext.clear();
        }
    }
}
