#!/usr/bin/env bash
# Lines that are neither blank nor comment (the //line directives of the generated Go are comments), counted the same way on
# all three sides: the original Go, the Kotlin sources and the Go that gokt makes of them.
# Run scripts/fetch-reference.sh and `gokt build` first; the last column of the tests needs `gokt test`, which adds them to gen/.
# Each row is one directory: `renderer` does not include `renderer/html`; "." is the root package. The generated data tables
# are counted apart. Left out: upstream's fuzz tests, doc_test.go, testutil_test.go and the files of the build tags
# goldmark_v1_attribute and appengine || js, which are not ported. The command line program is not part of goldmark: its row
# compares tools/goldmark-ref (Go, written for this comparison) with src/main/kotlin/Main.kt and is not in the total.
set -euo pipefail
cd "$(dirname "$0")/.."
count() {
  cat /dev/null "$@" | awk '
    /^[[:space:]]*$/ { next }
    /^[[:space:]]*(\/\/|--)/ { next }
    /^[[:space:]]*\/\*/ { inblock = 1 }
    inblock { if ($0 ~ /\*\//) inblock = 0; next }
    { n++ } END { print n + 0 }'
}
row() { printf '%-28s %9s %9s %9s\n' "$@"; }
REF=reference/goldmark
[ -d "$REF" ] || { echo "$REF missing: run scripts/fetch-reference.sh" >&2; exit 1; }
data='Data\.(kt|go)$|\.gen\.go$'
skip='_v1(_test)?\.go$|util_safe\.go$|doc_test\.go$|testutil_test\.go$'
files() { # directory, name pattern, exclude pattern: the files of one directory level
  [ -d "$1" ] || return 0
  find "$1" -maxdepth 1 -type f -name "$2" | grep -v -E "$3" | LC_ALL=C sort || true
}
PACKAGES=". ast text util parser renderer renderer/html extension extension/ast"

echo "Library"
row package original Kotlin "Go"
tg=0; tk=0; tz=0
for p in $PACKAGES; do
  g=$(count $(files "$REF/$p" '*.go' "_test\.go$|$data|$skip"))
  k=$(count $(files "src/main/kotlin/goktmark/$p" '*.kt' "$data"))
  z=$(count $(files "gen/goktmark/$p" '*.go' "_test\.go$|$data"))
  row "$p" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
done
row total "$tg" "$tk" "$tz"

echo
echo "Command line program"
row cli "$(count tools/goldmark-ref/main.go)" "$(count src/main/kotlin/Main.kt)" "$(count $(files gen/cmd/goktmark '*.go' '_test\.go$'))"

echo
echo "Generated data tables"
row table original Kotlin "Go"
row html5 "$(count $REF/util/html5entities.gen.go)" "$(count src/main/kotlin/goktmark/util/Html5EntitiesData.kt)" "$(count gen/goktmark/util/Html5EntitiesData.go)"
row casefold "$(count $REF/util/unicode_case_folding.gen.go)" "$(count src/main/kotlin/goktmark/util/UnicodeCaseFoldingData.kt)" "$(count gen/goktmark/util/UnicodeCaseFoldingData.go)"

echo
echo "Tests (the Kotlin ones also compare traces with upstream, which upstream has no tests for)"
row package original Kotlin "Go"
tg=0; tk=0; tz=0
for p in $PACKAGES; do
  g=$(count $(files "$REF/$p" '*_test.go' "$skip"))
  k=$(count $(files "src/test/kotlin/goktmark/$p" '*.kt' '^$'))
  z=$(count $(files "gen/goktmark/$p" '*_test.go' '^$'))
  row "$p" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
done
g=$(count $(files "$REF/testutil" '*.go' "$skip")); k=$(count $(files src/testFixtures/kotlin/goktmark/testutil '*.kt' '^$')); z=$(count $(files gen/goktmark/testutil '*.go' '^$'))
row testutil "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
row total "$tg" "$tk" "$tz"
