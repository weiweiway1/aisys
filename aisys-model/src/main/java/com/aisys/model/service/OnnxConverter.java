package com.aisys.model.service;

import com.aisys.common.s3.service.S3StorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

/** Stream the exact uploaded version to the private CPU worker. Only validated output reaches S3. */
@Component
public class OnnxConverter {
    private final S3StorageService s3;
    private final URI endpoint;

    public OnnxConverter(S3StorageService s3, @Value("${aisys.model.onnx-endpoint:http://onnx-exporter:8090/export}") URI endpoint) {
        this.s3 = s3;
        this.endpoint = endpoint;
    }

    static final class InvalidModel extends IOException {
        InvalidModel(String message) { super(message); }
    }

    void convert(String source, String target) throws IOException {
        String bucket = s3.bucket();
        long size = s3.objectSize(bucket, source);
        if (size <= 0 || size > 32L * 1024 * 1024 * 1024) {
            throw new InvalidModel("模型文件为空或超过 32 GiB");
        }
        var http = (HttpURLConnection) endpoint.toURL().openConnection();
        http.setConnectTimeout(10_000);
        http.setReadTimeout(960_000);
        http.setInstanceFollowRedirects(false);
        http.setRequestMethod("POST");
        http.setRequestProperty("Content-Type", "application/octet-stream");
        http.setDoOutput(true);
        http.setFixedLengthStreamingMode(size);
        try {
            try (var out = http.getOutputStream(); var in = s3.getStream(bucket, source)) {
                in.transferTo(out);
            }
            int status = http.getResponseCode();
            if (status == 422 || status == 504 || status == 413) {
                try (var error = http.getErrorStream()) {
                    throw new InvalidModel(error == null ? "模型导出失败" :
                            new String(error.readNBytes(1024), StandardCharsets.UTF_8));
                }
            }
            long length = http.getContentLengthLong();
            if (status != 200 || length <= 0 || !"application/octet-stream".equals(http.getContentType())) {
                throw new IOException("Invalid converter response, status=" + status);
            }
            try (var result = http.getInputStream()) {
                s3.putStream(bucket, target, result, length, "application/octet-stream");
            }
        } finally {
            http.disconnect();
        }
    }
}
