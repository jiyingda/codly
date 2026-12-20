#!/bin/bash
# macOS 本地发行包。只复制已打包的 JAR 和运行时，不包含个人配置。
set -euo pipefail
cd "$(dirname "$0")"
[[ "$(uname -s)" == Darwin ]] || { echo "请在 macOS 上构建" >&2; exit 1; }
if [[ "${1:-}" != --skip-build ]]; then mvn package; fi
jar=target/codly-1.0-SNAPSHOT.jar
[[ -f "$jar" ]] || { echo "找不到 $jar" >&2; exit 1; }
stage=$(mktemp -d "$PWD/target/desktop.XXXXXX")
trap 'rm -rf "$stage"' EXIT
mkdir -p "$stage/input" "$stage/dist"
cp "$jar" "$stage/input/codly.jar"
iconset="$stage/Codly.iconset"
mkdir "$iconset"
unzip -p "$jar" com/jiyingda/codly/desktop/Codly.png > "$stage/Codly.png"
for size in 16 32 128 256 512; do
  sips -Z "$size" "$stage/Codly.png" --out "$iconset/icon_${size}x${size}.png" >/dev/null
  sips -Z "$((size * 2))" "$stage/Codly.png" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$stage/Codly.icns"
runtime=${CODLY_RUNTIME:-"$HOME/.codly/runtime"}
options=()
if [[ -x "$runtime/bin/java" ]]; then
  options+=(--runtime-image "$runtime")
elif [[ -n "${CODLY_RUNTIME:-}" ]]; then
  echo "CODLY_RUNTIME 需要指向包含 bin/java 的运行时" >&2
  exit 1
else
  options+=(--add-modules java.se,jdk.crypto.ec,jdk.unsupported,jdk.localedata)
fi
jpackage --type app-image --name Codly --app-version 1.1.0 \
  --icon "$stage/Codly.icns" \
  --mac-package-identifier com.jiyingda.codly --dest "$stage/dist" \
  --input "$stage/input" --main-jar codly.jar --main-class com.jiyingda.codly.desktop.DesktopMain \
  --java-options '-Dfile.encoding=UTF-8' --java-options '-Dcodly.desktop.bundle=true' "${options[@]}"
ln -s /Applications "$stage/dist/Applications"
out="target/Codly-macOS-$(uname -m).dmg"
hdiutil create -quiet -volname Codly -srcfolder "$stage/dist" -format UDZO "$stage/Codly.dmg"
hdiutil verify -quiet "$stage/Codly.dmg"
mv "$stage/Codly.dmg" "$out"
echo "已生成 $out"
