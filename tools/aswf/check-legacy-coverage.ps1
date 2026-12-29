#requires -Version 7.4
# Run after the complete coverage suite, without rebuilding either APK.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string]$AvdName
)
$ErrorActionPreference = 'Stop'
$package = 'org.fe57.atomspectra'
$name = @(adb -s $Serial emu avd name)
if ($LASTEXITCODE -ne 0 -or !$name -or $name[0].Trim() -cne $AvdName) { throw 'Unexpected emulator' }
if ((adb -s $Serial shell getprop ro.build.version.sdk).Trim() -ne '26') { throw 'Expected Android API 26' }
if ((adb -s $Serial shell getprop sys.boot_completed).Trim() -ne '1') { throw 'Wait for boot to finish' }

$tests = @(
    'SpectrogramDeviceTest#replacedRecordingCannotMixCachedBlocksAndNewEdges'
    'SpectrogramStorageTest#sameSizeReplacementDuringSafVerificationCannotBeDeletedByOldReceipt'
    'SpectrogramStorageTest#privateWriteDuringSafVerificationPreservesBothVersionsForRetry'
    'SpectrogramStorageTest#readerArrivingDuringSafVerificationDefersCleanupUntilItsLeaseCloses'
    'SpectrogramStorageTest#replacedReceiptDuringSafRestoreRejectsStaleBytesAndLoadsCurrentCopy'
)
$targets = ($tests | ForEach-Object { "$package.$_" }) -join ','

function Assert-SpectrogramMatrix {
    $passed = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($path in 'app/build/test-results/testDebugUnitTest', 'app/build/outputs/androidTest-results/connected/debug') {
        $files = @(Get-ChildItem $path -Filter 'TEST-*.xml' -Recurse)
        if (!$files) { throw "No test results in $path" }
        foreach ($file in $files) {
            $suite = [xml](Get-Content -LiteralPath $file.FullName -Raw)
            foreach ($case in $suite.SelectNodes('/testsuite/testcase')) {
                $id = ($case.classname -creplace '^org\.fe57\.atomspectra\.', '') + '.' + $case.name
                if ($case.SelectSingleNode('error|failure|skipped')) { throw "Unsuccessful test: $id" }
                [void]$passed.Add($id)
            }
        }
    }
    foreach ($path in 'docs/spectrogram-tests.md', 'docs/spectrogram-e2e.md') {
        $rows = @(Get-Content $path | Where-Object { $_ -cmatch '^\| (?:[0-9a-f]{7}|P[012])' })
        if (!$rows) { throw "Missing scenario matrix: $path" }
        foreach ($row in $rows) {
            foreach ($id in $row.Split('|')[3].Trim().Split(',').Trim()) {
                if (!$passed.Contains($id)) { throw "Missing test: $id" }
            }
        }
    }
}

function Get-SpectrogramClassTotals([xml]$Xml) {
    foreach ($class in $Xml.SelectNodes('/report/package/class')) {
        $totals = foreach ($kind in 'CLASS', 'LINE', 'BRANCH') {
            $counter = $class.SelectSingleNode("counter[@type='$kind']")
            [int]$counter.covered + [int]$counter.missed
        }
        "$($class.name) $($totals -join ' ')"
    }
}

Push-Location (Join-Path $PSScriptRoot '../..')
try {
    Assert-SpectrogramMatrix
    $apks = @('app/build/outputs/apk/debug/app-debug.apk',
              'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
    $ec = @(Get-ChildItem app/build/outputs/code_coverage/debugAndroidTest/connected -Recurse -Filter '*.ec')
    $jvm = @(Get-ChildItem app/build/outputs/unit_test_code_coverage/debugUnitTest -Filter '*.exec')
    $report = Get-Item app/build/reports/jacoco/spectrogramCoverage/spectrogramCoverage.xml
    if ($ec.Count -ne 1 -or $jvm.Count -ne 1 -or $report.LastWriteTimeUtc -lt $ec[0].LastWriteTimeUtc -or
            $report.LastWriteTimeUtc -lt $jvm[0].LastWriteTimeUtc) { throw 'Run the full coverage suite first' }
    $inputs = $apks + @($ec[0].FullName, $jvm[0].FullName, $report.FullName)
    $before = (Get-FileHash -LiteralPath $inputs).Hash
    foreach ($apk in $apks) {
        if ((Get-Item $apk).LastWriteTimeUtc -gt $ec[0].LastWriteTimeUtc) { throw "APK rebuilt after suite: $apk" }
        adb -s $Serial install -r -t $apk
        if ($LASTEXITCODE) { throw "Installation failed: $apk" }
    }

    $dir = New-Item -ItemType Directory -Force -Path 'app/build/reports/jacoco/legacy-input'
    $id = [Guid]::NewGuid().ToString('N')
    $remote = "/data/data/$package/files/$id.ec"
    $log = Join-Path $dir.FullName 'instrumentation.txt'
    $data = Join-Path $dir.FullName 'api26.ec'
    adb -s $Serial shell am instrument -w -e class $targets -e coverage true -e coverageFile $remote `
        "$package.test/androidx.test.runner.AndroidJUnitRunner" > $log
    $status = $LASTEXITCODE
    Get-Content $log
    if ($status -or !(Select-String -Quiet -SimpleMatch "OK ($($tests.Count) tests)" $log)) {
        throw 'Incomplete API 26 test run'
    }
    # PowerShell 7.4+ preserves native stdout bytes on redirection.
    adb -s $Serial exec-out run-as $package cat $remote > $data
    if ($LASTEXITCODE -or (Get-Item $data).Length -lt 100) { throw 'Missing API 26 coverage data' }
    if (Compare-Object $before (Get-FileHash -LiteralPath $inputs).Hash) { throw 'Coverage inputs changed' }
    Get-FileHash -LiteralPath ($inputs + $data) | Format-Table Hash, Path -AutoSize
    $buildLog = Join-Path $dir.FullName 'merge.log'
    & .\gradlew.bat -I "$PSScriptRoot/legacy-coverage.gradle" -PspectrogramCoverage `
        :app:spectrogramMultiApiCoverage *> $buildLog
    $status = $LASTEXITCODE
    Get-Content $buildLog
    if ($status -or (Select-String -Quiet -Pattern 'does not match|do not match|mismatch' $buildLog)) {
        throw 'Could not verify the combined coverage report'
    }
    $combined = 'app/build/reports/jacoco/spectrogramMultiApiCoverage/spectrogramMultiApiCoverage.xml'
    $xml = [xml]((Get-Content $combined -Raw) -replace '<!DOCTYPE[^>]*>', '')
    $baseline = [xml]((Get-Content -LiteralPath $report.FullName -Raw) -replace '<!DOCTYPE[^>]*>', '')
    $baseClasses = @(Get-SpectrogramClassTotals $baseline)
    $mergedClasses = @(Get-SpectrogramClassTotals $xml)
    if (!$baseClasses.Count -or !$mergedClasses.Count) { throw 'Empty JaCoCo class list' }
    if ((Compare-Object $before (Get-FileHash -LiteralPath $inputs).Hash) -or
            (Compare-Object $baseClasses $mergedClasses -CaseSensitive)) {
        throw 'Coverage inputs, class list or per-class totals changed during merge'
    }
    $xml.report.counter | Where-Object { $_.type -in 'CLASS', 'LINE', 'BRANCH' } |
        Format-Table type, covered, missed
} finally {
    Pop-Location
}
