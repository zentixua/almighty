# Spike. Installs the GM host for this user, with its own Node.js. In a Minecraft server's folder also the Almighty jar.
#   irm <address>/install.ps1 | iex
& {
  $ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
  $v = '22.24.0'
  $from = if ($env:ALMIGHTY_FROM) { $env:ALMIGHTY_FROM } else { 'https://raw.githubusercontent.com/zentixua/almighty/claude/exciting-babbage-i3hffd/contributing/design/one-step-install/spike' }
  $root = if ($env:ALMIGHTY_ROOT) { $env:ALMIGHTY_ROOT } else { Join-Path $HOME '.almighty-gm-host\runtime' }
  # A 32-bit or x64 PowerShell on ARM names its own kind in the first variable.
  $arm = "$env:PROCESSOR_ARCHITECTURE $env:PROCESSOR_ARCHITEW6432" -match 'ARM64'
  $arch = if ($arm) { 'arm64' } else { 'x64' }
  $sum = if ($arm) { '05f458a6f16a9f035b1ee8e007416892b081fc3e3ce89f8f60feba99a8efae61' } else { '4263b6f719b291ceec663d4416100e745429f3981e76eb97d362409e635e3366' }
  New-Item -ItemType Directory -Force $root | Out-Null
  $node = Join-Path $root "node-$v"
  if (-not (Test-Path $node)) {
    Write-Host "Node.js $v for win-$arch"
    $tmp = Join-Path $root "part.$PID"; New-Item -ItemType Directory $tmp | Out-Null
    Invoke-WebRequest -UseBasicParsing "https://nodejs.org/dist/v$v/node-v$v-win-$arch.zip" -OutFile "$tmp\node.zip"
    if ((Get-FileHash "$tmp\node.zip" -Algorithm SHA256).Hash -ne $sum) { throw 'Node.js: wrong sha256' }
    # tar is part of Windows 10 and later, and many times faster than Expand-Archive.
    & "$env:SystemRoot\System32\tar.exe" -xf "$tmp\node.zip" -C $tmp
    if ($LASTEXITCODE) { throw 'tar failed' }
    Move-Item "$tmp\node-v$v-win-$arch" $node; Remove-Item -Recurse -Force $tmp
  }
  foreach ($f in 'install.mjs', 'launch.mjs') { Invoke-WebRequest -UseBasicParsing "$from/$f" -OutFile (Join-Path $root $f) }
  $env:NODE_USE_ENV_PROXY = '1'
  & "$node\node.exe" (Join-Path $root 'install.mjs')
}
