package main

import (
	"os"
	"path/filepath"
	"testing"
)

const mavenBOM = `{
  "bomFormat": "CycloneDX", "specVersion": "1.6", "serialNumber": "urn:uuid:base",
  "metadata": {"component": {"bom-ref": "pkg:maven/eu.wohlben.qits/service@1", "type": "application"}},
  "components": [{"bom-ref": "pkg:maven/io.quarkus/core@3", "type": "library"}],
  "dependencies": [{"ref": "pkg:maven/eu.wohlben.qits/service@1", "dependsOn": ["pkg:maven/io.quarkus/core@3"]}]
}`

func goBOM(binary string) string {
	return `{
  "bomFormat": "CycloneDX", "specVersion": "1.6", "serialNumber": "urn:uuid:` + binary + `",
  "metadata": {
    "component": {"bom-ref": "pkg:golang/qits.example/access-client?type=module#cmd/` + binary + `", "type": "application"},
    "properties": [{"name": "cdx:gomod:binary:name", "value": "` + binary + `"}]
  },
  "components": [{"bom-ref": "pkg:golang/golang.org/x/net@v0.39.0?type=module", "type": "library"}],
  "dependencies": [
    {"ref": "pkg:golang/qits.example/access-client?type=module#cmd/` + binary + `", "dependsOn": ["pkg:golang/golang.org/x/net@v0.39.0?type=module"]},
    {"ref": "pkg:golang/golang.org/x/net@v0.39.0?type=module"}
  ]
}`
}

func read(t *testing.T, text string) bom {
	t.Helper()
	path := filepath.Join(t.TempDir(), "bom.json")
	if err := os.WriteFile(path, []byte(text), 0o644); err != nil {
		t.Fatal(err)
	}
	doc, err := readBOM(path)
	if err != nil {
		t.Fatal(err)
	}
	return doc
}

func TestMergeAddsEveryBinaryOnce(t *testing.T) {
	merged, err := merge(read(t, mavenBOM), []bom{read(t, goBOM("a")), read(t, goBOM("b"))})
	if err != nil {
		t.Fatal(err)
	}
	if merged["serialNumber"] != "urn:uuid:base" {
		t.Errorf("the base's serial number is kept, got %v", merged["serialNumber"])
	}
	refs := map[string]int{}
	for _, c := range objects(merged["components"]) {
		refs[c["bom-ref"].(string)]++
	}
	for _, want := range []string{
		"pkg:maven/io.quarkus/core@3",
		"pkg:golang/qits.example/access-client?type=module#cmd/a",
		"pkg:golang/qits.example/access-client?type=module#cmd/b",
		"pkg:golang/golang.org/x/net@v0.39.0?type=module",
	} {
		if refs[want] != 1 {
			t.Errorf("component %s appears %d times, want once", want, refs[want])
		}
	}
	if len(refs) != 4 {
		t.Errorf("got %d components, want 4: %v", len(refs), refs)
	}

	deps := map[string][]any{}
	for _, d := range objects(merged["dependencies"]) {
		list, _ := d["dependsOn"].([]any)
		if _, dup := deps[d["ref"].(string)]; dup {
			t.Errorf("dependency %s appears twice", d["ref"])
		}
		deps[d["ref"].(string)] = list
	}
	root := deps["pkg:maven/eu.wohlben.qits/service@1"]
	if len(root) != 3 {
		t.Errorf("the root depends on its jar and both binaries, got %v", root)
	}

	for _, c := range objects(merged["components"]) {
		if c["bom-ref"] == "pkg:golang/qits.example/access-client?type=module#cmd/a" {
			if props := objects(c["properties"]); len(props) != 1 || props[0]["value"] != "a" {
				t.Errorf("the binary's properties move to its component, got %v", c["properties"])
			}
		}
	}
}

func TestMergeRefusesADocumentWithoutABinary(t *testing.T) {
	_, err := merge(read(t, mavenBOM), []bom{read(t, `{"bomFormat": "CycloneDX", "metadata": {}}`)})
	if err == nil {
		t.Fatal("a Go SBOM without metadata.component must be refused")
	}
}

func TestReadRefusesOtherFormats(t *testing.T) {
	path := filepath.Join(t.TempDir(), "spdx.json")
	if err := os.WriteFile(path, []byte(`{"spdxVersion": "SPDX-2.3"}`), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := readBOM(path); err == nil {
		t.Fatal("a document that is not CycloneDX must be refused")
	}
}
