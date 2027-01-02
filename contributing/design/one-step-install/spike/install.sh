#!/usr/bin/env bash
# Spike. Installs the GM host for this user, with its own Node.js. In a Minecraft server's folder also the Almighty jar.
#   curl -fsSL <address>/install.sh | bash
# Everything after Node.js is install.mjs, one code for every system.
set -euo pipefail
main() {
  local v=22.24.0 from=${ALMIGHTY_FROM:-https://raw.githubusercontent.com/zentixua/almighty/claude/exciting-babbage-i3hffd/contributing/design/one-step-install/spike}
  local root=${ALMIGHTY_ROOT:-$HOME/.almighty-gm-host/runtime} os arch sum tmp
  case $(uname -s) in Linux) os=linux ;; Darwin) os=darwin ;; *) echo "Not for $(uname -s)"; exit 1 ;; esac
  case $(uname -m) in x86_64|amd64) arch=x64 ;; aarch64|arm64) arch=arm64 ;; *) echo "No Node.js for $(uname -m)"; exit 1 ;; esac
  # A translated shell on an Apple processor says x86_64.
  if [ $os = darwin ] && [ "$(sysctl -n hw.optional.arm64 2>/dev/null)" = 1 ]; then arch=arm64; fi
  if [ $os = linux ] && [ -e /lib/ld-musl-x86_64.so.1 ] && [ ! -e /lib64/ld-linux-x86-64.so.2 ]; then arch=x64-musl; fi
  case $os-$arch in
    linux-x64) sum=041b90ba23e6cdf953295aa9eb437e4eba1e161eb492d52b63c1860ae428a463 ;;
    linux-arm64) sum=c43161714546e5d65752727747aa2cec49248b03429bc26d406a8c1b097cee85 ;;
    linux-x64-musl) sum=31ee29a063c5363254ac0f40ba9f11dd38eb3663e0b1be0a5415624a50beea84 ;;
    darwin-arm64) sum=3c50870c74752340f1413be9b5005f1b1d71dbbe8e1a890a9425568614a75b5b ;;
    darwin-x64) sum=c31d8e8e0312aa534472f9bbc08745cc00df11ec32038a29a52c34a486478741 ;;
  esac
  mkdir -p "$root"
  if [ ! -d "$root/node-$v" ]; then
    echo "Node.js $v for $os-$arch"
    tmp=$(mktemp -d "$root/part.XXXXXX")
    curl -fsSL "https://nodejs.org/dist/v$v/node-v$v-$os-$arch.tar.gz" -o "$tmp/node.tgz"
    if command -v sha256sum > /dev/null; then echo "$sum  $tmp/node.tgz" | sha256sum -c - > /dev/null
    else echo "$sum  $tmp/node.tgz" | shasum -a 256 -c - > /dev/null; fi
    mkdir "$tmp/node"
    tar -xzf "$tmp/node.tgz" -C "$tmp/node" --strip-components 1
    rm -rf "$tmp/node/include" "$tmp/node/share" "$tmp/node/CHANGELOG.md"
    mv "$tmp/node" "$root/node-$v"; rm -rf "$tmp"
  fi
  for f in install.mjs launch.mjs; do curl -fsSL "$from/$f" -o "$root/$f"; done
  NODE_USE_ENV_PROXY=1 "$root/node-$v/bin/node" "$root/install.mjs" "$@" < /dev/null
}
main "$@"
