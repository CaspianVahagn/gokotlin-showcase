#!/usr/bin/env bash
# Lines that are neither blank nor comment, counted as gokt-realworld/scripts/loc.sh does, for gokt-realworld and this project.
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
shell() { cat "$@" | grep -cvE '^[[:space:]]*(#|$)'; } # shell, Dockerfile, properties, yaml, .def
row() { printf '%-44s %7s %7s\n' "$@"; }
G=../gokt-realworld/src/main/kotlin
C=src/commonMain/kotlin/conduit

row "part" gokt KMP
gt=0; kt=0
part() { local name=$1 g=$2 k=$3; row "$name" "$g" "$k"; gt=$((gt + g)); kt=$((kt + k)); }
part "main, middleware, health, debug pages" "$(count $G/Main.kt)" "$(count $C/Main.kt $C/Health.kt)"
for f in User Profile Article Comment Tag; do part "$f.kt" "$(count $G/$f.kt)" "$(count $C/$f.kt)"; done
part "auth (JWT)" "$(count $G/auth/*.kt)" "$(count $C/auth/*.kt)"
part "queries, transactions" "$(count $G/sqlite/*.kt)" "$(count $C/sqlite/Queries.kt)"
row "subtotal, the application" $gt $kt
part "database access, driver errors" 0 "$(count $C/sqlite/Database.kt)"
part "HTTP server, routing, URLs" 0 "$(count $C/http/*.kt)"
part "JSON reading, errors, escapes" 0 "$(count $C/json/*.kt)"
part "flags, log, durations, quoting" 0 "$(count $C/golang/*.kt)"
part "platform: expect declarations" 0 "$(count $C/Platform.kt)"
part "platform: jvmMain" 0 "$(count src/jvmMain/kotlin/conduit/*.kt)"
part "platform: linuxX64Main with signals.def" 0 "$(($(count src/linuxX64Main/kotlin/conduit/*.kt) + $(sed 's/^#include/include/' src/nativeInterop/cinterop/signals.def | shell)))"
row "total" $gt $kt
row "commonTest" - "$(count $(find src/commonTest -name '*.kt'))"
echo
row "build files" "$(shell ../gokt-realworld/{build.gradle.kts,settings.gradle.kts,gradle.properties,gokt.yaml,go.mod})" "$(count build.gradle.kts settings.gradle.kts gradle.properties)"
row "Docker files" 0 "$(shell docker/{build,graal}.Dockerfile)"
row "scripts to build, test and clean" "$(shell ../gokt-realworld/scripts/build.sh)" "$(shell scripts/{build.sh,docker.sh,test.sh,clean-docker.sh,realworld-jvm})"
row "native-image configuration" 0 "$(cat src/jvmMain/resources/META-INF/native-image/conduit/realworld/* | wc -l)"
