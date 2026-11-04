package main

import (
	"archive/tar"
	"archive/zip"
	"bytes"
	"encoding/binary"
	"hash/crc32"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"golang.org/x/text/encoding/simplifiedchinese"
)

func unicodeExtra(raw, name string) []byte {
	b := make([]byte, 9)
	binary.LittleEndian.PutUint16(b, 0x7075)
	binary.LittleEndian.PutUint16(b[2:], uint16(5+len(name)))
	b[4] = 1
	binary.LittleEndian.PutUint32(b[5:], crc32.ChecksumIEEE([]byte(raw)))
	return append(b, []byte(name)...)
}

func TestZipNames(t *testing.T) {
	name := "test/加速_发动机失火/样本.png"
	gbk, err := simplifiedchinese.GB18030.NewEncoder().String(name)
	if err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		name, raw, encoding string
		flags               uint16
		extra               []byte
		wantErr             bool
	}{
		{"utf8", name, "", 0x800, nil, false},
		{"unflagged-utf8", name, "", 0, nil, false},
		{"gb18030", gbk, "gb18030", 0, nil, false},
		{"unknown-encoding", gbk, "", 0, nil, true},
		{"invalid-gb18030", "\xff", "gb18030", 0, nil, true},
		{"invalid-utf8-flag", gbk, "gb18030", 0x800, nil, true},
		{"unicode-extra", "legacy.png", "", 0, unicodeExtra("legacy.png", name), false},
		{"bad-unicode-crc", "legacy.png", "", 0, unicodeExtra("different", name), true},
		{"truncated-extra", "legacy.png", "", 0, []byte{0x75, 0x70}, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			got, err := zipEntryName(&zip.File{FileHeader: zip.FileHeader{Name: tc.raw, Flags: tc.flags, Extra: tc.extra}}, tc.encoding)
			if (err != nil) != tc.wantErr {
				t.Fatalf("got %q, %v", got, err)
			}
			if !tc.wantErr && got != name {
				t.Fatalf("got %q, want %q", got, name)
			}
		})
	}
}

func zipFixture(t *testing.T, headers ...zip.FileHeader) string {
	t.Helper()
	var b bytes.Buffer
	w := zip.NewWriter(&b)
	for _, header := range headers {
		f, err := w.CreateHeader(&header)
		if err != nil {
			t.Fatal(err)
		}
		if !strings.HasSuffix(header.Name, "/") {
			if _, err := io.WriteString(f, "unique-payload"); err != nil {
				t.Fatal(err)
			}
		}
	}
	if err := w.Close(); err != nil {
		t.Fatal(err)
	}
	p := filepath.Join(t.TempDir(), "data.zip")
	if err := os.WriteFile(p, b.Bytes(), 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestZipExtraction(t *testing.T) {
	name := "test/发动机/样本.png"
	raw, _ := simplifiedchinese.GB18030.NewEncoder().String(name)
	src := zipFixture(t, zip.FileHeader{Name: raw, NonUTF8: true})
	dst := t.TempDir()
	if err := extractZip(src, dst, "gb18030"); err != nil {
		t.Fatal(err)
	}
	if got, err := os.ReadFile(filepath.Join(dst, name)); err != nil || string(got) != "unique-payload" {
		t.Fatalf("%s %v", got, err)
	}
	for _, unsafe := range []string{"../escape", "/absolute", "C:/absolute", `..\escape`} {
		t.Run(unsafe, func(t *testing.T) {
			src := zipFixture(t, zip.FileHeader{Name: unsafe})
			if err := extractZip(src, t.TempDir(), ""); err == nil {
				t.Fatal("accepted unsafe path")
			}
		})
	}
	t.Run("decoded-collision", func(t *testing.T) {
		src := zipFixture(t, zip.FileHeader{Name: raw, NonUTF8: true}, zip.FileHeader{Name: name})
		if err := extractZip(src, t.TempDir(), "gb18030"); err == nil {
			t.Fatal("accepted collision")
		}
	})
	t.Run("unicode-extra-collision", func(t *testing.T) {
		src := zipFixture(t, zip.FileHeader{Name: "legacy", Extra: unicodeExtra("legacy", name)}, zip.FileHeader{Name: name})
		if err := extractZip(src, t.TempDir(), ""); err == nil {
			t.Fatal("accepted collision")
		}
	})
	t.Run("crc", func(t *testing.T) {
		src := zipFixture(t, zip.FileHeader{Name: "sample", Method: zip.Store})
		b, _ := os.ReadFile(src)
		i := bytes.Index(b, []byte("unique-payload"))
		if i < 0 {
			t.Fatal("missing payload")
		}
		b[i] ^= 1
		if err := os.WriteFile(src, b, 0o600); err != nil {
			t.Fatal(err)
		}
		if err := extractZip(src, t.TempDir(), ""); err == nil {
			t.Fatal("accepted corrupt CRC")
		}
	})
	t.Run("write-failure", func(t *testing.T) {
		dst := t.TempDir()
		if err := os.WriteFile(filepath.Join(dst, "test"), []byte("blocked"), 0o600); err != nil {
			t.Fatal(err)
		}
		if err := extractZip(src, dst, "gb18030"); err == nil {
			t.Fatal("ignored write failure")
		}
	})
	t.Run("symlink", func(t *testing.T) {
		dst := t.TempDir()
		if err := os.Symlink(t.TempDir(), filepath.Join(dst, "test")); err != nil {
			t.Fatal(err)
		}
		if err := extractZip(src, dst, "gb18030"); err == nil {
			t.Fatal("followed symlink")
		}
	})
}

func TestTarRejectsUnsafeAndTruncatedEntries(t *testing.T) {
	for _, header := range []*tar.Header{
		{Name: "../escape", Mode: 0o644, Size: 0},
		{Name: "link", Typeflag: tar.TypeSymlink, Linkname: "outside"},
	} {
		var b bytes.Buffer
		w := tar.NewWriter(&b)
		if err := w.WriteHeader(header); err != nil {
			t.Fatal(err)
		}
		if err := w.Close(); err != nil {
			t.Fatal(err)
		}
		if err := extractTarReader(tar.NewReader(&b), t.TempDir()); err == nil {
			t.Fatal("accepted unsafe tar")
		}
	}
	var b bytes.Buffer
	w := tar.NewWriter(&b)
	if err := w.WriteHeader(&tar.Header{Name: "sample", Mode: 0o644, Size: 100}); err != nil {
		t.Fatal(err)
	}
	if err := extractTarReader(tar.NewReader(&b), t.TempDir()); err == nil {
		t.Fatal("accepted truncated tar")
	}
}
