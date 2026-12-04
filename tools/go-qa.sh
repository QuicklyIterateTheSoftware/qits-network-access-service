#!/bin/sh
# Go vet and Go tests for every Go module in this repository (qits-3121): access-client/ (the node
# helper and the companion in the image) and tools/sbom/ (the SBOM merge the image build runs).
#
# `./mvnw verify` runs this script last, in service/pom.xml, so the java-service recipe's QA step
# runs it with no recipe of our own. It writes what the go-service recipe writes, and the QA step
# submits `.qits-reports/` after the verify:
#
#     .qits-reports/go-<module>.xml        gotestsum's JUnit, one per module
#     .qits-reports/go-cover-<module>.out  the module's coverprofile
#
# <module> is the module's directory with each character outside [A-Za-z0-9._-] turned into `-`
# (access-client, tools-sbom), as in the go-service recipe.
#
# Modules resolve through $GOPROXY: in CI the lease sets it to the platform registry and mirror,
# and go never asks proxy.golang.org. A run outside CI with no `go` on PATH skips with one line; in
# CI ($CI=true) a missing `go` or `gotestsum` fails, so a gate never passes without the tests.
# `-Dqits.go-qa.skip=true` skips this script on purpose.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd -P)
cd "$root"
reports="$root/.qits-reports"

in_ci=false
[ "${CI:-}" = true ] && in_ci=true

if ! command -v go >/dev/null 2>&1; then
  if [ "$in_ci" = true ]; then
    echo "go-qa: go is not on PATH, and CI must vet and test the Go modules" >&2
    exit 1
  fi
  echo "go-qa: go is not on PATH; the Go modules are not vetted or tested here"
  exit 0
fi
junit=true
if ! command -v gotestsum >/dev/null 2>&1; then
  if [ "$in_ci" = true ]; then
    echo "go-qa: gotestsum is not on PATH, so CI gets no Go test report" >&2
    exit 1
  fi
  echo "go-qa: gotestsum is not on PATH; testing with go test, no JUnit report"
  junit=false
fi

modules=$(find . \( -name .git -o -name node_modules -o -name target -o -name vendor \
  -o -name testdata \) -prune -o -type f -name go.mod -print | sed 's#/go\.mod$##' | sort)
: "${modules:?go-qa: this repository has no go.mod}"
mkdir -p "$reports"

# Keep going after a red module, so that every module reports; fail at the end.
status=0
for dir in $modules; do
  tag=$(printf '%s' "${dir#./}" | tr -c 'A-Za-z0-9._-' '-')
  echo "go-qa: go vet and go test in $dir"
  (cd "$dir" && go vet ./...) || status=1
  if [ "$junit" = true ]; then
    (cd "$dir" && gotestsum --junitfile "$reports/go-$tag.xml" -- \
      -coverprofile="$reports/go-cover-$tag.out" ./...) || status=1
  else
    (cd "$dir" && go test -coverprofile="$reports/go-cover-$tag.out" ./...) || status=1
  fi
done
exit "$status"
