package process

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/mcsm/agent/internal/files"
	"github.com/mcsm/agent/internal/helperjar"
	"github.com/mcsm/agent/internal/helpermod"
)

// An explicitly declared platform takes precedence. Only Fabric has legacy
// detection for servers imported without a platform.
func helperTarget(dir, platform string) (loader, folder string) {
	switch platform {
	case "paper", "purpur", "spigot":
		return platform, "plugins"
	case "fabric", "quilt", "forge", "neoforge":
		return platform, "mods"
	case "":
		if hasFabricMarkers(dir) {
			return "fabric", "mods"
		}
	}
	return "", ""
}

// Both paths belong to the manager. Remove a copy from the old directory
// when moving between plugins and mods, and both copies when disabling.
// Never follow a server-controlled directory link outside this server.
func removeHelper(dir, folder string) (bool, error) {
	root, err := os.OpenRoot(dir)
	if err != nil {
		return false, err
	}
	defer root.Close()
	name := filepath.Join(folder, helperjar.FileName)
	info, err := root.Lstat(name)
	if os.IsNotExist(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if !info.Mode().IsRegular() {
		return false, files.ErrNotRegular
	}
	return true, root.Remove(name)
}

// ensureHelperMod reconciles the helper jar in a server directory against
// whether the server wants it.
//
// Returns a human-readable note for the console when something changed or went
// wrong, and an empty string when there was nothing to say.
func ensureHelperMod(dir, platform, mcVersion string, enabled bool, resolver *helpermod.Resolver) string {
	loader, folder := helperTarget(dir, platform)
	removed := false
	for _, old := range []string{"mods", "plugins"} {
		if enabled && old == folder {
			continue
		}
		changed, err := removeHelper(dir, old)
		if err != nil {
			return "[mcsm] warning: could not remove helper mod: " + err.Error()
		}
		removed = removed || changed
	}
	if !enabled || loader == "" {
		if removed {
			return "[mcsm] helper mod removed (disabled for this server)"
		}
		return ""
	}
	target := filepath.Join(folder, helperjar.FileName)

	ctx, cancel := context.WithTimeout(context.Background(), helperResolveTimeout)
	defer cancel()

	resolved, err := helperResolver(resolver).Resolve(ctx, loader, mcVersion)

	switch {
	case err != nil:
		// We could not determine the right build — a network blip, a bad index.
		// Deliberately leave whatever is installed alone: deleting a working mod
		// because DNS hiccuped would be a far worse outcome than running a build
		// that is one release behind.
		return "[mcsm] warning: could not check for a helper mod build: " + err.Error()

	case resolved == nil:
		// Authoritatively nothing supports this version. Any installed jar is now
		// wrong for this server, and Fabric treats an unsatisfied dependency as
		// fatal — so a leftover jar would stop the server from booting.
		changed, err := removeHelper(dir, folder)
		if err != nil {
			return "[mcsm] warning: could not remove incompatible helper mod: " + err.Error()
		}
		if changed {
			return "[mcsm] helper mod removed (no build available for Minecraft " + describeVersion(mcVersion) + ")"
		}
		return "[mcsm] helper mod skipped (no build available for Minecraft " + describeVersion(mcVersion) + ")"
	}

	// Read and written only inside the server directory: with isolation on,
	// the server's own code can make mods/ a symlink to somewhere else.
	current, err := fileSHA256(dir, target)
	if err == nil && current == resolved.SHA256 {
		return "" // Already current; nothing to do and nothing to say.
	}

	if err := files.MkdirAllIn(dir, folder, 0o755); err != nil {
		return "[mcsm] warning: could not create helper directory: " + err.Error()
	}

	if err := files.WriteRegularAtomic(dir, target, resolved.Data, 0o644); err != nil {
		return "[mcsm] warning: could not install helper mod: " + err.Error()
	}

	action := "installed"
	if current != "" {
		action = "updated to"
	}
	return fmt.Sprintf("[mcsm] helper mod %s %s for Minecraft %s (%s)",
		action, describeModVersion(resolved.ModVersion), describeVersion(mcVersion), resolved.Source)
}

// helperResolveTimeout bounds the whole resolve, including any download. A
// server start must not hang on a slow mirror.
const helperResolveTimeout = 45 * time.Second

// HelperModResolver is the resolver used for server starts. Set once at agent
// startup. Nil falls back to embedded-only resolution, which is what tests and
// any caller without network configuration get.
var HelperModResolver *helpermod.Resolver

func helperResolver(r *helpermod.Resolver) *helpermod.Resolver {
	if r != nil {
		return r
	}
	if HelperModResolver != nil {
		return HelperModResolver
	}
	return EmbeddedOnlyResolver()
}

// EmbeddedOnlyResolver serves just the build compiled into this binary.
func EmbeddedOnlyResolver() *helpermod.Resolver {
	return &helpermod.Resolver{
		MaxProtocol: helperjar.ProtocolVersion,
		Fallback: helpermod.Fallback{
			Data:              helperjar.Bytes(),
			ModVersion:        helperjar.ModVersion,
			MinecraftVersions: helperjar.MinecraftVersions,
			ProtocolVersion:   helperjar.ProtocolVersion,
		},
	}
}

func describeModVersion(v string) string {
	if strings.TrimSpace(v) == "" {
		return "an unknown build"
	}
	return "v" + v
}

func describeVersion(mcVersion string) string {
	if strings.TrimSpace(mcVersion) == "" {
		return "an unknown version"
	}
	return mcVersion
}

func hasFabricMarkers(dir string) bool {
	for _, marker := range []string{"fabric-server-launch.jar", "fabric-server-launcher.jar"} {
		if _, err := os.Stat(filepath.Join(dir, marker)); err == nil {
			return true
		}
	}
	if info, err := os.Stat(filepath.Join(dir, "libraries", "net", "fabricmc")); err == nil && info.IsDir() {
		return true
	}
	return false
}

// IsManagedMod reports whether a jar in a server's mods or plugins directory is the one the
// manager installs.
//
// Mod reconciliation uses this to avoid adopting the helper as a user-installed
// mod — otherwise the panel would offer to update it against Modrinth, where it
// does not exist, and let someone delete it without turning the feature off.
func IsManagedMod(fileName string) bool {
	return filepath.Base(fileName) == helperjar.FileName
}

// HelperModSHA256 exposes the embedded jar's digest for callers that want to
// report which build is installed.
func HelperModSHA256() string {
	return helperjar.SHA256()
}

func fileSHA256(dir, rel string) (string, error) {
	data, err := files.ReadRegular(dir, rel, 0)
	if err != nil {
		return "", err
	}
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:]), nil
}
