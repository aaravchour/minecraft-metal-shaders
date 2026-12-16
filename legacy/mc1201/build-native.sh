#!/bin/sh
# Builds libmm1201.dylib into the mod's resources: the 1.20.1 glue (src/main/native/mm.m) linked with the 26.x mod's whole
# native library (metal/src/main/native, the same sources and flags as metal/build.gradle's compileNative), so the 26.x
# backend and shading modules run under 1.20.1 unchanged. Needs Xcode's command line tools.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
NATIVE="$HERE/../../metal/src/main/native"
OUT="$HERE/src/main/resources/natives"
mkdir -p "$OUT"
SOURCES="mcmetal.m mclod.m lodseam.m lodmesh.c lodnoise.c rec.m mcown.m mccap.m mcshade.m mcshadow.m mcwater.m mcvl.m mctaa.m
	mcdynlight.m mcxdr.m mcclouds.m mc_fog.m mccompile.m mcgi.m mcfargi.m mcgientities.m mcgipixel.m mcgicapture.m"
FILES=""
for s in $SOURCES; do FILES="$FILES $NATIVE/$s"; done
# shellcheck disable=SC2086
clang -fno-objc-arc -O2 -Wall -arch arm64 -mmacosx-version-min=15.0 -dynamiclib -install_name @rpath/libmm1201.dylib \
	-I"$NATIVE" -framework AppKit -framework CoreGraphics -framework CoreVideo -framework Foundation -framework Metal \
	-framework QuartzCore -weak_framework MetalFX -lcompression \
	"$HERE/src/main/native/mm.m" $FILES -o "$OUT/libmm1201.dylib"
echo "built $OUT/libmm1201.dylib"
