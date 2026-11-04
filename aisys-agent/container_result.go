package main

import (
	"encoding/json"
	"fmt"
	"strings"
)

// Bound stderr in memory even when a framework emits a large traceback/progress stream.
type tailBuffer struct {
	data  []byte
	limit int
}

func (b *tailBuffer) Write(p []byte) (int, error) {
	n := len(p)
	if len(p) >= b.limit {
		b.data = append(b.data[:0], p[len(p)-b.limit:]...)
	} else {
		if overflow := len(b.data) + len(p) - b.limit; overflow > 0 {
			b.data = b.data[overflow:]
		}
		b.data = append(b.data, p...)
	}
	return n, nil
}

func (b *tailBuffer) String() string { return strings.ToValidUTF8(string(b.data), "�") }

func resultFailed(result map[string]any) bool {
	return result != nil && (strings.ToLower(strOr(result, "status", "")) != "completed" || strOr(result, "error", "") != "")
}

func mergeResult(previous, next map[string]any) map[string]any {
	// A later completed frame cannot erase an earlier failure.
	if resultFailed(previous) {
		return previous
	}
	return next
}

func containerOutcome(result map[string]any, exitErr, readErr error, stderr string, stopped, jsonl bool) (string, string) {
	if stopped {
		return "cancelled", ""
	}
	var reasons []string
	if jsonl && resultFailed(result) {
		reason := strOr(result, "error", "")
		if reason == "" {
			reason = "模型返回非成功终态: " + strOr(result, "status", "(missing)")
		}
		reasons = append(reasons, cleanLogLine(reason))
	}
	if exitErr != nil {
		reasons = append(reasons, "容器退出: "+exitErr.Error())
	}
	if readErr != nil {
		reasons = append(reasons, "读取容器输出失败: "+readErr.Error())
	}
	if jsonl && result == nil {
		reasons = append(reasons, "容器未返回 result 终态")
	}
	if jsonl && result != nil && !resultFailed(result) {
		if strOr(result, "type", "") != "result" {
			reasons = append(reasons, "容器未返回 result 终态")
		}
		encoded, err := json.Marshal(result)
		if err != nil || len(encoded) > 48*1024 {
			reasons = append(reasons, "模型结果无法序列化或超过 48 KiB；请仅上报精简指标")
		}
	}
	if len(reasons) == 0 {
		return "completed", ""
	}
	if tail := tailN(stderr, 4000); tail != "" {
		reasons = append(reasons, "container stderr (tail):\n"+tail)
	}
	return "failed", strings.Join(reasons, "\n")
}

// Full root is opt-in; legacy models retain the existing split-selection behavior.
func datasetMountForCommand(datasetDir, taskMode string, env map[string]string) (string, string, error) {
	switch policy := env["AISYS_DATASET_MOUNT"]; policy {
	case "", "legacy":
		path, mode := resolveDatasetMountDir(datasetDir, taskMode)
		return path, mode, nil
	case "root":
		return datasetDir, "root", nil // read-only; adapter stages caches under /output
	default:
		return "", "", fmt.Errorf("unsupported datasetMount: %q", policy)
	}
}
