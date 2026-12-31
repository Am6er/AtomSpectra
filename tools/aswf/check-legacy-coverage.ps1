#requires -Version 7.4
# Run after the complete coverage suite, without rebuilding either APK.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string]$AvdName,
    [ValidatePattern('^emulator-[0-9]+$')][string]$Api25Serial,
    [string]$Api25AvdName,
    [ValidatePattern('^emulator-[0-9]+$')][string]$Api22Serial,
    [string]$Api22AvdName,
    [ValidatePattern('^emulator-[0-9]+$')][string]$DensitySerial,
    [string]$DensityAvdName
)
$ErrorActionPreference = 'Stop'
$package = 'org.fe57.atomspectra'
function Assert-SpectrogramEmulator($Device, $ExpectedName, $Api) {
    if (!$Device -or !$ExpectedName) { throw "Supply both API $Api emulator parameters" }
    $name = @(adb -s $Device emu avd name)
    if ($LASTEXITCODE -or !$name -or $name[0].Trim() -cne $ExpectedName) { throw "Unexpected API $Api emulator" }
    if ((adb -s $Device shell getprop ro.build.version.sdk).Trim() -ne "$Api" -or
        (adb -s $Device shell getprop sys.boot_completed).Trim() -ne '1') {
        throw "Expected a booted API $Api emulator"
    }
}
Assert-SpectrogramEmulator $Serial $AvdName 26
if ($Api25Serial -or $Api25AvdName) { Assert-SpectrogramEmulator $Api25Serial $Api25AvdName 25 }
if ($Api22Serial -or $Api22AvdName) { Assert-SpectrogramEmulator $Api22Serial $Api22AvdName 22 }

if ($DensitySerial -or $DensityAvdName) { Assert-SpectrogramEmulator $DensitySerial $DensityAvdName 36 }

