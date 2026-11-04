package main

import (
	"archive/tar"
	"archive/zip"
	"compress/gzip"
	"encoding/binary"
	"fmt"
	"hash/crc32"
	"io"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"golang.org/x/text/encoding/simplifiedchinese"
)

// ZIP legacy encodings are opt-in: undecodable names must not silently change labels.
func zipEntryName(f *zip.File, encoding string) (string, error) {
	if encoding != "" && encoding != "gb18030" {
		return "", fmt.Errorf("unsupported ZIP filename encoding: %q", encoding)
	}
	if f.Flags&0x800 != 0 {
		if !utf8.ValidString(f.Name) {
			return "", fmt.Errorf("invalid UTF-8 ZIP name: %q", f.Name)
		}
		return f.Name, nil
	}
	// Info-ZIP Unicode Path (0x7075): version, CRC32 of original name, UTF-8 name.
	var unicodeName string
	for extra := f.Extra; len(extra) > 0; {
		if len(extra) < 4 {
			return "", fmt.Errorf("truncated ZIP extra field: %q", f.Name)
		}
		id, size := binary.LittleEndian.Uint16(extra), int(binary.LittleEndian.Uint16(extra[2:]))
		extra = extra[4:]
		if size > len(extra) {
			return "", fmt.Errorf("truncated ZIP extra value: %q", f.Name)
		}
		value := extra[:size]
		extra = extra[size:]
		if id != 0x7075 {
			continue
		}
		if len(value) < 5 || value[0] != 1 || binary.LittleEndian.Uint32(value[1:5]) != crc32.ChecksumIEEE([]byte(f.Name)) {
			return "", fmt.Errorf("invalid ZIP Unicode path metadata: %q", f.Name)
		}
		name := string(value[5:])
		if name == "" || !utf8.ValidString(name) || (unicodeName != "" && unicodeName != name) {
			return "", fmt.Errorf("invalid or conflicting ZIP Unicode path: %q", f.Name)
		}
		unicodeName = name
	}
	if unicodeName != "" {
		return unicodeName, nil
	}
	if encoding == "" && utf8.ValidString(f.Name) {
		return f.Name, nil
	}
	if encoding != "gb18030" {
		return "", fmt.Errorf("ZIP name is not UTF-8; declare zipFilenameEncoding=gb18030 for a verified GBK/GB18030 archive: %q", f.Name)
	}
	decoded, err := simplifiedchinese.GB18030.NewDecoder().String(f.Name)
	if err != nil || strings.ContainsRune(decoded, utf8.RuneError) {
		return "", fmt.Errorf("invalid GB18030 ZIP name: %q", f.Name)
	}
	encoded, err := simplifiedchinese.GB18030.NewEncoder().String(decoded)
	if err != nil || encoded != f.Name {
		return "", fmt.Errorf("ambiguous GB18030 ZIP name: %q", f.Name)
	}
	return decoded, nil
}

func safeJoin(dst, name string) (string, error) {
	if name == "" || strings.ContainsAny(name, "\x00\\:") || filepath.IsAbs(name) || !utf8.ValidString(name) {
		return "", fmt.Errorf("unsafe archive entry: %q", name)
	}
	for _, part := range strings.Split(name, "/") {
		if part == ".." {
			return "", fmt.Errorf("unsafe archive entry: %q", name)
		}
	}
	target := filepath.Join(dst, name)
	// Also reject existing symlinks in any component. Extraction never creates links.
	for p := target; ; p = filepath.Dir(p) {
		if info, err := os.Lstat(p); err == nil && info.Mode()&os.ModeSymlink != 0 {
			return "", fmt.Errorf("archive target contains symlink: %s", p)
		} else if err != nil && !os.IsNotExist(err) {
			return "", err
		}
		if p == filepath.Clean(dst) || p == filepath.Dir(p) {
			break
		}
	}
	return target, nil
}

func writeArchiveFile(path string, src io.Reader) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	out, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o644)
	if err != nil {
		return err
	}
	_, copyErr := io.Copy(out, src)
	closeErr := out.Close()
	if copyErr != nil {
		return copyErr
	}
	return closeErr
}

func extractZip(src, dst, encoding string) error {
	r, err := zip.OpenReader(src)
	if err != nil {
		return err
	}
	defer r.Close()
	seen := map[string]bool{}
	for _, f := range r.File {
		name, err := zipEntryName(f, encoding)
		if err != nil {
			return err
		}
		p, err := safeJoin(dst, name)
		if err != nil {
			return err
		}
		if seen[p] {
			return fmt.Errorf("duplicate decoded archive path: %q", name)
		}
		seen[p] = true
		if f.Mode().IsDir() {
			if f.UncompressedSize64 != 0 || f.CRC32 != 0 {
				return fmt.Errorf("invalid ZIP directory data: %q", name)
			}
			if err := os.MkdirAll(p, 0o755); err != nil {
				return err
			}
			continue
		}
		if !f.Mode().IsRegular() {
			return fmt.Errorf("unsupported ZIP entry type: %q", name)
		}
		rc, err := f.Open()
		if err != nil {
			return fmt.Errorf("open ZIP entry %q: %w", name, err)
		}
		writeErr := writeArchiveFile(p, rc) // Reading to EOF verifies CRC.
		closeErr := rc.Close()
		if writeErr != nil {
			return fmt.Errorf("extract ZIP entry %q: %w", name, writeErr)
		}
		if closeErr != nil {
			return closeErr
		}
	}
	return nil
}

func extractTarGz(src, dst string) error {
	f, err := os.Open(src)
	if err != nil {
		return err
	}
	defer f.Close()
	gz, err := gzip.NewReader(f)
	if err != nil {
		return err
	}
	defer gz.Close()
	if err := extractTarReader(tar.NewReader(gz), dst); err != nil {
		return err
	}
	_, err = io.Copy(io.Discard, gz) // Verify gzip trailer, including CRC.
	return err
}

func extractTar(src, dst string) error {
	f, err := os.Open(src)
	if err != nil {
		return err
	}
	defer f.Close()
	return extractTarReader(tar.NewReader(f), dst)
}

func extractTarReader(tr *tar.Reader, dst string) error {
	seen := map[string]bool{}
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
		p, err := safeJoin(dst, hdr.Name)
		if err != nil {
			return err
		}
		if seen[p] {
			return fmt.Errorf("duplicate archive path: %q", hdr.Name)
		}
		seen[p] = true
		switch hdr.Typeflag {
		case tar.TypeDir:
			err = os.MkdirAll(p, 0o755)
		case tar.TypeReg, tar.TypeRegA:
			err = writeArchiveFile(p, tr)
		default:
			return fmt.Errorf("unsupported TAR entry type: %q", hdr.Name)
		}
		if err != nil {
			return fmt.Errorf("extract TAR entry %q: %w", hdr.Name, err)
		}
	}
}
