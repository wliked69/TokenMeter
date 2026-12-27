param([string]$Output = (Join-Path $PSScriptRoot 'app\build\outputs\apk\release\TokenMeter-Android.apk'))
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$sdk = Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk\build-tools\35.0.0'
$private = Join-Path $env:USERPROFILE 'AppData\Local\TokenMeter\Signing'
$key = Join-Path $private 'meter-release.p12'
$pass = Join-Path $private 'meter-release.dpapi'
$unsigned = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
if (!(Test-Path -LiteralPath $unsigned)) { throw 'Run :app:assembleRelease first.' }
if ((Test-Path -LiteralPath $key) -ne (Test-Path -LiteralPath $pass)) {throw 'Incomplete local signing identity, recover the missing file before signing.'}
New-Item -ItemType Directory -Path $private -Force | Out-Null
Add-Type -AssemblyName System.Security.Cryptography.ProtectedData
try {
    if (!(Test-Path -LiteralPath $key)) {
        $random = [System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
        $blob = [System.Security.Cryptography.ProtectedData]::Protect($random,$null,[System.Security.Cryptography.DataProtectionScope]::CurrentUser)
        [IO.File]::WriteAllBytes($pass, $blob)
        $env:TOKENMETER_SIGNING_PW = [Convert]::ToBase64String($random)
        & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $key -storetype PKCS12 -storepass:env TOKENMETER_SIGNING_PW -alias tokenmeter -dname 'CN=TokenMeter Android' -keyalg RSA -keysize 3072 -validity 12000 -noprompt
        if ($LASTEXITCODE -ne 0) {throw 'Could not create signing identity.'}
    } else {
        $random = [System.Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($pass),$null,[System.Security.Cryptography.DataProtectionScope]::CurrentUser)
        $env:TOKENMETER_SIGNING_PW = [Convert]::ToBase64String($random)
    }
    & "$sdk\apksigner.bat" sign --ks $key --ks-key-alias tokenmeter --ks-pass env:TOKENMETER_SIGNING_PW --v4-signing-enabled false --out $Output $unsigned
    if ($LASTEXITCODE -ne 0) {throw 'Signing failed.'}
} finally {
    $env:TOKENMETER_SIGNING_PW = $null
    if ($random) { [array]::Clear($random,0,$random.Length) }
}
& "$sdk\apksigner.bat" verify --verbose --print-certs $Output
if ($LASTEXITCODE -ne 0) {throw 'Invalid APK signature.'}
& "$sdk\zipalign.exe" -c -P 16 4 $Output
if ($LASTEXITCODE -ne 0) {throw 'APK alignment failed.'}
Get-Item -LiteralPath $Output | Select-Object FullName,Length,LastWriteTime
