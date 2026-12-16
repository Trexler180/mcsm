package files

import (
	"archive/zip"
	"bytes"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

// mustBeInside fails the test unless p is base itself or under base.
func mustBeInside(t *testing.T, base, p string) {
	t.Helper()
	// Windows CI can spell the temp directory with an 8.3 alias. Resolve
	// expands that alias, so compare against the same physical directory.
	canonical, err := filepath.EvalSymlinks(base)
	if err != nil {
		t.Fatal(err)
	}
	rel, err := filepath.Rel(canonical, p)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		t.Fatalf("resolved path %q escapes base %q", p, base)
	}
}

func TestResolveContainsTraversal(t *testing.T) {
	base := t.TempDir()

	// Escape attempts must either error or clamp inside the base — Resolve
	// clamps via Clean("/"+path), so what matters is the invariant, not the
	// exact result.
	escapes := []string{
		"..",
		"../..",
		"../../etc/passwd",
		"a/../../x",
		"a/../../../x",
		"..\\..\\windows",
		"/../../x",
		"/etc/passwd",
		"C:\\Windows\\system32",
		"....//x",
	}
	for _, p := range escapes {
		got, err := Resolve(base, p)
		if err != nil {
			continue // rejected outright: fine
		}
		mustBeInside(t, base, got)
	}

	// Normal paths resolve inside the base.
	valid := []string{"", ".", "world/level.dat", "mods/some mod.jar", "a/b/c/d"}
	for _, p := range valid {
		got, err := Resolve(base, p)
		if err != nil {
			t.Fatalf("Resolve(%q) unexpectedly failed: %v", p, err)
		}
		mustBeInside(t, base, got)
	}
}

func TestResolveExisting(t *testing.T) {
	base := t.TempDir()
	sub := filepath.Join(base, "world")
	if err := os.MkdirAll(sub, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(sub, "level.dat"), []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}

	got, err := ResolveExisting(base, "world/level.dat")
	if err != nil {
		t.Fatalf("ResolveExisting failed on a real file: %v", err)
	}
	mustBeInside(t, base, got)

	if _, err := ResolveExisting(base, "does/not/exist"); err == nil {
		t.Fatal("ResolveExisting succeeded on a missing file")
	}
}

// TestResolveExistingSymlinkEscape verifies that a symlink inside the base
// pointing outside it is rejected after EvalSymlinks. Skips where symlink
// creation isn't permitted (default on Windows without dev mode).
func TestResolveExistingSymlinkEscape(t *testing.T) {
	root := t.TempDir()
	base := filepath.Join(root, "base")
	outside := filepath.Join(root, "outside")
	for _, d := range []string{base, outside} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	secret := filepath.Join(outside, "secret.txt")
	if err := os.WriteFile(secret, []byte("s"), 0o644); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(base, "link")
	if err := os.Symlink(outside, link); err != nil {
		t.Skipf("cannot create symlinks here: %v", err)
	}

	if _, err := ResolveExisting(base, "link/secret.txt"); err == nil {
		t.Fatal("ResolveExisting followed a symlink out of the base")
	}
}

func TestResolveForWrite(t *testing.T) {
	base := t.TempDir()
	if err := os.MkdirAll(filepath.Join(base, "configs"), 0o755); err != nil {
		t.Fatal(err)
	}

	// Writing into an existing dir and a not-yet-existing dir both resolve
	// inside the base.
	for _, p := range []string{"configs/new.yml", "brand/new/dir/file.txt"} {
		got, err := ResolveForWrite(base, p)
		if err != nil {
			t.Fatalf("ResolveForWrite(%q) failed: %v", p, err)
		}
		mustBeInside(t, base, got)
	}

	// The server root itself is a legal write target — an upload with no
	// subdirectory lands there. Its parent is outside the base, so resolving
	// must not walk up to it.
	for _, p := range []string{"/", "", ".", "//"} {
		got, err := ResolveForWrite(base, p)
		if err != nil {
			t.Fatalf("ResolveForWrite(%q) rejected the server root: %v", p, err)
		}
		mustBeInside(t, base, got)
	}

	// Traversal attempts obey the same invariant as Resolve.
	for _, p := range []string{"../evil.txt", "a/../../evil.txt"} {
		got, err := ResolveForWrite(base, p)
		if err != nil {
			continue
		}
		mustBeInside(t, base, got)
	}
}

