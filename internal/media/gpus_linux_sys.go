package media

import (
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"meta/internal/store"
)

// Common Intel integrated GPU PCI device IDs (vendor 0x8086) -> friendly model.
var intelIGPUModels = map[uint64]string{
	0x4e55: "Intel UHD Graphics (Jasper Lake)", // 48EU 移动端衍生
	0x4e61: "Intel UHD Graphics (Jasper Lake)", // N5095 / N5105
	0x4e62: "Intel UHD Graphics (Jasper Lake)",
	0x4e70: "Intel UHD Graphics (Jasper Lake)", // N4500 等
	0x4e71: "Intel UHD Graphics (Jasper Lake)", // N6005 (32EU)
	0x4e80: "Intel UHD Graphics (Jasper Lake)",
	0x4e90: "Intel UHD Graphics (Jasper Lake)",
	0x46d0: "Intel UHD Graphics (Alder Lake-N)", // N100 / N97 / N305 等
	0x46d1: "Intel UHD Graphics (Alder Lake-N)",
	0x46d2: "Intel UHD Graphics (Alder Lake-N)",
	0x5917: "Intel UHD Graphics 620 (Kaby Lake-R)",
	0x3ea0: "Intel UHD Graphics (Whiskey Lake)",
	0x3e92: "Intel UHD Graphics 630 (Coffee Lake)",
	0x3e91: "Intel UHD Graphics 630 (Coffee Lake)",
	0x3e98: "Intel UHD Graphics 630 (Coffee Lake)",
	0x9a49: "Intel Iris Xe Graphics (Tiger Lake)",
	0x9a78: "Intel UHD Graphics (Tiger Lake-LP)",
	0xa780: "Intel UHD Graphics 770 (Raptor Lake)",
	0xa782: "Intel UHD Graphics 770 (Raptor Lake)",
	0xa720: "Intel UHD Graphics (Raptor Lake-P)",
	0x7d55: "Intel Arc Graphics (Meteor Lake 核显)",
	0x7dd5: "Intel Arc Graphics (Meteor Lake 核显)",
	0x6400: "Intel Graphics (Arrow Lake 核显)",
}

func readHexFile(path string) (uint64, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return 0, err
	}
	return strconv.ParseUint(strings.TrimPrefix(strings.TrimSpace(string(b)), "0x"), 16, 64)
}

func readTrim(path string) string {
	b, err := os.ReadFile(path)
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(b))
}

// driRenderNodes returns visible render node paths inside devDir (e.g. /dev/dri).
func driRenderNodes(devDir string) []string {
	matches, _ := filepath.Glob(filepath.Join(devDir, "renderD*"))
	out := make([]string, 0, len(matches))
	for _, m := range matches {
		// Only keep renderD<integer> (avoid e.g. backup names).
		base := strings.TrimPrefix(filepath.Base(m), "renderD")
		if _, err := strconv.Atoi(base); err == nil {
			out = append(out, m)
		}
	}
	sort.Strings(out)
	return out
}

// lspciSlotNames maps PCI slot (e.g. 0000:00:02.0) to a clean "Vendor Model" string.
func lspciSlotNames() map[string]string {
	out := map[string]string{}
	txt, err := runOut(5*time.Second, "lspci", "-Dmm", "-nn")
	if err != nil || txt == "" {
		return out
	}
	for _, line := range strings.Split(txt, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		slot := strings.Fields(line)[0]
		var quoted []string
		rest := line
		for {
			i := strings.IndexByte(rest, '"')
			if i < 0 {
				break
			}
			j := strings.IndexByte(rest[i+1:], '"')
			if j < 0 {
				break
			}
			quoted = append(quoted, rest[i+1:i+1+j])
			rest = rest[i+2+j:]
		}
		if len(quoted) >= 3 {
			model := stripHexBracket(quoted[2])
			vendor := stripHexBracket(quoted[1])
			out[strings.ToLower(slot)] = strings.TrimSpace(vendor + " " + model)
		}
	}
	return out
}

func stripHexBracket(s string) string {
	for {
		i := strings.LastIndex(s, " [")
		if i < 0 || !strings.HasSuffix(s, "]") {
			return strings.TrimSpace(s)
		}
		tag := s[i+2 : len(s)-1]
		if strings.IndexFunc(tag, func(r rune) bool {
			return !((r >= '0' && r <= '9') || (r >= 'a' && r <= 'f') || (r >= 'A' && r <= 'F'))
		}) >= 0 {
			return strings.TrimSpace(s)
		}
		s = strings.TrimSpace(s[:i])
	}
}

func parseDriverName(pciDir string) string {
	if lnk, err := os.Readlink(filepath.Join(pciDir, "driver")); err == nil {
		return filepath.Base(filepath.ToSlash(lnk))
	}
	for _, line := range strings.Split(readTrim(filepath.Join(pciDir, "uevent")), "\n") {
		if strings.HasPrefix(line, "DRIVER=") {
			return strings.TrimSpace(strings.TrimPrefix(line, "DRIVER="))
		}
	}
	return ""
}

// detectLinuxGPUs enumerates Intel/NVIDIA/AMD display controllers from PCI sysfs
// and cross-checks DRM driver binding. Works inside containers where PCI sysfs is
// mounted even when the /dev/dri render nodes were not passed through.
func detectLinuxGPUs() []store.GPU {
	return detectLinuxGPUsFrom("/sys/bus/pci/devices", lspciSlotNames())
}

func detectLinuxGPUsFrom(pciDir string, lspciNames map[string]string) []store.GPU {
	out := []store.GPU{}
	entries, err := os.ReadDir(pciDir)
	if err != nil {
		return out
	}
	for _, e := range entries {
		dir := filepath.Join(pciDir, e.Name())
		cls, err := readHexFile(filepath.Join(dir, "class"))
		if err != nil || (cls>>16)&0xff != 0x03 {
			continue // only VGA / 3D / Display controllers
		}
		vid, err1 := readHexFile(filepath.Join(dir, "vendor"))
		did, err2 := readHexFile(filepath.Join(dir, "device"))
		if err1 != nil || err2 != nil {
			continue
		}
		vendor, vendorLabel, ok := "", "", false
		switch vid {
		case 0x8086:
			vendor, vendorLabel, ok = "intel", "Intel", true
		case 0x10de:
			vendor, vendorLabel, ok = "nvidia", "NVIDIA", true
		case 0x1002, 0x1022:
			vendor, vendorLabel, ok = "amd", "AMD", true
		}
		if !ok {
			continue // skip BMC (ASPEED/Matrox) and virtual display adapters
		}
		name := ""
		if vendor == "intel" {
			if m, found := intelIGPUModels[did]; found {
				name = m
			}
		}
		if name == "" && lspciNames != nil {
			name = lspciNames[strings.ToLower(e.Name())]
		}
		if name == "" {
			name = fmt.Sprintf("%s Graphics (%04x:%04x)", vendorLabel, vid, did)
		}
		kind := "独显"
		switch vendor {
		case "intel":
			kind = "核显"
			// Arc Alchemist discrete SKUs (56a0-56ff) vs integrated
			if did >= 0x56a0 && did <= 0x56ff {
				kind = "独显"
			}
		}
		drv := parseDriverName(dir)
		if drv == "" {
			drv = "未绑定驱动"
		}
		out = append(out, store.GPU{
			Name:   name,
			Vendor: vendor,
			Kind:   kind,
			Driver: drv,
		})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Vendor < out[j].Vendor })
	return out
}
