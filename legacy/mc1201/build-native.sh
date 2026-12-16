#!/bin/sh
# Builds libmm1201.dylib (src/main/native/mm.m) into the mod's resources. Needs Xcode's command line tools.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
OUT="$HERE/src/main/resources/natives"
mkdir -p "$OUT"
clang -arch arm64 -mmacosx-version-min=13.0 -O2 -fobjc-arc -dynamiclib \
	-framework Cocoa -framework Metal -framework QuartzCore \
	"$HERE/src/main/native/mm.m" -o "$OUT/libmm1201.dylib"
echo "built $OUT/libmm1201.dylib"