// TestWriteUploadIntoServerRoot covers the path the server-icon flows take:
// upload into "/" with the file name carried by the multipart part.
func TestWriteUploadIntoServerRoot(t *testing.T) {
	base := t.TempDir()

	if err := WriteUpload(base, "/", "server-icon.png", strings.NewReader("png")); err != nil {
		t.Fatalf("WriteUpload into the server root failed: %v", err)
	}
	got, err := os.ReadFile(filepath.Join(base, "server-icon.png"))
	if err != nil {
		t.Fatalf("uploaded file missing: %v", err)
	}
	if string(got) != "png" {
		t.Fatalf("uploaded contents = %q, want %q", got, "png")
	}
}

// TestWriteUploadBuildsFolders covers a folder upload: the panel sends its files
// a few at a time, each naming a folder nothing has made yet, and they all race
// to create the same parents.
func TestWriteUploadBuildsFolders(t *testing.T) {
	base := t.TempDir()

	errs := make([]error, 64)
	var wg sync.WaitGroup
	for i := range errs {
		wg.Go(func() {
			dir := fmt.Sprintf("/config/mod/%d/deep", i%4)
			errs[i] = WriteUpload(base, dir, fmt.Sprintf("%d.toml", i), strings.NewReader("x"))
		})
	}
	wg.Wait()

	for i, err := range errs {
		if err != nil {
			t.Fatalf("upload %d failed: %v", i, err)
		}
		if _, err := os.Stat(filepath.Join(base, "config", "mod", fmt.Sprint(i%4), "deep", fmt.Sprintf("%d.toml", i))); err != nil {
			t.Fatalf("upload %d missing: %v", i, err)
		}
	}
}

// TestResolveForWriteSymlinkParentEscape verifies that writing through a
// symlinked parent directory that points outside the base is rejected.
func TestResolveForWriteSymlinkParentEscape(t *testing.T) {
	root := t.TempDir()
	base := filepath.Join(root, "base")
	outside := filepath.Join(root, "outside")
	for _, d := range []string{base, outside} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	link := filepath.Join(base, "link")
	if err := os.Symlink(outside, link); err != nil {
		t.Skipf("cannot create symlinks here: %v", err)
	}

	if _, err := ResolveForWrite(base, "link/evil.txt"); err == nil {
		t.Fatal("ResolveForWrite allowed writing through a symlink out of the base")
	}
}

func TestResolveForWriteSymlinkAncestorEscape(t *testing.T) {
	root := t.TempDir()
	base := filepath.Join(root, "base")
	outside := filepath.Join(root, "outside")
	for _, d := range []string{base, outside} {
		if err := os.MkdirAll(d, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Symlink(outside, filepath.Join(base, "link")); err != nil {
		t.Skipf("cannot create symlinks here: %v", err)
	}

	if _, err := ResolveForWrite(base, "link/new/file.txt"); err == nil {
		t.Fatal("ResolveForWrite allowed writing through a non-immediate symlink ancestor")
	}
	if err := WriteContent(base, "link/new/file.txt", []byte("escape")); err == nil {
		t.Fatal("WriteContent wrote through a symlink outside the root")
	}
	if _, err := os.Stat(filepath.Join(outside, "new", "file.txt")); !os.IsNotExist(err) {
		t.Fatalf("outside file exists after rejected write: %v", err)
	}
}

func TestZipDirDoesNotFollowSymlinkFiles(t *testing.T) {
	root := t.TempDir()
	base := filepath.Join(root, "base")
	outside := filepath.Join(root, "secret.txt")
	if err := os.MkdirAll(base, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(base, "safe.txt"), []byte("safe"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(outside, []byte("secret"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(base, "leak.txt")); err != nil {
		t.Skipf("cannot create symlinks here: %v", err)
	}

	var buf bytes.Buffer
	if err := ZipDir(base, "/", &buf); err != nil {
		t.Fatal(err)
	}
	zr, err := zip.NewReader(bytes.NewReader(buf.Bytes()), int64(buf.Len()))
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range zr.File {
		if f.Name == "leak.txt" {
			rc, err := f.Open()
			if err != nil {
				t.Fatal(err)
			}
			body, _ := io.ReadAll(rc)
			rc.Close()
			t.Fatalf("archive followed symlink and included %q", body)
		}
	}
}
