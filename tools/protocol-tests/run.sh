#!/bin/sh
# Protocol tests on a desktop JVM (no phone, no camera).
#
#   tools/protocol-tests/run.sh <folder with the captured *.dump replies>
#
# Needs a JDK and the Kotlin command-line compiler (kotlinc, same version as the
# app's Kotlin plugin), e.g. from https://github.com/JetBrains/kotlin/releases.
# The replies are the ones captured from the camera (get_caminfo.dump, ...,
# set_camprop-set-takemode-p-post.xml); they are not in the repository because
# they contain the camera's serial numbers.
set -e
[ -d "$1" ] || { echo "usage: $0 <responses-folder>"; exit 2; }
HERE=$(cd "$(dirname "$0")" && pwd)
SRC="$HERE/../../app/src/main/java/org/rigacci/olyremote"
OPC="$SRC/opc"
RESP=$(cd "$1" && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT

echo "== Parser tests"
kotlinc "$OPC"/*.kt "$HERE/ParserTest.kt" -d "$OUT/parser.jar" 2>/dev/null
kotlin -cp "$OUT/parser.jar" ParserTestKt "$RESP"

echo "== Session tests (simulated camera)"
kotlinc "$OPC"/*.kt "$HERE/SessionTest.kt" -d "$OUT/session.jar" 2>/dev/null
kotlin -cp "$OUT/session.jar" SessionTestKt "$RESP"

echo "== Debug log tests"
kotlinc "$OPC"/*.kt "$SRC/debug/DebugRecorder.kt" "$HERE/SessionTest.kt" "$HERE/DebugRecorderTest.kt" -d "$OUT/debug.jar" 2>/dev/null
kotlin -cp "$OUT/debug.jar" DebugRecorderTestKt "$RESP"

echo "== Shooting tests (single, burst, movie, preview)"
kotlinc "$OPC"/*.kt "$HERE/SessionTest.kt" "$HERE/ShutterTest.kt" -d "$OUT/shutter.jar" 2>/dev/null
kotlin -cp "$OUT/shutter.jar" ShutterTestKt "$RESP"

echo "== Widget tests (set_camprop)"
kotlinc "$OPC"/*.kt "$HERE/SessionTest.kt" "$HERE/PropTest.kt" -d "$OUT/prop.jar" 2>/dev/null
kotlin -cp "$OUT/prop.jar" PropTestKt "$RESP"

echo "== Takemode rules (widgets active per takemode)"
kotlinc "$SRC/camera/TakeModeRules.kt" "$HERE/RulesTest.kt" -d "$OUT/rules.jar" 2>/dev/null
kotlin -cp "$OUT/rules.jar" RulesTestKt

echo "== RTP extension header (captured stream)"
kotlinc "$OPC"/*.kt "$HERE/LiveInfoTest.kt" -d "$OUT/liveinfo.jar" 2>/dev/null
kotlin -cp "$OUT/liveinfo.jar" LiveInfoTestKt "$HERE/rtp-extension-samples.txt"
