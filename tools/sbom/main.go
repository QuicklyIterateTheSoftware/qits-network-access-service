// Command qits-sbom-merge adds the SBOMs of the image's Go binaries to the image's Maven SBOM
// (qits-3121), so the one document the release submits covers every binary in the image.
//
//	go run . -out sbom.json maven.json qits-node-tunnel.json qits-access-companion.json
//
// The first input is the base: its metadata, serial number and spec version are kept. From each
// further input, written by `cyclonedx-gomod bin`, it takes the binary (metadata.component) as an
// application component, every component and every dependency entry. A component or dependency
// that is already there by bom-ref is merged, not repeated. Each binary also becomes a
// dependency of the base's root component, because the image carries it.
//
// The cyclonedx-gomod tool is a `tool` of this module, so `go tool cyclonedx-gomod` resolves it
// through GOPROXY from the pins in go.sum, like every other module.
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"os"
)

func main() {
	out := flag.String("out", "", "where to write the merged SBOM")
	flag.Parse()
	if *out == "" || flag.NArg() < 2 {
		fmt.Fprintln(os.Stderr, "usage: qits-sbom-merge -out <file> <base.json> <go-binary.json>...")
		os.Exit(2)
	}
	docs := make([]bom, 0, flag.NArg())
	for _, path := range flag.Args() {
		doc, err := readBOM(path)
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		docs = append(docs, doc)
	}
	merged, err := merge(docs[0], docs[1:])
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	data, err := json.MarshalIndent(merged, "", "  ")
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	if err := os.WriteFile(*out, append(data, '\n'), 0o644); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

// bom is a CycloneDX JSON document. It stays a map, so fields this command does not know pass
// through unchanged.
type bom = map[string]any

func readBOM(path string) (bom, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber()
	var doc bom
	if err := dec.Decode(&doc); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	if doc["bomFormat"] != "CycloneDX" {
		return nil, fmt.Errorf("%s: not a CycloneDX document", path)
	}
	return doc, nil
}

func merge(base bom, binaries []bom) (bom, error) {
	components := objects(base["components"])
	dependencies := objects(base["dependencies"])
	componentAt := index(components, "bom-ref")
	dependencyAt := index(dependencies, "ref")

	addComponent := func(c map[string]any) {
		ref, _ := c["bom-ref"].(string)
		if i, ok := componentAt[ref]; ok && ref != "" {
			for k, v := range c {
				if _, set := components[i][k]; !set {
					components[i][k] = v
				}
			}
			return
		}
		componentAt[ref] = len(components)
		components = append(components, c)
	}
	addDependency := func(ref string, dependsOn []any) {
		if i, ok := dependencyAt[ref]; ok {
			dependencies[i]["dependsOn"] = union(dependencies[i]["dependsOn"], dependsOn)
			return
		}
		dependencyAt[ref] = len(dependencies)
		dependencies = append(dependencies, map[string]any{"ref": ref, "dependsOn": union(nil, dependsOn)})
	}

	var binaryRefs []any
	for _, doc := range binaries {
		meta, _ := doc["metadata"].(map[string]any)
		app, _ := meta["component"].(map[string]any)
		ref, _ := app["bom-ref"].(string)
		if ref == "" {
			return nil, errors.New("a Go SBOM has no metadata.component bom-ref: is it cyclonedx-gomod's?")
		}
		app = clone(app)
		// The binary's hashes and build settings are properties of the document's metadata in
		// cyclonedx-gomod's output; they describe this component, so they move with it.
		if props, ok := meta["properties"].([]any); ok {
			app["properties"] = append(objectsAsAny(app["properties"]), props...)
		}
		addComponent(app)
		binaryRefs = append(binaryRefs, ref)
		for _, c := range objects(doc["components"]) {
			addComponent(c)
		}
		for _, d := range objects(doc["dependencies"]) {
			r, _ := d["ref"].(string)
			deps, _ := d["dependsOn"].([]any)
			addDependency(r, deps)
		}
	}

	if meta, ok := base["metadata"].(map[string]any); ok {
		if root, ok := meta["component"].(map[string]any); ok {
			if ref, _ := root["bom-ref"].(string); ref != "" {
				addDependency(ref, binaryRefs)
			}
		}
	}

	merged := clone(base)
	merged["components"] = asAny(components)
	merged["dependencies"] = asAny(dependencies)
	return merged, nil
}

func objects(v any) []map[string]any {
	list, _ := v.([]any)
	out := make([]map[string]any, 0, len(list))
	for _, item := range list {
		if m, ok := item.(map[string]any); ok {
			out = append(out, m)
		}
	}
	return out
}

func asAny(list []map[string]any) []any {
	out := make([]any, len(list))
	for i, m := range list {
		out[i] = m
	}
	return out
}

func objectsAsAny(v any) []any {
	list, _ := v.([]any)
	return append([]any(nil), list...)
}

func index(list []map[string]any, key string) map[string]int {
	at := make(map[string]int, len(list))
	for i, m := range list {
		if k, ok := m[key].(string); ok && k != "" {
			at[k] = i
		}
	}
	return at
}

func union(existing any, add []any) []any {
	out := objectsAsAny(existing)
	seen := make(map[any]bool, len(out)+len(add))
	for _, v := range out {
		seen[v] = true
	}
	for _, v := range add {
		if !seen[v] {
			seen[v] = true
			out = append(out, v)
		}
	}
	return out
}

func clone(m map[string]any) map[string]any {
	out := make(map[string]any, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}
