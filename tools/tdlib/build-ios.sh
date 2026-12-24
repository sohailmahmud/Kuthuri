#!/usr/bin/env bash
# Builds TDLib for iOS from Telegram's source and OpenSSL's, as iosApp/Frameworks/TDJson.xcframework.
#
# Needs a Mac with Xcode, and cmake, ninja, gperf and openssl@3 from Homebrew. Takes ten minutes to an hour for each
# platform. Run it again to continue after an interruption.
#
# Usage: tools/tdlib/build-ios.sh [work directory]        PLATFORMS=iphonesimulator is enough for tests.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
# The same source as on Android.
eval "$(grep -E '^(TDLIB|OPENSSL)_(COMMIT|TAG)=' "$ROOT/tools/tdlib/build.sh")"
PLATFORMS=${PLATFORMS:-iphoneos iphonesimulator}
MINIMUM=16.0 # As in iosApp/project.yml.
JOBS=${JOBS:-$(sysctl -n hw.ncpu)}
WORK=$(mkdir -p "${1:-$ROOT/build/tdlib-ios}" && cd "${1:-$ROOT/build/tdlib-ios}" && pwd)
OUT=$ROOT/iosApp/Frameworks/TDJson.xcframework
cd "$WORK"

quietly() { # Shows what a command said only if it fails.
    "$@" > "$WORK/last.log" 2>&1 || { tail -n 60 "$WORK/last.log" >&2; exit 1; }
}

checkout() { # directory, address, what to fetch, expected commit
    [ -d "$1" ] || git init -q "$1"
    if [ "$(git -C "$1" rev-parse -q --verify HEAD || true)" != "$4" ]; then
        git -C "$1" fetch -q --depth 1 "$2" "$3"
        git -C "$1" checkout -q FETCH_HEAD
    fi
    [ "$(git -C "$1" rev-parse HEAD)" = "$4" ] || { echo "$1 is not the expected commit" >&2; exit 1; }
}
checkout td https://github.com/tdlib/td.git "$TDLIB_COMMIT" "$TDLIB_COMMIT"
checkout openssl https://github.com/openssl/openssl.git "refs/tags/$OPENSSL_TAG" "$OPENSSL_COMMIT"

mkdir -p headers
echo '#define TDJSON_EXPORT' > headers/tdjson_export.h
sed 's|"td/telegram/tdjson_export.h"|"tdjson_export.h"|' td/td/telegram/td_json_client.h > headers/td_json_client.h
printf 'module TDJson {\n    header "td_json_client.h"\n    link "z"\n    link "c++"\n    export *\n}\n' > headers/module.modulemap

arguments=()
for platform in $PLATFORMS; do
    case $platform in
        iphoneos) target=ios64-xcrun; flag=-miphoneos-version-min=$MINIMUM ;;
        iphonesimulator) target=iossimulator-arm64-xcrun; flag=-mios-simulator-version-min=$MINIMUM ;;
    esac
    ssl=$WORK/ssl-$platform
    if [ ! -f "$ssl/lib/libssl.a" ]; then
        echo "== OpenSSL for $platform"
        mkdir -p "ssl-build-$platform"
        (cd "ssl-build-$platform" &&
            quietly ../openssl/Configure $target no-shared no-tests no-apps no-docs "$flag" --prefix="$ssl" --libdir=lib &&
            quietly make -s -j"$JOBS" build_libs && quietly make -s install_dev)
    fi
    # Part of TDLib's source is written by programs that have to run here, so they need OpenSSL for the Mac.
    if [ ! -f generated ]; then
        echo "== Generated source"
        quietly cmake -G Ninja -S td -B generate -DCMAKE_BUILD_TYPE=Release \
            -DOPENSSL_ROOT_DIR="$(brew --prefix openssl@3)"
        quietly cmake --build generate --target prepare_cross_compiling --parallel "$JOBS"
        touch generated
    fi
    echo "== TDLib for $platform"
    quietly cmake -G Ninja -S td -B "build-$platform" -DCMAKE_BUILD_TYPE=MinSizeRel -DCMAKE_SYSTEM_NAME=iOS \
        -DCMAKE_OSX_SYSROOT="$platform" -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=$MINIMUM \
        -DOPENSSL_FOUND=1 -DOPENSSL_INCLUDE_DIR="$ssl/include" -DOPENSSL_CRYPTO_LIBRARY="$ssl/lib/libcrypto.a" \
        -DOPENSSL_SSL_LIBRARY="$ssl/lib/libssl.a" -DOPENSSL_LIBRARIES="$ssl/lib/libssl.a;$ssl/lib/libcrypto.a"
    cmake --build "build-$platform" --target tdjson_static --parallel "$JOBS"
    mkdir -p "merged/$platform"
    find "build-$platform" -name '*.a' -print0 | xargs -0 xcrun libtool -static -no_warning_for_no_symbols \
        -o "merged/$platform/libTDJson.a" "$ssl/lib/libssl.a" "$ssl/lib/libcrypto.a"
    arguments+=(-library "merged/$platform/libTDJson.a" -headers headers)
done

rm -rf "$OUT"
mkdir -p "$(dirname "$OUT")"
xcodebuild -create-xcframework "${arguments[@]}" -output "$OUT"