$tests = @(
    # File.mkdirs() can lose to a concurrent writer between two isDirectory() calls.
    # Exercise the race on different Android runtimes and verify all staging names.
    'SpectrogramStorageTest#concurrentFirstConversionsShareOneDirectoryAndDistinctStagingNames'
    'SpectrogramDeviceTest#replacedRecordingCannotMixCachedBlocksAndNewEdges'
    'SpectrogramStorageTest#sameSizeReplacementDuringSafVerificationCannotBeDeletedByOldReceipt'
    'SpectrogramStorageTest#privateWriteDuringSafVerificationPreservesBothVersionsForRetry'
    'SpectrogramStorageTest#readerArrivingDuringSafVerificationDefersCleanupUntilItsLeaseCloses'
    'SpectrogramStorageTest#replacedReceiptDuringSafRestoreRejectsStaleBytesAndLoadsCurrentCopy'
)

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
    $dir = New-Item -ItemType Directory -Force -Path 'app/build/reports/jacoco/legacy-input'
    $traces = [Collections.Generic.List[string]]::new()
    function Invoke-SpectrogramInstrumentation($Device, $Api, $Methods, $Suffix = '') {
        if (!$Suffix) {
            foreach ($apk in $apks) {
                if ((Get-Item $apk).LastWriteTimeUtc -gt $ec[0].LastWriteTimeUtc) { throw "APK rebuilt after suite: $apk" }
                adb -s $Device install -r -t $apk
                if ($LASTEXITCODE) { throw "Installation failed: $apk" }
            }
        }
        if ($Api -eq 25) {
            $permissions = adb -s $Device shell dumpsys package $package
            if ($LASTEXITCODE -or !$permissions -or ($permissions -match 'WRITE_EXTERNAL_STORAGE: granted=true')) {
                throw 'Use an API 25 emulator without granted storage permissions'
            }
        }
        $targets = ($Methods | ForEach-Object { "$package.$_" }) -join ','
        $id = [Guid]::NewGuid().ToString('N')
        # A view-only test on a fresh install may never create files/.
        $remote = "/data/data/$package/$id.ec"
        $log = Join-Path $dir.FullName "instrumentation-$Api$Suffix.txt"
        $data = Join-Path $dir.FullName "api$Api$Suffix.ec"
        adb -s $Device shell am instrument -w -e class $targets -e coverage true -e coverageFile $remote `
            "$package.test/androidx.test.runner.AndroidJUnitRunner" > $log
        $status = $LASTEXITCODE
        Get-Content $log
        if ($status -or !(Select-String -Quiet -Pattern "^OK \($($Methods.Count) tests?\)\s*$" $log) -or
                (Select-String -Quiet -Pattern 'Failed to generate .*coverage' $log)) {
            throw "Incomplete API $Api$Suffix test run"
        }
        # PowerShell 7.4+ preserves native stdout bytes on redirection.
        adb -s $Device exec-out run-as $package cat $remote > $data
        # Old adb versions can write a cat error to stdout and return success.
        if ($LASTEXITCODE -or (Get-Item $data).Length -lt 100 -or
                [Convert]::ToHexString([byte[]](Get-Content $data -AsByteStream -TotalCount 3)) -ne '01C0C0') {
            throw "Missing or invalid API $Api$Suffix coverage data"
        }
        $traces.Add($data)
    }
    Invoke-SpectrogramInstrumentation $Serial 26 $tests
    $options = @()
    if ($Api25Serial) {
        # Exercise the picker before storage permissions, GPS without speed
        # accuracy, and the rendering paths without hardware RenderNode.
        Invoke-SpectrogramInstrumentation $Api25Serial 25 @(
            'SpectrogramDeviceTest#openPickerShowsDeviceFilesWithoutAConfiguredFolder'
            'SpectrogramDeviceTest#zeroSpeedAndItsOptionalAccuracyRoundTripWithoutInventingOtherFixFields'
            'SpectrogramNavigationTest#drawReverseCancelAndClearSlice'
            'SpectrogramZoomTest#shortLiveWindowKeepsHeightAndZoomCommitsColorsBeforeLastFingerUp'
            'SpectrogramStorageTest#concurrentFirstConversionsShareOneDirectoryAndDistinctStagingNames'
        )
        $options += '-PincludeApi25'
    }
    if ($Api22Serial) {
        # The selected mode has no LayerDrawable underline before API 23.
        Invoke-SpectrogramInstrumentation $Api22Serial 22 @(
            # Exercise retry before the first recording initializes the storage singleton.
            'SpectrogramDeviceTest#emptyPublicationRetryFinishesBeforeAnyRecordingIsOpened'
            'SpectrogramAndroidCoverageTest#comparisonViewButtonsPickerAndMeasurePaths'
            'SpectrogramStorageTest#concurrentFirstConversionsShareOneDirectoryAndDistinctStagingNames'
        )
        $options += '-PincludeApi22'
    }
    if ($DensitySerial) {
        # At 333 dpi the hinted clock glyphs require all three fitting passes.
        # Only use a dedicated emulator. Never overwrite an existing density override.
        $original = @(adb -s $DensitySerial shell wm density)
        if ($LASTEXITCODE -or $original.Count -ne 1 -or $original[0] -notmatch '^Physical density: [0-9]+$') {
            throw 'Use an API 36 emulator without a density override'
        }
        try {
            adb -s $DensitySerial shell wm density 333
            if ($LASTEXITCODE -or !(adb -s $DensitySerial shell wm density | Select-String '^Override density: 333$')) {
                throw 'Could not set 333 dpi'
            }
            Invoke-SpectrogramInstrumentation $DensitySerial 36 @(
                'SpectrogramRenderingRegressionTest#secondTicksStayInsideTheTimeAxisAfterFontRounding'
            )
            $options += '-PincludeApi36Density'
        } finally {
            Assert-SpectrogramEmulator $DensitySerial $DensityAvdName 36
            adb -s $DensitySerial shell wm density reset
            $restored = @(adb -s $DensitySerial shell wm density)
            if ($LASTEXITCODE -or (Compare-Object $original $restored)) {
                throw 'Failed to restore emulator density'
            }
        }
        # A fixed number of fresh processes samples concurrent mkdirs without relying on
        # the order or warm state of the main suite. Keep every trace and fail on any error.
        $runs = 10
        foreach ($round in 1..$runs) {
            Assert-SpectrogramEmulator $DensitySerial $DensityAvdName 36
            Invoke-SpectrogramInstrumentation $DensitySerial 36 @(
                'SpectrogramStorageTest#concurrentFirstConversionsShareOneDirectoryAndDistinctStagingNames'
            ) "-storage$round"
        }
        $options += "-Papi36StorageRuns=$runs"
    }
    if (Compare-Object $before (Get-FileHash -LiteralPath $inputs).Hash) { throw 'Coverage inputs changed' }
    Get-FileHash -LiteralPath ($inputs + $traces.ToArray()) | Format-Table Hash, Path -AutoSize
    $buildLog = Join-Path $dir.FullName 'merge.log'
    & .\gradlew.bat -I "$PSScriptRoot/legacy-coverage.gradle" -PspectrogramCoverage @options `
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
