param([switch]$Test)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$framework = "$env:windir\Microsoft.NET\Framework64\v4.0.30319"
$csc = Join-Path $framework csc.exe
function Invoke-MeterCompile {
    & $csc /nologo /codepage:65001 /optimize+ /platform:anycpu /utf8output @args
    if ($LASTEXITCODE -ne 0) {throw "Compile failed ($LASTEXITCODE)"}
}
New-Item -ItemType Directory -Path 'build' -Force | Out-Null
$flags = @('/r:System.Xaml.dll', "/lib:$framework\WPF", '/r:PresentationCore.dll', '/r:PresentationFramework.dll', '/r:WindowsBase.dll', '/r:System.Web.Extensions.dll', '/resource:src\Window.xaml,Window.xaml', '/win32manifest:src\TokenMeter.manifest', 'src\*.cs')
Invoke-MeterCompile /target:exe /out:build\MakeIcon.exe /r:System.Drawing.dll tests\MakeIcon.cs
& .\build\MakeIcon.exe
if ($LASTEXITCODE -ne 0) {throw 'Icon failed'}
Invoke-MeterCompile /target:winexe /win32icon:build\TokenMeter.ico /out:TokenMeter.exe @flags
if ($Test) {
    Invoke-MeterCompile /target:exe /out:build\Check.exe /main:TokenMeter.Check tests\Check.cs tests\CoreChecks.cs tests\LocalServer.cs @flags
    & .\build\Check.exe
    if ($LASTEXITCODE -ne 0) {throw 'Test failed'}
}
