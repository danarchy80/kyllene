#!/usr/bin/env bash
set -euo pipefail
here=$(cd -- "$(dirname -- "$0")" && pwd)
root=$(cd -- "$here/../.." && pwd)
work="$root/build/shared-browser-work"
out="$root/build/shared-browser-resources"
pin=fc493e65acef65b7c77adb684c59179763bb36c1
mkdir -p "$work"
if [[ ! -d "$work/conduit/.git" ]]; then
  git -C "$work" init --quiet conduit
  git -C "$work/conduit" remote add origin https://github.com/kaishi00/hermes-conduit-desktop.git
  git -C "$work/conduit" fetch --depth=1 origin "$pin"
fi
git -C "$work/conduit" checkout --detach "$pin"
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) platform=windows ;; Linux*) platform=linux ;; *) exit 2 ;; esac
dist="$out/$platform/shared-browser"
app="$dist/resources/app"
mkdir -p "$app"
cp "$here/main.ts" "$work/main.ts"
(
  cd "$work/conduit"
  pnpm install --frozen-lockfile
  node node_modules/electron/install.js
  runtime=$(pnpm exec node -p 'require("electron")')
  if [[ "$platform" == windows ]]; then runtime=$(cygpath -u "$runtime" | tr -d '\r'); fi
  cp -R "$(dirname "$runtime")/." "$dist/"
  pnpm dlx esbuild@0.27.3 "$work/main.ts" --bundle --platform=node --format=cjs --external:electron --outfile="$app/main.cjs"
)
cp "$here/"{preload.cjs,chrome.html,chrome.js} "$app/"
cp "$work/conduit/LICENSE" "$app/LICENSE-Conduit.txt"
cp "$work/conduit/src/vendor/hermes-preview-act/LICENSE" "$app/LICENSE-hermes-preview-act.txt"
printf '%s\n' '{"name":"kyllene-shared-browser","version":"0.1.0","main":"main.cjs"}' > "$app/package.json"
