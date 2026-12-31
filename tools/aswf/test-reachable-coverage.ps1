#requires -Version 7.4
# Use the full report as a fixture. All mutations stay in memory.
$ErrorActionPreference = 'Stop'
$actual = . "$PSScriptRoot/measure-reachable-coverage.ps1" -Scope Full
$path = Join-Path $root $reports.Full
$fixture = [xml]([IO.File]::ReadAllText($path) -replace '<!DOCTYPE[^>]*>', '')

function Assert-RejectedReport([string]$Expected, [scriptblock]$Action) {
    try { $null = & $Action }
    catch {
        if ($_.Exception.Message -like "$Expected*") { return }
        throw
    }
    throw "Expected rejection: $Expected"
}

Assert-DocumentFileContract 21 '1.0.0'
Assert-RejectedReport 'Review DocumentFile factories' { Assert-DocumentFileContract 20 '1.0.0' }
Assert-RejectedReport 'Review DocumentFile factories' { Assert-DocumentFileContract 21 '1.1.0' }

# The two builds generate their own v8 sources. A full-only run needs no E2E directory.
$main = 'app/build/generated/source/aswf8'
$isolated = 'app/build/spectrogramE2E/generated/source/aswf8'
$v8 = 'aswf8/Codec.java'
if ((Get-SpectrogramSourceDirectories $v8 @('E2E')) -join ',' -ne $isolated -or
    (Get-SpectrogramSourceDirectories $v8 @('MultiApi')) -join ',' -ne $main -or
    (Get-SpectrogramSourceDirectories $v8 @('Full','MultiApi','E2E')) -join ',' -ne "$main,$isolated" -or
    (Get-SpectrogramSourceDirectories 'aswf/Codec.java' @('E2E')) -join ',' -ne 'app/src/main/java') {
    throw 'Wrong source directories for coverage proof'
}

# The shared dependencies do not appear in the report but must invalidate proofs.
$dependency = 'org/fe57/atomspectra/Spectrum.java'
$digest = $supportHashes[$dependency]
try {
    $supportHashes[$dependency] = 'changed'
    Assert-RejectedReport "Review reachability for changed source $dependency" { Assert-SpectrogramSources }
} finally {
    $supportHashes[$dependency] = $digest
}

$layout = 'layout/spectrogram_preview.xml'
$digest = $layoutHashes[$layout]
try {
    $layoutHashes[$layout] = 'changed'
    Assert-RejectedReport "Review reachability for changed layout $layout" { Assert-SpectrogramSources }
    $layoutHashes['layout-wide/spectrogram_preview.xml'] = $digest
    Assert-RejectedReport 'Review spectrogram layout variants' { Assert-SpectrogramSources }
} finally {
    $layoutHashes.Remove('layout-wide/spectrogram_preview.xml')
    $layoutHashes[$layout] = $digest
}

foreach ($metric in 'LINE','BRANCH') {
    $item = $actual | Where-Object Metric -eq $metric
    $raw = $fixture.report.SelectSingleNode("counter[@type='$metric']")
    $removed = if ($metric -eq 'LINE') { 19 } else { 273 }
    if ($item.Covered -ne [int]$raw.covered -or $item.Excluded -ne $removed -or
        $item.Remaining -ne [int]$raw.missed - $removed -or
        $item.Reachable -ne $item.Covered + $item.Remaining -or
        $item.Percent -ne [Math]::Round(100d * $item.Covered / $item.Reachable, 3)) {
        throw "Unexpected $metric normalization"
    }
}

$copy = $fixture.Clone()
$confirmation = $copy.SelectSingleNode("//sourcefile[@name='SpectrogramRecorder.java']/line[@nr='601']")
$confirmation.mb = '0'
$confirmation.cb = '2'
Assert-RejectedReport 'Review branch proof for */SpectrogramRecorder.java#601' {
    Measure-SpectrogramReport 'Partial confirmation after append' $copy
}

foreach ($case in @('SpectrogramPicker.java',324), @('SpectrogramPicker.java',467),
        @('SpectrogramPicker.java',686), @('SpectrogramPicker.java',696), @('SpectrogramLoader.java',299),
        @('SpectrogramSearchDialog.java',397), @('SpectrogramSearchDialog.java',440),
        @('AtomSpectraSpectrogram.java',664), @('AtomSpectraSpectrogram.java',1035),
        @('AtomSpectraSpectrogram.java',1420), @('AtomSpectraSpectrogram.java',1619),
        @('AtomSpectraSpectrogram.java',1633), @('AtomSpectraSpectrogram.java',1849),
        @('SpectrogramNavigator.java',81), @('SpectrogramNavigator.java',284),
        @('SpectrogramNavigator.java',928), @('SpectrogramNavigator.java',946),
        @('SpectrogramNavigator.java',969), @('AtomSpectraSpectrogramView.java',3408),
        @('SpectrogramRecorder.java',650), @('SpectrogramRecorder.java',678),
        @('AtomSpectraSpectrogramView.java',1514), @('SpectrogramNavigator.java',824), @('SpectrogramNavigator.java',914),
        @('AtomSpectraSpectrogramView.java',524), @('AtomSpectraSpectrogramView.java',997)) {
    $file, $nr = $case
    $copy = $fixture.Clone()
    $node = $copy.SelectSingleNode("//sourcefile[@name='$file']/line[@nr='$nr']")
    $missed = if (($file -eq 'AtomSpectraSpectrogram.java' -and $nr -in 664,1633) -or
            ($file -eq 'SpectrogramRecorder.java' -and $nr -eq 678) -or
            ($file -eq 'SpectrogramNavigator.java' -and $nr -in 81,914)) { 1 } else { 0 }
    $node.cb = [string]([int]$node.mb + [int]$node.cb - $missed)
    $node.mb = [string]$missed
    Assert-RejectedReport "Review branch proof for */$file#$nr" {
        Measure-SpectrogramReport 'Unexpected dialog lifecycle outcome' $copy
    }
}

