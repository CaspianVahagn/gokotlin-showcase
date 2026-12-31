#!/usr/bin/env bash
# Lines that are neither blank nor comment (the //line directives of the generated Go are comments), counted the same way on
# all three sides: the original Go, the Kotlin sources and the Go that gokt makes of them.
# Run scripts/fetch-reference.sh and `gokt build` first; the last column of the tests needs `gokt test`, which adds them to gen/.
# The original keeps its queries in query.sql and lets sqlc generate the Go for them; the port writes them in sqlite/Queries.kt.
# sqlc's output is shown apart and is not in the total. The schema and the OpenAPI file are the same files and are not counted,
# and neither is tools/loadgen.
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
REF=reference/realworld.go
[ -d "$REF" ] || { echo "$REF missing: run scripts/fetch-reference.sh" >&2; exit 1; }
GEN=gen/cmd/goktrealworld
present() { for f in "$@"; do if [ -f "$f" ]; then echo "$f"; fi; done; }

echo "Code"
row part original Kotlin "Go"
tg=0; tk=0; tz=0
for r in main user profile article comment tag; do
  K=${r^}
  g=$(count "$REF/$r.go"); k=$(count "src/main/kotlin/$K.kt"); z=$(count "$GEN/$K.go")
  row "$r" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
done
g=$(count "$REF/internal/auth/jwt.go"); k=$(count src/main/kotlin/auth/Jwt.kt); z=$(count gen/auth/Jwt.go)
row auth "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
g=$(count "$REF/internal/sqlite/query.sql"); k=$(count src/main/kotlin/sqlite/*.kt); z=$(count gen/sqlite/{Queries,Transactions}.go)
row "queries (query.sql)" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
row total "$tg" "$tk" "$tz"
row "sqlc output" "$(count "$REF"/internal/sqlite/{query.sql.go,models.go,db.go})" "-" "-"

echo
echo "Tests"
row file original Kotlin "Go"
tg=0; tk=0; tz=0
for r in main user profile article comment tag; do
  K=${r^}
  g=$(count "$REF/${r}_test.go"); k=$(count $(present "src/test/kotlin/${K}Test.kt")); z=$(count $(present "$GEN/${K}Test_test.go"))
  row "$r" "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
done
g=$(count "$REF/internal/auth/jwt_test.go"); k=$(count src/test/kotlin/auth/JwtTest.kt); z=$(count $(present gen/auth/JwtTest_test.go))
row auth "$g" "$k" "$z"; tg=$((tg + g)); tk=$((tk + k)); tz=$((tz + z))
k=$(count src/test/kotlin/TestSupport.kt); z=$(count $(present "$GEN/TestSupport_test.go"))
row helpers "-" "$k" "$z"; tk=$((tk + k)); tz=$((tz + z))
row total "$tg" "$tk" "$tz"
