#!/usr/bin/env bash
# 測試、編譯、簽章並檢查正式版；加上 --publish 才會推送 release 分支與 Tag，並建立 GitHub Release。
# 用法：scripts/release.sh [--publish <更新說明檔>]
set -euo pipefail

REPO="BryantChi/WearBridgePlus" # 必須與 update/ReleaseServer.kt 相同，手錶只到這裡找新版本
cd "$(dirname "$0")/.."
stop() { echo "✗ $1" >&2; exit 1; }

publish=false
notes=""
if [ "${1:-}" = "--publish" ]; then
  publish=true
  notes="${2:-}"
  [ -s "$notes" ] || stop "請附上更新說明檔：scripts/release.sh --publish <檔案>"
elif [ $# -gt 0 ]; then
  stop "用法：scripts/release.sh [--publish <更新說明檔>]"
fi

gradle=wearos-app/app/build.gradle.kts
code_of() { sed -nE 's/^ *versionCode = ([0-9]+).*/\1/p'; }
version="$(sed -nE 's/^ *versionName = "([^"]+)".*/\1/p' "$gradle")"
code="$(code_of < "$gradle")"
tag="v$version"

# 安裝檔一定要能對應到某個 commit，否則出問題時查不出是哪一份程式
[ -z "$(git status --porcelain --untracked-files=no)" ] || stop "有尚未 commit 的修改"
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null; then stop "Tag $tag 已經存在，請先提高版本號"; fi
last="$(git describe --tags --abbrev=0 --match 'v[0-9]*' 2>/dev/null || true)"
if [ -n "$last" ]; then
  # versionCode 沒有增加的話，系統會拒絕更新
  [ "$code" -gt "$(git show "$last:$gradle" | code_of)" ] || stop "versionCode $code 沒有比 $last 大"
fi
if $publish; then
  # 只認自己的倉庫，避免誤推到上游
  [[ "$(git remote get-url --push origin 2>/dev/null)" =~ github\.com[:/]"$REPO"(\.git)?$ ]] || stop "origin 不是 $REPO"
  # release 分支只放已經發布的版本，開發中的內容才不會誤送到手錶上
  [ "$(git branch --show-current)" = release ] || stop "只能從 release 分支發布，步驟見 docs/BUILD_GUIDE.md"
fi

sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
tools="$(find "$sdk/build-tools" -maxdepth 1 -mindepth 1 | sort -V | tail -1)"
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
out="$PWD/wearos-app/app/build/release/WearBridgePlus-$version.apk"

(
  cd wearos-app
  rm -f "$unsigned" # 編譯中途失敗時，才不會拿上一次的檔案來簽章
  ./gradlew testDebugUnitTest lintDebug detekt assembleRelease
  mkdir -p "$(dirname "$out")"
  "$tools/zipalign" -f -p 4 "$unsigned" "$out.aligned"
)
WB_PW="${WB_PW:-$(security find-generic-password -s wearbridge-release-key -a wearbridge -w)}"
export WB_PW # 用環境變數傳給 apksigner，密碼不會出現在程序清單
"$tools/apksigner" sign --v4-signing-enabled false --ks "${WB_KEYSTORE:-$HOME/keys/wearbridge.jks}" \
  --ks-key-alias wearbridge --ks-pass env:WB_PW --out "$out" "$out.aligned"
rm "$out.aligned"
"$tools/apksigner" verify "$out"
scripts/verify-apk.sh "$out" --release

if ! $publish; then
  echo "安裝檔：$out"
  echo "沒有上傳任何東西。要發布請加上 --publish <更新說明檔>"
  exit 0
fi
git tag -a "$tag" -m "$tag"
git push --atomic origin release "$tag" # 分支推不上去時，Tag 也不會推
gh release create "$tag" "$out" --repo "$REPO" --verify-tag --title "$tag" --notes-file "$notes"
