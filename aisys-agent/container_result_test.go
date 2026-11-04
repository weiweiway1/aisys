package main

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func TestContainerOutcome(t *testing.T) {
	ok := map[string]any{"type": "result", "status": "completed", "result": map[string]any{"metrics": map[string]any{"top1_acc": 0.8}}}
	fail := map[string]any{"type": "result", "status": "failed", "error": "中文路径无法编码"}
	for _, tc := range []struct {
		name             string
		result           map[string]any
		exitErr, readErr error
		stopped          bool
		status, detail   string
	}{
		{"success", ok, nil, nil, false, "completed", ""},
		{"failed-with-zero-exit", fail, nil, nil, false, "failed", "中文路径无法编码"},
		{"nonzero", fail, errors.New("exit status 1"), nil, false, "failed", "exit status 1"},
		{"success-with-nonzero", ok, errors.New("exit status 137"), nil, false, "failed", "exit status 137"},
		{"missing-result", nil, nil, nil, false, "failed", "未返回 result"},
		{"read-error", ok, nil, errors.New("token too long"), false, "failed", "token too long"},
		{"cancelled", fail, errors.New("killed"), nil, true, "cancelled", ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			status, detail := containerOutcome(tc.result, tc.exitErr, tc.readErr, "stderr证据", tc.stopped, true)
			if status != tc.status || !strings.Contains(detail, tc.detail) {
				t.Fatalf("%s %q", status, detail)
			}
			if status == "failed" && !strings.Contains(detail, "stderr证据") {
				t.Fatal("lost stderr")
			}
		})
	}
	if !resultFailed(mergeResult(fail, ok)) {
		t.Fatal("success overwrote failure")
	}
}

func TestLongJSONLAndProcessExit(t *testing.T) {
	e := NewExecutor(&Config{})
	cmd, agent := &Command{TaskID: 9, TaskType: "EVALUATION"}, &Agent{}
	message := strings.Repeat("长异常", 1500)
	frame, _ := json.Marshal(map[string]any{"type": "result", "status": "failed", "error": message})
	parsed := e.handleJsonlLine(string(frame), cmd, agent)
	if parsed == nil || parsed["error"] != message {
		t.Fatal("JSON was truncated before parsing")
	}
	for _, status := range []string{"failed", "completed"} {
		t.Run(status, func(t *testing.T) {
			dir := t.TempDir()
			body := "#!/bin/sh\nprintf '%s\\n' '{\"type\":\"result\",\"status\":\"" + status + "\"}'\nexit 0\n"
			if err := os.WriteFile(filepath.Join(dir, "docker"), []byte(body), 0o700); err != nil {
				t.Fatal(err)
			}
			t.Setenv("PATH", dir)
			if got := e.runDockerAndStream(cmd, agent, "fixture", nil, true); got != (status == "completed") {
				t.Fatalf("success=%v", got)
			}
		})
	}
}

func TestLongErrorLogRetainsStructuredLevel(t *testing.T) {
	reports := make(chan Report, 1)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		upgrader := websocket.Upgrader{}
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		var report Report
		if conn.ReadJSON(&report) == nil {
			reports <- report
		}
	}))
	defer server.Close()
	conn, _, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http"), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	agent := &Agent{conn: conn}
	frame, _ := json.Marshal(map[string]any{"type": "log", "level": "ERROR", "message": strings.Repeat("异常堆栈", 1000)})
	NewExecutor(&Config{}).handleJsonlLine(string(frame), &Command{TaskID: 1}, agent)
	select {
	case report := <-reports:
		if report.Type != "log" || report.Level != "ERROR" || !strings.HasPrefix(report.Message, "异常堆栈") || len([]rune(report.Message)) > 2100 {
			t.Fatalf("lost structured log: %+v", report)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("no log forwarded")
	}
}

func TestMountPolicyCompatibility(t *testing.T) {
	dir := t.TempDir()
	for _, split := range []string{"train", "val", "test"} {
		if err := os.MkdirAll(filepath.Join(dir, split, "class"), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	path, mode, err := datasetMountForCommand(dir, "eval", nil)
	if err != nil || path != filepath.Join(dir, "val") || mode != "split" {
		t.Fatalf("legacy changed: %s %s %v", path, mode, err)
	}
	path, mode, err = datasetMountForCommand(dir, "eval", map[string]string{"AISYS_DATASET_MOUNT": "root"})
	if err != nil || path != dir || mode != "root" {
		t.Fatalf("root mode: %s %s %v", path, mode, err)
	}
	if _, _, err := datasetMountForCommand(dir, "eval", map[string]string{"AISYS_DATASET_MOUNT": "typo"}); err == nil {
		t.Fatal("ignored invalid config")
	}
}

func TestStderrBufferIsBounded(t *testing.T) {
	b := &tailBuffer{limit: 100}
	_, _ = b.Write([]byte(strings.Repeat("x", 200)))
	_, _ = b.Write([]byte("reason"))
	if len(b.data) != 100 || !strings.HasSuffix(b.String(), "reason") {
		t.Fatal("stderr tail lost")
	}
}

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestDatasetFailureDoesNotStartContainer(t *testing.T) {
	for _, tc := range []struct {
		name string
		code int
		body string
	}{
		{"download", 500, "failed"}, {"extraction", 200, "PK\x03\x04broken"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			calls := filepath.Join(dir, "calls")
			// Image inspect succeeds from cache. Any later docker run would be a bug.
			body := "#!/bin/sh\nprintf '%s\\n' \"$1\" >> \"$CALLS_FILE\"\nexit 0\n"
			if err := os.WriteFile(filepath.Join(dir, "docker"), []byte(body), 0o700); err != nil {
				t.Fatal(err)
			}
			t.Setenv("PATH", dir)
			t.Setenv("CALLS_FILE", calls)
			old := http.DefaultClient
			http.DefaultClient = &http.Client{Transport: roundTripFunc(func(*http.Request) (*http.Response, error) {
				return &http.Response{StatusCode: tc.code, Body: io.NopCloser(strings.NewReader(tc.body))}, nil
			})}
			t.Cleanup(func() { http.DefaultClient = old })
			e := NewExecutor(&Config{WorkDir: dir})
			e.runModelContainer(&Command{TaskID: 1, ImageName: "fixture", ImageTarUrl: "http://fixture/image", DatasetUrl: "http://fixture/data", TaskMode: "eval"}, &Agent{})
			got, err := os.ReadFile(calls)
			if err != nil || string(got) != "image\n" {
				t.Fatalf("docker was called after failed dataset: %q %v", got, err)
			}
		})
	}
}
