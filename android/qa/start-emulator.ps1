param(
    [Parameter(Mandatory=$true)][string]$Image,
    [string]$HomePath = (Join-Path ([IO.Path]::GetTempPath()) 'TokenMeter-QA-14')
)
$ErrorActionPreference = 'Stop'
$env:ANDROID_HOME = "$env:USERPROFILE\AppData\Local\Android\Sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$emulator = "$env:ANDROID_HOME\emulator\emulator.exe"
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
if (!(Test-Path -LiteralPath (Join-Path $Image 'system.img'))) {throw 'Missing local system image'}
if (Test-Path -LiteralPath $HomePath) {
    if (!(Test-Path -LiteralPath "$HomePath\TokenMeter-QA.owner")) {throw 'Directory belongs to another task'}
    if (Test-Path -LiteralPath "$HomePath\emulator.pid") {
        $old = [int](Get-Content -LiteralPath "$HomePath\emulator.pid" -Raw)
        if (Get-Process -Id $old -ErrorAction SilentlyContinue) {throw 'An instance may be running'}
    }
}
$env:ANDROID_EMULATOR_HOME = "$HomePath\emulator"
$env:ANDROID_AVD_HOME = "$HomePath\emulator\avd"
$env:ANDROID_ADB_SERVER_PORT = '5047'
$env:ADB_SERVER_SOCKET = 'tcp:localhost:5047'
$avd = "$env:ANDROID_AVD_HOME\TokenMeter14.avd"
New-Item -ItemType Directory -Path $avd -Force | Out-Null
Set-Content -LiteralPath "$HomePath\TokenMeter-QA.owner" -Value "TokenMeter isolated API 34 test instance" -Encoding ascii
@"
avd.ini.encoding=UTF-8
path=$avd
target=android-34
"@ | Set-Content -LiteralPath "$env:ANDROID_AVD_HOME\TokenMeter14.ini" -Encoding ascii
@"
AvdId=TokenMeter14
PlayStore.enabled=false
abi.type=x86_64
avd.ini.displayname=TokenMeter14
avd.ini.encoding=UTF-8
disk.dataPartition.size=4G
fastboot.forceColdBoot=yes
hw.accelerometer=yes
hw.audioInput=no
hw.camera.back=none
hw.camera.front=none
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.dPad=no
hw.gps=no
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader
hw.keyboard=no
hw.lcd.density=320
hw.lcd.height=1600
hw.lcd.width=720
hw.ramSize=3072
hw.sdCard=no
hw.sensors.orientation=yes
hw.mainKeys=no
image.sysdir.1=$Image\
runtime.network.latency=none
runtime.network.speed=full
showDeviceFrame=no
tag.display=Google APIs
tag.id=google_apis
target=android-34
vm.heapSize=384
"@ | Set-Content -LiteralPath "$avd\config.ini" -Encoding ascii
& $adb -P 5047 start-server
if ($LASTEXITCODE -ne 0) {throw 'Cannot start isolated ADB server'}
$emuArgs = @('-avd','TokenMeter14','-port','5564','-gpu','swiftshader','-no-window','-no-snapshot','-no-audio','-no-boot-anim','-no-metrics','-camera-back','none','-camera-front','none')
$process = Start-Process -WindowStyle Hidden -FilePath $emulator -ArgumentList $emuArgs -PassThru -RedirectStandardOutput "$HomePath\boot.log" -RedirectStandardError "$HomePath\boot-error.log"
$process.Id | Set-Content -LiteralPath "$HomePath\emulator.pid" -Encoding ascii
Start-Sleep -Seconds 3
$process.Refresh()
if ($process.HasExited) {
    Get-Content -LiteralPath "$HomePath\boot-error.log","$HomePath\boot.log" -Tail 12
    throw 'Emulator exited'
}
"TokenMeter14 emulator started with PID $($process.Id)"
& $adb -P 5047 -s emulator-5564 get-state
