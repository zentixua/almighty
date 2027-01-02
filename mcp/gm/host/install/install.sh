#!/usr/bin/env bash
# Almighty, the AI game master, in one command. In your Minecraft server's folder:
#   curl -fsSL https://zentixua.github.io/almighty/install.sh | bash
# With answers for it: … | bash -s -- --pay key --key <API key>     (--help lists them)
# This fetches the release's archive (the game master's host with its own Node.js), checks it and hands over to the installer
# in it, which is the same on every system: https://github.com/zentixua/almighty/blob/main/mcp/gm/host/src/install.ts
# It deletes nothing: the installer takes away the folder it was unpacked into.
# Written by mcp/gm/host/archives.mjs for one release, whose version and checksums stand below.
set -euo pipefail

main() {
  local version='@VERSION@' system cpu sum file dir tmp=''
  case $(uname -s) in Linux) system=linux ;; Darwin) system=darwin ;; *) echo "Almighty's host runs on Linux, macOS and Windows, not on $(uname -s)." >&2; exit 1 ;; esac
  case $(uname -m) in x86_64 | amd64) cpu=x64 ;; aarch64 | arm64) cpu=arm64 ;; *) echo "Almighty's host needs a 64-bit Intel, AMD or ARM processor, not $(uname -m)." >&2; exit 1 ;; esac
  # A translated shell on an Apple processor says x86_64.
  if [ $system = darwin ] && [ "$(sysctl -n hw.optional.arm64 2> /dev/null)" = 1 ]; then cpu=arm64; fi
  # glibc's loader: /lib64 on most, /lib/<machine> on Debian's kind.
  local glibc=''
  for file in /lib*/ld-linux-* /lib/*/ld-linux-*; do [ -e "$file" ] && glibc=1; done
  if [ $system = linux ] && [ -z "$glibc" ]; then
    echo "Almighty's host needs a Linux with glibc (Debian, Ubuntu, Fedora and most others), not Alpine." >&2; exit 1
  fi
  case $system-$cpu in
    linux-x64) sum='@SUM linux-x64@' ;;
    linux-arm64) sum='@SUM linux-arm64@' ;;
    darwin-x64) sum='@SUM darwin-x64@' ;;
    darwin-arm64) sum='@SUM darwin-arm64@' ;;
  esac
  file=almighty-host-$version-$system-$cpu.tar.gz
  # Where programs may run: some servers let none start from /tmp.
  for dir in "${TMPDIR:-/tmp}" /var/tmp "${HOME:-/tmp}"; do
    tmp=$(mktemp -d "${dir%/}/almighty-install.XXXXXX" 2> /dev/null) || continue
    printf '#!/bin/sh\n' > "$tmp/try" && chmod +x "$tmp/try" && "$tmp/try" 2> /dev/null && break
    tmp=''
  done
  [ -n "$tmp" ] || { echo 'There is no folder to unpack into: nothing can be written or run in /tmp and in your home folder.' >&2; exit 1; }
  echo "Downloading Almighty $version"
  curl -fL --progress-bar --retry 3 "${ALMIGHTY_DOWNLOADS:-https://github.com/zentixua/almighty/releases/download}/v$version/$file" -o "$tmp/$file"
  if command -v sha256sum > /dev/null; then echo "$sum  $tmp/$file" | sha256sum -c - > /dev/null; else echo "$sum  $tmp/$file" | shasum -a 256 -c - > /dev/null; fi ||
    { echo "$file did not arrive whole. Run the command again." >&2; exit 1; }
  tar -xzf "$tmp/$file" -C "$tmp"
  # Under `curl | bash` the script itself is on stdin: questions go to the terminal, where there is one.
  local in=/dev/null
  if (: < /dev/tty) 2> /dev/null; then in=/dev/tty; fi
  # A proxy set for this shell holds for the installer as well.
  NODE_USE_ENV_PROXY=1 exec "$tmp/almighty-host/host-$version/node/bin/node" "$tmp/almighty-host/host-$version/app/dist/src/install.js" "$@" < $in
}

main "$@"
