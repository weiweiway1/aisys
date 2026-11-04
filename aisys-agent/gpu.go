package main

import (
	"context"
	"encoding/csv"
	"fmt"
	"log"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

type GPUInfo struct {
	Index       int    `json:"index"`
	Model       string `json:"model"`
	UUID        string `json:"uuid"`
	MemoryTotal int64  `json:"memoryTotal"`
}

func parseGPUInfo(output string) ([]GPUInfo, error) {
	reader := csv.NewReader(strings.NewReader(output))
	reader.TrimLeadingSpace = true
	rows, err := reader.ReadAll()
	if err != nil {
		return nil, err
	}
	gpus := make([]GPUInfo, 0, len(rows))
	seen := map[int]bool{}
	for _, row := range rows {
		if len(row) != 4 {
			return nil, fmt.Errorf("invalid nvidia-smi GPU row")
		}
		index, e := strconv.Atoi(strings.TrimSpace(row[0]))
		if e != nil || index < 0 || seen[index] {
			return nil, fmt.Errorf("invalid or duplicate GPU index")
		}
		memory, e := strconv.ParseInt(strings.TrimSpace(row[2]), 10, 64)
		if e != nil || memory <= 0 {
			return nil, fmt.Errorf("invalid GPU memory")
		}
		name, uuid := strings.TrimSpace(row[1]), strings.TrimSpace(row[3])
		if name == "" || uuid == "" {
			return nil, fmt.Errorf("incomplete GPU identity")
		}
		seen[index] = true
		gpus = append(gpus, GPUInfo{index, name, uuid, memory * 1024 * 1024})
	}
	return gpus, nil
}

// Probe only locally available runtimes; enrollment never pulls a remote image.
func discoverGPUs(cfg *Config) []GPUInfo {
	result := []GPUInfo{}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	var command *exec.Cmd
	query := []string{"--query-gpu=index,name,memory.total,uuid", "--format=csv,noheader,nounits"}
	if binary, err := exec.LookPath("nvidia-smi"); err == nil {
		command = exec.CommandContext(ctx, binary, query...)
	} else if cfg.HostDockerSock && cfg.GPUProbeImage != "" {
		args := []string{"run", "--rm", "--pull=never", "--network", "none", "--gpus", "all", "--entrypoint", "nvidia-smi", cfg.GPUProbeImage}
		command = exec.CommandContext(ctx, "docker", append(args, query...)...)
	} else {
		return result
	}
	output, err := command.Output()
	if err != nil {
		log.Printf("[agent] GPU discovery unavailable: %v", err)
		return result
	}
	parsed, err := parseGPUInfo(string(output))
	if err != nil {
		log.Printf("[agent] GPU discovery invalid: %v", err)
		return result
	}
	log.Printf("[agent] discovered %d physical GPUs", len(parsed))
	return parsed
}
