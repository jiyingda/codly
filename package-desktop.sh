#!/bin/bash
# macOS 本地发行包。只复制已打包的 JAR 和运行时，不包含个人配置。
set -euo pipefail
cd "$(dirname "$0")"
[[ "$(uname -s)" == Darwin ]] || { echo "请在 macOS 上构建" >&2; exit 1; }
skip_build=0
local_install=0
backup=1
for arg in "$@"; do
  case "$arg" in
    --skip-build) skip_build=1 ;;
    --install-local) local_install=1 ;;
    --no-backup) backup=0 ;;
    *) echo "未知选项 $arg" >&2; exit 2 ;;
  esac
done
if [[ "$skip_build" == 0 ]]; then mvn package; fi
jar=target/codly-1.0-SNAPSHOT.jar
[[ -f "$jar" ]] || { echo "找不到 $jar" >&2; exit 1; }
version=$(java -jar "$jar" --version)
version=${version#codly }
[[ "$version" =~ ^[0-9]+(\.[0-9]+){1,2}$ ]] || { echo "无法读取 Codly 版本号" >&2; exit 1; }
stage=$(mktemp -d "$PWD/target/desktop.XXXXXX")
trap 'rm -rf "$stage"' EXIT
root="$stage/root"
mkdir -p "$stage/input/bin" "$root/Applications"
install -m 755 packaging/macos/codly "$stage/input/bin/codly"
install -m 644 web/codly-launcher.sh "$stage/input/bin/legacy-launcher"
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
  # jpackage 默认的 --strip-native-commands 会移除 CLI 需要的 bin/java。
  options+=(--add-modules java.se,jdk.crypto.ec,jdk.unsupported,jdk.localedata
            --jlink-options "--strip-debug --no-man-pages --no-header-files")
fi
jpackage --type app-image --name Codly --app-version "$version" \
  --icon "$stage/Codly.icns" \
  --mac-package-identifier com.jiyingda.codly --dest "$root/Applications" \
  --input "$stage/input" --main-jar codly.jar --main-class com.jiyingda.codly.desktop.DesktopMain \
  --java-options '-Dfile.encoding=UTF-8' --java-options '-Dcodly.desktop.bundle=true' "${options[@]}"
app="$root/Applications/Codly.app"
"$app/Contents/app/bin/codly" --version
codesign --verify --deep --strict "$app"

if [[ "$local_install" == 1 ]]; then
  packaging/macos/install-local "$app" "$backup"
  exit 0
fi

mkdir -p "$root/usr/local/bin" "$stage/scripts" "$stage/dist"
ln -s /Applications/Codly.app/Contents/app/bin/codly "$root/usr/local/bin/codly"
install -m 755 packaging/macos/{preinstall,postinstall,link-cli} "$stage/scripts/"
name="Codly-macOS-$(uname -m)"
pkgbuild --root "$root" --identifier com.jiyingda.codly.pkg --version "$version" \
  --install-location / --component-plist packaging/macos/components.plist \
  --scripts "$stage/scripts" "$stage/dist/$name.pkg"
hdiutil create -quiet -volname Codly -srcfolder "$stage/dist" -format UDZO "$stage/Codly.dmg"
hdiutil verify -quiet "$stage/Codly.dmg"
mv "$stage/dist/$name.pkg" "target/$name.pkg"
mv "$stage/Codly.dmg" "target/$name.dmg"
echo "已生成 target/$name.pkg 和 target/$name.dmg（同一安装包）"