foreach ($nr in 673,900,1041,1265,1408,2485) {
    $copy = $fixture.Clone()
    $node = $copy.SelectSingleNode("//sourcefile[@name='AtomSpectraSpectrogramView.java']/line[@nr='$nr']")
    $node.cb = [string]([int]$node.mb + [int]$node.cb)
    $node.mb = '0'
    Assert-RejectedReport "Review branch proof for */AtomSpectraSpectrogramView.java#$nr" {
        Measure-SpectrogramReport 'Unexpected gesture or zoom outcome' $copy
    }
}

# Leave one more reachable outcome untested on a line with an impossible outcome.
$copy = $fixture.Clone()
$guard = $copy.SelectSingleNode("//package[@name='aswf8']/sourcefile[@name='AswfWriter.java']/line[@nr='774']")
$guard.mb = '2'
$guard.cb = '0'
$counts = $copy.report.SelectSingleNode("counter[@type='BRANCH']")
$counts.missed = [string]([int]$counts.missed + 1)
$counts.covered = [string]([int]$counts.covered - 1)
$changed = Measure-SpectrogramReport 'Partial' $copy | Where-Object Metric -eq BRANCH
$before = $actual | Where-Object Metric -eq BRANCH
if ($changed.Remaining -ne $before.Remaining + 1 -or $changed.Reachable -ne $before.Reachable) {
    throw 'Reachable branch disappeared from the denominator'
}
$gaps = @(Get-SpectrogramGaps $copy)
$guardGap = @($gaps | Where-Object { $_.Source -eq 'aswf8/AswfWriter.java' -and $_.Line -eq 774 })
if ($guardGap.Count -ne 1 -or $guardGap[0].MissedBranches -ne 1 -or $guardGap[0].MissedLine -ne 0 -or
    ($gaps | Measure-Object MissedBranches -Sum).Sum -ne $changed.Remaining -or
    ($gaps | Where-Object { $_.Source -like '*/AswfWriter.java' -and $_.Line -eq 775 })) {
    throw 'Inventory lost a reachable outcome or included a proven exclusion'
}

# A successful inventory still has a header, and no placeholder data row.
$emptyTable = @(ConvertTo-SpectrogramGapTable @())
$partialTable = @(ConvertTo-SpectrogramGapTable $gaps)
if ($emptyTable.Count -ne 1 -or $emptyTable[0] -cne $partialTable[0] -or
        $partialTable.Count -ne 1 + $gaps.Count -or
        @($emptyTable | ConvertFrom-Csv -Delimiter "`t").Count -ne 0) {
    throw 'Empty and partial gap tables must share the same schema'
}

$guard.mb = '0'
$guard.cb = '2'
Assert-RejectedReport 'Review branch proof' { Measure-SpectrogramReport 'Now covered' $copy }
$copy = $fixture.Clone()
$copy.SelectSingleNode("//sourcefile[@name='AtomSpectraSpectrogramView.java']/line[@nr='3631']").ci = '1'
Assert-RejectedReport 'Review line proof' { Measure-SpectrogramReport 'Now called' $copy }
$copy = $fixture.Clone()
$copy.SelectSingleNode('//class').name = 'different/Class'
Assert-RejectedReport 'Unexpected spectrogram class set' { Measure-SpectrogramReport 'Different scope' $copy }
$copy = $fixture.Clone()
$copy.report.SelectSingleNode("counter[@type='LINE']").missed = '0'
Assert-RejectedReport 'Inconsistent JaCoCo totals' { Measure-SpectrogramReport 'Bad totals' $copy }
$copy = $fixture.Clone()
$copy.SelectSingleNode("//sourcefile[@name='SpectrogramBins.java']").name = 'Renamed.java'
Assert-RejectedReport 'Missing or duplicate source' { Measure-SpectrogramReport 'Missing proof dependency' $copy }
$hashes['aswf8/AswfReader.java'] = 'outdated'
Assert-RejectedReport 'Review reachability for changed source' { Assert-SpectrogramSources }

# Completion is exact even if the displayed percentage rounds to 100.
Assert-RejectedReport 'Reachable spectrogram code' {
    Assert-SpectrogramComplete @([pscustomobject]@{ Remaining = 1; Percent = 100 })
}
Assert-SpectrogramComplete @([pscustomobject]@{ Remaining = 0; Percent = 100 })
'Reachability checks passed'
