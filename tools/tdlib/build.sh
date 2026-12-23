#!/usr/bin/env bash
# Builds TDLib for Android from Telegram's source and OpenSSL's, and puts it into a local Maven repository that the
# app's build then uses in place of the third-party package. See docs/release/releasing.md.
#
# Needs Linux on x86-64 with about 15 GB of disk and 8 GB of memory, and: git, curl, unzip, cmake, ninja, gperf, php, perl, make,
# a C++ compiler, zlib and OpenSSL headers, and a JDK. Takes from half an hour to a few hours. Run it again to continue after an interruption.
#
# Usage: tools/tdlib/build.sh [work directory]        JOBS=2 limits how many files are compiled at once.
set -euo pipefail

# Fixed by content, not by name: what is built must not change unless this file does.
TDLIB_COMMIT=dd1b761fda7e47f4e0275c4d319f80a04db1997f
TDLIB_VERSION=1.8.56
OPENSSL_TAG=openssl-3.5.9
OPENSSL_COMMIT=45e844fa2a14ec92d146bd8f5778ac130b6625fb
NDK=r28c
NDK_SHA1=a7b54a5de87fecd125a17d54f73c446199e72a64
ABIS="arm64-v8a armeabi-v7a x86_64"
API=26 # The app's minSdk.

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
WORK=$(mkdir -p "${1:-$ROOT/build/tdlib}" && cd "${1:-$ROOT/build/tdlib}" && pwd)
OUT=$ROOT/tools/tdlib/repository/app/kuthuri/tdlib/$TDLIB_VERSION
JOBS=${JOBS:-$(nproc)}
cd "$WORK"

checkout() { # directory, address, what to fetch, expected commit
    [ -d "$1" ] || git init -q "$1"
    if [ "$(git -C "$1" rev-parse -q --verify HEAD || true)" != "$4" ]; then
        git -C "$1" fetch -q --depth 1 "$2" "$3"
        git -C "$1" checkout -q FETCH_HEAD
    fi
    [ "$(git -C "$1" rev-parse HEAD)" = "$4" ] || { echo "$1 is not the expected commit" >&2; exit 1; }
}
checkout td https://github.com/tdlib/td.git $TDLIB_COMMIT $TDLIB_COMMIT
checkout openssl https://github.com/openssl/openssl.git refs/tags/$OPENSSL_TAG $OPENSSL_COMMIT

if [ ! -d android-ndk-$NDK ]; then
    curl -fsSL -o ndk.zip https://dl.google.com/android/repository/android-ndk-$NDK-linux.zip
    echo "$NDK_SHA1  ndk.zip" | sha1sum -c -
    unzip -q ndk.zip
    rm ndk.zip
fi
export ANDROID_NDK_ROOT=$WORK/android-ndk-$NDK
export PATH=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH

for abi in $ABIS; do
    [ -f "ssl/$abi/lib/libssl.a" ] && continue
    case $abi in
        arm64-v8a) target=android-arm64 ;;
        armeabi-v7a) target=android-arm ;;
        x86_64) target=android-x86_64 ;;
    esac
    echo "== OpenSSL for $abi"
    mkdir -p "ssl-build-$abi"
    (cd "ssl-build-$abi" &&
        ../openssl/Configure $target no-shared no-tests no-apps no-docs -D__ANDROID_API__=$API -ffunction-sections -fdata-sections >/dev/null &&
        make -s -j"$JOBS" build_libs >/dev/null)
    mkdir -p "ssl/$abi/lib" "ssl/$abi/include"
    cp -r openssl/include/openssl "ssl/$abi/include/"
    cp -r "ssl-build-$abi/include/openssl" "ssl/$abi/include/"
    cp "ssl-build-$abi/libcrypto.a" "$WORK/ssl/$abi/lib/"
    cp "ssl-build-$abi/libssl.a" "$WORK/ssl/$abi/lib/"
done

echo "== Generated source"
cmake -G Ninja -S td/example/android -B generate -DTD_GENERATE_SOURCE_FILES=ON -DCMAKE_BUILD_TYPE=Release >/dev/null
cmake --build generate --parallel "$JOBS" >/dev/null
(cd td/example/android && cmake --build "$WORK/generate" --target tl_generate_java >/dev/null && php AddIntDef.php org/drinkless/tdlib/TdApi.java)

echo "== Java classes"
curl -fsSL -o annotation.jar https://maven.google.com/androidx/annotation/annotation/1.4.0/annotation-1.4.0.jar
rm -rf aar classes && mkdir -p aar classes
cp td/example/java/org/drinkless/tdlib/Client.java td/example/android/org/drinkless/tdlib/
javac --release 11 -nowarn -Xlint:none -cp annotation.jar -d classes td/example/android/org/drinkless/tdlib/*.java
jar --create --file aar/classes.jar --date 2020-01-01T00:00:00Z -C classes .
echo "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"org.drinkless.tdlib\"><uses-sdk android:minSdkVersion=\"$API\" /></manifest>" > aar/AndroidManifest.xml

for abi in $ABIS; do
    echo "== TDLib for $abi"
    cmake -G Ninja -S td/example/android -B "build-$abi" \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$abi" \
        -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=RelWithDebInfo \
        -DOPENSSL_ROOT_DIR="$WORK/ssl/$abi" >/dev/null
    cmake --build "build-$abi" --target tdjni --parallel "$JOBS"
    mkdir -p "aar/jni/$abi"
    llvm-strip --strip-debug --strip-unneeded "build-$abi/libtdjni.so" -o "aar/jni/$abi/libtdjni.so"
done

mkdir -p "$OUT"
rm -f "$OUT"/*
find aar -exec touch -d 2020-01-01T00:00:00Z {} +
(cd aar && find . -type f | sort | TZ=UTC zip -qX "$OUT/tdlib-$TDLIB_VERSION.aar" -@)
cat > "$OUT/tdlib-$TDLIB_VERSION.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>app.kuthuri</groupId>
  <artifactId>tdlib</artifactId>
  <version>$TDLIB_VERSION</version>
  <packaging>aar</packaging>
</project>
POM
sha256sum "$OUT/tdlib-$TDLIB_VERSION.aar"
