#!/usr/bin/env sh
# Builds dist/Typographust4J.jar using JDK javac + jar (no Gradle/Maven required).
# Usage: ./build-jar.sh

set -eu

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC_DIR="$PROJECT_ROOT/src"
OUT_DIR="$PROJECT_ROOT/out/production/Typographust4J"
DIST_DIR="$PROJECT_ROOT/dist"
MANIFEST="$PROJECT_ROOT/META-INF/MANIFEST.MF"
JAR_FILE="$DIST_DIR/Typographust4J.jar"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JAVAC="$JAVA_HOME/bin/javac"
    JAR="$JAVA_HOME/bin/jar"
elif command -v javac >/dev/null 2>&1; then
    JAVAC="$(command -v javac)"
    JAR="$(command -v jar)"
else
    echo "Error: Could not locate javac. Set JAVA_HOME or add JDK bin to PATH." >&2
    exit 1
fi

echo "Using JDK: $(dirname "$JAVAC")"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR" "$DIST_DIR"

ARG_FILE="$(mktemp)"
trap 'rm -f "$ARG_FILE"' EXIT

find "$SRC_DIR" -name '*.java' | sort > "$ARG_FILE"
COUNT="$(wc -l < "$ARG_FILE" | tr -d ' ')"
echo "Compiling $COUNT source files..."

"$JAVAC" -Xlint:all,-serial -encoding UTF-8 -d "$OUT_DIR" "@$ARG_FILE"

echo "Packaging $JAR_FILE..."
"$JAR" --create --file "$JAR_FILE" --manifest "$MANIFEST" -C "$OUT_DIR" .

echo "Done: $JAR_FILE"
