<#
  Puts Newzuku's signing key into the GitHub repository, where only the release workflow can use it.

  Run it once, on the computer that has newzuku.jks and signing.properties:
      powershell -ExecutionPolicy Bypass -File set-signing-key.ps1 [-Folder WHERE_THEY_ARE]

  It needs the GitHub command line (gh), signed in. The key is checked before anything is sent, and is
  never shown. GitHub never gives a secret back, so this is no backup: keep the two files as well.
#>
param(
    [string]$Folder,
    [string]$Repo = 'tnewman-afk/Newzuku',
    [string]$Certificate = '512a2f14a38fdf8c84090d46074fdf2e0680de97605031b8f9b05dafdcb9de89',
    [switch]$CheckOnly
)
$ErrorActionPreference = 'Stop'
# What goes to gh is sent as it is, without the mark Windows likes to put in front.
$OutputEncoding = New-Object System.Text.UTF8Encoding($false)

if (-not $Folder) {
    Write-Host 'Looking for signing.properties...'
    # This way round because these folders are nested too deep for Get-ChildItem.
    $found = foreach ($root in "$env:LOCALAPPDATA\Claude-Data", "$env:LOCALAPPDATA\ClaudeProfile", "$env:USERPROFILE\Documents", "$env:USERPROFILE\Desktop") {
        if (Test-Path $root) { cmd /c "dir /s /b /a-d `"$root\signing.properties`" 2>nul" }
    }
    $Folder = $found | Where-Object { $_ } | ForEach-Object { Split-Path $_ } |
        Where-Object { Test-Path "$_\newzuku.jks" } | Select-Object -First 1
    if (-not $Folder) { throw 'It was not found. Run this again with -Folder and the folder it is in.' }
}
Write-Host "Using $Folder"

$values = @{}
foreach ($line in [IO.File]::ReadAllLines("$Folder\signing.properties")) {
    if ($line -match '^\s*([A-Z_]+)\s*[=:]\s*(.*)$') { $values[$Matches[1]] = $Matches[2] -replace '\\(.)', '$1' }
}
foreach ($name in 'KEYSTORE_FILE', 'KEYSTORE_PASSWORD', 'KEYSTORE_ALIAS', 'KEYSTORE_ALIAS_PASSWORD') {
    if (-not $values[$name]) { throw "signing.properties has no $name." }
}
$file = $values.KEYSTORE_FILE
$key = "$Folder\manager\$file", "$Folder\$file", $file, "$Folder\$(Split-Path $file -Leaf)" |
    Where-Object { Test-Path -LiteralPath $_ -PathType Leaf -ErrorAction SilentlyContinue } | Select-Object -First 1
if (-not $key) { throw 'The key file signing.properties names is not there.' }

$keytool = @("$env:JAVA_HOME\bin\keytool.exe", (Get-Command keytool -ErrorAction SilentlyContinue).Source) +
    (Get-ChildItem 'C:\Program Files\Android\openjdk\*\bin\keytool.exe', 'C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe',
        'C:\Program Files\*\*\bin\keytool.exe' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }) |
    Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $keytool) { throw 'keytool was not found. It comes with Java and with Android Studio.' }
$env:NEWZUKU_PASSWORD = $values.KEYSTORE_PASSWORD
try {
    $details = & $keytool -list -v -keystore $key -storepass:env NEWZUKU_PASSWORD -alias $values.KEYSTORE_ALIAS
} finally { Remove-Item Env:NEWZUKU_PASSWORD }
$print = ($details | Select-String 'SHA256:\s*([0-9A-F:]{95})' | Select-Object -First 1).Matches.Groups[1].Value -replace ':', ''
if ($print -ne $Certificate) { throw 'This is not the key Newzuku is signed with. Nothing was sent.' }
Write-Host "It is Newzuku's key."
if ($CheckOnly) { return }

$secrets = [ordered]@{
    NEWZUKU_KEYSTORE          = [Convert]::ToBase64String([IO.File]::ReadAllBytes($key))
    NEWZUKU_KEYSTORE_PASSWORD = $values.KEYSTORE_PASSWORD
    NEWZUKU_KEY_ALIAS         = $values.KEYSTORE_ALIAS
    NEWZUKU_KEY_PASSWORD      = $values.KEYSTORE_ALIAS_PASSWORD
}
foreach ($name in $secrets.Keys) {
    $secrets[$name] | gh secret set $name --env release --repo $Repo
    if ($LASTEXITCODE -ne 0) { throw "GitHub did not take $name. Is gh signed in? Try: gh auth login" }
}
Write-Host ''
Write-Host 'Done. GitHub can sign releases now.'
Write-Host "Now copy newzuku.jks and signing.properties from $Folder somewhere safe, such as a password manager."
Write-Host 'GitHub never gives the key back, and without it nobody can update Newzuku.'
