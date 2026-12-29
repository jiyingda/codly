#!/bin/bash
# 解包验证，不调用系统安装器，不接触真实用户配置。
set -euo pipefail
cd "$(dirname "$0")/../.."
pkg="${1:-target/Codly-macOS-$(uname -m).pkg}"
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
pkgutil --expand-full "$pkg" "$temp/expanded"
root="$temp/expanded/Payload"
scripts="$temp/expanded/Scripts"
app="$root/Applications/Codly.app"
launcher="$app/Contents/app/bin/codly"
system="$root/usr/local/bin/codly"
[[ "$(readlink "$system")" == /Applications/Codly.app/Contents/app/bin/codly ]]
[[ -x "$launcher" && -x "$app/Contents/runtime/Contents/Home/bin/java" ]]
[[ ! -e "$root/Users" && ! -e "$root/var" ]]
codesign --verify --deep --strict "$app"
version=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$app/Contents/Info.plist")
[[ "$(JAVA_HOME=/missing CODLY_JAVA_HOME=/missing "$launcher" --version)" == "codly $version" ]]
"$scripts/preinstall" "$pkg" / "$root"
unlink "$system"
"$scripts/preinstall" "$pkg" / "$root"
echo other > "$system"
if "$scripts/preinstall" "$pkg" / "$root" 2>/dev/null; then exit 1; fi
[[ "$(cat "$system")" == other ]]
link="$temp/user home/.codly/codly"
"$scripts/link-cli" "$launcher" "$link" --upgrade-only
[[ ! -e "$link" ]]
mkdir -p "$(dirname "$link")"
cp web/codly-launcher.sh "$link"
echo unchanged > "$(dirname "$link")/settings.json"
"$scripts/link-cli" "$launcher" "$link" --upgrade-only
"$scripts/link-cli" "$launcher" "$link" --upgrade-only
[[ "$(readlink "$link")" == "$launcher" ]]
[[ "$(cat "$(dirname "$link")/settings.json")" == unchanged ]]
[[ "$("$link" --version)" == "codly $version" ]]
if "$link" --invalid-option > /dev/null 2>&1; then exit 1; else [[ $? == 2 ]]; fi
unlink "$link"
echo custom > "$link"
if "$scripts/link-cli" "$launcher" "$link" --upgrade-only 2>/dev/null; then exit 1; fi
[[ "$(cat "$link")" == custom ]]
echo "已验证 App 签名、Java、CLI 版本与退出码、重复安装、旧命令迁移和同名文件保护。"
