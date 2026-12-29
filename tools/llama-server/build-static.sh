#!/bin/sh
# Builds llama.cpp's llama-server as a static Linux program, which runs on any distribution (glibc or musl,
# Alpine included): the engine MajorDome installs on a node. Run inside an Alpine container:
#
#   docker run --rm -v "$PWD/out:/out" -v "$PWD/tools/llama-server:/build:ro" alpine:3.22 sh /build/build-static.sh b13656 [compat]
#
# Writes /out/llama-server-<tag>-linux-<arch>[-compat].tar.gz (llama-server and llama.cpp's LICENSE) and its .sha256.
set -eu

TAG="${1:?the llama.cpp release tag, e.g. b13656}"
VARIANT="${2:-}"
ARCH="$(uname -m)"
case "$ARCH" in
    x86_64) ARCH=amd64 ;;
    aarch64) ARCH=arm64 ;;
esac

apk add --no-cache build-base cmake git linux-headers file >/dev/null

git clone --quiet --depth 1 --branch "$TAG" https://github.com/ggml-org/llama.cpp /src
cd /src
# GGML_NATIVE=OFF: no tuning for the build machine's CPU. No libcurl: MajorDome downloads the models itself.
# The fast build: on x86-64, AVX2, FMA, F16C and BMI2 (every server CPU since 2013-2015); on arm64, ARMv8.2 with
# dot product (Graviton 2 and later, Ampere Altra, Neoverse, Raspberry Pi 5). The avx build (x86-64 only): AVX,
# F16C and SSE 4.2, for Intel Sandy Bridge and Ivy Bridge (2011-2012). The compat build, for CPUs without them (a
# virtual machine with a generic CPU model, a Raspberry Pi 4), uses none: the plain x86-64 or ARMv8.0
# instructions, several times slower. MajorDome picks one from the node's /proc/cpuinfo (LlamaOnNode.variant).
CPU_FLAGS=""
if [ "$ARCH" = arm64 ] && [ -z "$VARIANT" ]; then
    CPU_FLAGS="-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16"
elif [ "$ARCH" = arm64 ]; then
    CPU_FLAGS="-DGGML_CPU_ARM_ARCH=armv8-a"
elif [ "$VARIANT" = avx ]; then
    CPU_FLAGS="-DGGML_AVX2=OFF -DGGML_BMI2=OFF -DGGML_FMA=OFF"
elif [ -n "$VARIANT" ]; then
    CPU_FLAGS="-DGGML_SSE42=OFF -DGGML_AVX=OFF -DGGML_AVX2=OFF -DGGML_BMI2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF"
fi
# shellcheck disable=SC2086
cmake -B build -DCMAKE_BUILD_TYPE=Release $CPU_FLAGS \
    -DBUILD_SHARED_LIBS=OFF -DGGML_STATIC=ON -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF \
    -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
    -DCMAKE_EXE_LINKER_FLAGS="-static" >/dev/null
cmake --build build --target llama-server -j "$(nproc)" >/dev/null

BIN=build/bin/llama-server

# The avx and compat builds must not use what their CPUs lack. Checked before strip, by function: wuffs (the image
# decoder) has AVX2 functions that it calls only when cpuid reports AVX2, so they are left out.
case "$ARCH-$VARIANT" in
    amd64-avx) FORBIDDEN='%zmm|[[:space:]](vfn?m(add|sub)[a-z0-9]*|vperm[dq]|vperm2i128|vinserti128|vextracti128|vpbroadcast[bwdq]|vpgather[a-z]*|shlx|sarx|shrx|pdep|pext|bzhi|rorx|mulx)[[:space:]]' ;;
    amd64-compat) FORBIDDEN='%ymm|%zmm' ;;
    arm64-compat) FORBIDDEN='[[:space:]][su]dot[[:space:]]' ;;
    *) FORBIDDEN='' ;;
esac
if [ -n "$FORBIDDEN" ]; then
    # grep keeps the function headers and the matches (fast); awk names the function of each match
    objdump -d --no-show-raw-insn "$BIN" | grep -E "^[0-9a-f]+ <.*>:\$|$FORBIDDEN" | awk '
        /^[0-9a-f]+ <.*>:$/ { fn = $2; next }
        fn !~ /wuffs/ { n[fn]++ }
        END { bad = 0; for (f in n) { print "forbidden instructions in " f ": " n[f]; bad = 1 } exit bad }' >&2
    echo "no instruction this build's CPUs lack"
fi

strip "$BIN"
if file "$BIN" 2>/dev/null | grep -q dynamic; then
    echo "llama-server is not static" >&2
    exit 1
fi
"$BIN" --version

NAME="llama-server-$TAG-linux-$ARCH${VARIANT:+-$VARIANT}"
mkdir -p "/tmp/$NAME"
cp "$BIN" LICENSE "/tmp/$NAME/"
tar -C /tmp -czf "/out/$NAME.tar.gz" "$NAME"
cd /out && sha256sum "$NAME.tar.gz" > "$NAME.tar.gz.sha256"
cat "$NAME.tar.gz.sha256"
ls -la "/out/$NAME.tar.gz"
