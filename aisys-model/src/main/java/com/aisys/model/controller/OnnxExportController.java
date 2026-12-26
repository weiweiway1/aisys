package com.aisys.model.controller;

import com.aisys.common.core.response.ApiResponse;
import com.aisys.common.log.annotation.AuditLog;
import com.aisys.model.service.OnnxExportService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/models/{modelId}/versions/{versionId}/onnx")
public class OnnxExportController {
    private final OnnxExportService exports;

    public OnnxExportController(OnnxExportService exports) {
        this.exports = exports;
    }

    @PostMapping
    @AuditLog(action = "EXPORT", resource = "MODEL_VERSION", description = "导出 ONNX", resourceId = "#versionId")
    public ApiResponse<OnnxExportService.Status> start(@PathVariable Long modelId, @PathVariable Long versionId,
                                                       @RequestParam(defaultValue = "false") boolean refresh) {
        return ApiResponse.success(exports.start(modelId, versionId, refresh));
    }

    @GetMapping
    public ApiResponse<OnnxExportService.Status> status(@PathVariable Long modelId, @PathVariable Long versionId) {
        return ApiResponse.success(exports.status(modelId, versionId));
    }

    @PostMapping("/download")
    @AuditLog(action = "DOWNLOAD", resource = "MODEL_VERSION", description = "下载 ONNX", resourceId = "#versionId")
    public ApiResponse<OnnxExportService.Download> download(@PathVariable Long modelId, @PathVariable Long versionId) {
        return ApiResponse.success(exports.download(modelId, versionId));
    }
}
