package main

import "testing"

func TestParseRealGPUCapacity(t *testing.T) {
	g, err := parseGPUInfo("0, NVIDIA GeForce RTX 4090, 24564, GPU-example\n")
	if err != nil || len(g) != 1 || g[0].Index != 0 || g[0].MemoryTotal != 24564*1024*1024 {
		t.Fatalf("unexpected GPU capacity: %+v %v", g, err)
	}
}
func TestMalformedGPUCapacityNeverAdvertised(t *testing.T) {
	for _, s := range []string{"0, model, N/A, id", "0, model, 4, id\n0, model, 4, id", "x, model, 4, id", "0, , 4, id"} {
		if _, err := parseGPUInfo(s); err == nil {
			t.Fatalf("accepted malformed GPU: %q", s)
		}
	}
}
