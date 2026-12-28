#!/usr/bin/env bash
# 檢查 APK 的權限、對外元件與備份設定，並印出 SHA-256。
# 用法：scripts/verify-apk.sh <apk> [--release]
set -euo pipefail

apk="${1:?用法：verify-apk.sh <apk> [--release]}"
mode="${2:-}"
here="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
aapt2="$(find "$sdk/build-tools" -maxdepth 2 -name aapt2 | sort -V | tail -1)"
[ -x "$aapt2" ] || { echo "找不到 aapt2（ANDROID_HOME=$sdk）" >&2; exit 2; }

fail=0
problem() { echo "✗ $1"; fail=1; }

echo "APK：$apk"
if command -v sha256sum >/dev/null; then sha256sum "$apk"; else shasum -a 256 "$apk"; fi

actual="$("$aapt2" dump badging "$apk" | sed -nE "s/^uses-permission[^:]*: name='([^']+)'.*/\1/p" | sort -u)"
allowed="$(grep -vE '^\s*(#|$)' "$here/allowed-permissions.txt" | sort -u)"
extra="$(comm -23 <(echo "$actual") <(echo "$allowed"))"
[ -z "$extra" ] || problem "未列入允許清單的權限：
$extra"
if grep -qx 'android.permission.INTERNET' <<<"$actual"; then problem "宣告了 INTERNET 權限"; fi

manifest="$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
grep -qE 'allowBackup\(0x[0-9a-f]+\)=false' <<<"$manifest" || problem "allowBackup 不是 false"
if [ "$mode" = "--release" ]; then
  if grep -qE 'debuggable\(0x[0-9a-f]+\)=true' <<<"$manifest"; then problem "正式版是 debuggable"; fi
  # 用 -c 而不是 -q：-q 會提早結束，讓 unzip 收到 SIGPIPE，在 pipefail 下反而被當成「沒找到」
  leaks="$(unzip -p "$apk" 'classes*.dex' | LC_ALL=C grep -acE 'Dropping response for uid|Skipping pre-existing' || true)"
  if [ "$leaks" -gt 0 ]; then
    problem "正式版仍含除錯訊息（R8 應移除 Log.v/d/i/w）"
  fi
fi

if [ "$fail" -eq 0 ]; then echo "✓ 通過"; else exit 1; fi
