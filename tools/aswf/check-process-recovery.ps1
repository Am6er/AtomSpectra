# Run on a disposable emulator with both debug APKs installed, outside the connected test run.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string]$AvdName
)
$ErrorActionPreference = 'Stop'
$package = 'org.fe57.atomspectra'
$runner = "$package.test/androidx.test.runner.AndroidJUnitRunner"
$method = "$package.SpectrogramHistoryTest#processRecovery"
function Assert-RecoveryEmulator {
    $name = @(adb -s $Serial emu avd name)
    if ($LASTEXITCODE -ne 0 -or !$name -or $name[0].Trim() -cne $AvdName) { throw 'Unexpected emulator' }
    if (!(adb -s $Serial shell dumpsys user | Select-String RUNNING_UNLOCKED)) { throw 'Unlock emulator first' }
}
function Test-RecoveryMarker {
    adb -s $Serial shell run-as $package test -f files/aswf-crash-ready
    return $LASTEXITCODE -eq 0
}
Assert-RecoveryEmulator
if (Test-RecoveryMarker) { throw 'A previous crash marker exists. Use a fresh test profile.' }
$log = [IO.Path]::GetTempFileName()
$prepare = Start-Process -FilePath (Get-Command adb -CommandType Application).Source -WindowStyle Hidden -PassThru `
    -ArgumentList '-s',$Serial,'shell','am','instrument','-w','-e','class',$method,'-e','aswfCrash','prepare',$runner `
    -RedirectStandardOutput $log
$timer = [Diagnostics.Stopwatch]::StartNew()
while (!(Test-RecoveryMarker)) {
    if ($prepare.HasExited -or $timer.Elapsed.TotalSeconds -gt 60) { throw "No live writer marker. See $log" }
    Start-Sleep -Milliseconds 250
}
Assert-RecoveryEmulator
if ($prepare.HasExited) { throw "The writer exited before interruption. See $log" }
adb -s $Serial shell am force-stop $package
if ($LASTEXITCODE -ne 0 -or !$prepare.WaitForExit(15000)) { throw "Could not stop the test process. See $log" }
$result = adb -s $Serial shell am instrument -w -e class $method -e aswfCrash verify $runner
$result
if ($LASTEXITCODE -ne 0 -or !($result -match '^OK \(1 test\)')) { throw "Recovery verification failed. See $log" }
if (Test-RecoveryMarker) { throw 'Verification did not consume the crash marker' }
Remove-Item -LiteralPath $log
