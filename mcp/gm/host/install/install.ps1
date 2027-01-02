# Almighty, the AI game master, in one command, for PowerShell and the command prompt alike. In your Minecraft server's folder:
#   powershell -ExecutionPolicy ByPass -c "irm https://zentixua.github.io/almighty/install.ps1 | iex"
# With answers for it (--help lists them):
#   powershell -ExecutionPolicy ByPass -c "& ([scriptblock]::Create((irm https://zentixua.github.io/almighty/install.ps1))) --pay key --key <API key>"
# This fetches the release's archive (the game master's host with its own Node.js), checks it and hands over to the installer
# in it, which is the same on every system: https://github.com/zentixua/almighty/blob/main/mcp/gm/host/src/install.ts
# Written by mcp/gm/host/archives.mjs for one release, whose version and checksum stand below.
& {
  $ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
  $version = '@VERSION@'; $sum = '@SUM win32-x64@'
  $tar = "$env:SystemRoot\System32\tar.exe"
  if (-not [Environment]::Is64BitOperatingSystem -or -not (Test-Path $tar)) { throw "Almighty's host needs a 64-bit Windows 10 (1803) or newer." }
  [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
  $from = if ($env:ALMIGHTY_DOWNLOADS) { $env:ALMIGHTY_DOWNLOADS } else { 'https://github.com/zentixua/almighty/releases/download' }
  $file = "almighty-host-$version-win32-x64.tar.gz"
  # Under the user's own folder with the least letters in its path: Windows' tar stops at 260.
  $tmp = Join-Path ([IO.Path]::GetTempPath()) "almighty-install.$([Guid]::NewGuid().ToString('N').Substring(0, 6))"
  New-Item -ItemType Directory $tmp | Out-Null
  Write-Host "Downloading Almighty $version"
  Invoke-WebRequest -UseBasicParsing "$from/v$version/$file" -OutFile "$tmp\$file"
  # Not Get-FileHash: started from PowerShell 7, this one does not find it.
  $stream = [IO.File]::OpenRead("$tmp\$file")
  try { $hash = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($stream)) -replace '-' } finally { $stream.Dispose() }
  if ($hash -ne $sum) { throw "$file did not arrive whole. Run the command again." }
  & $tar -xzf "$tmp\$file" -C $tmp
  if ($LASTEXITCODE) { throw 'The archive could not be unpacked.' }
  # A proxy set for this shell holds for the installer as well.
  $env:NODE_USE_ENV_PROXY = '1'
  & "$tmp\almighty-host\host-$version\node\node.exe" "$tmp\almighty-host\host-$version\app\dist\src\install.js" @args
} @args
