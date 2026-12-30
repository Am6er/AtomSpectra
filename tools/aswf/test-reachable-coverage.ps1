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

foreach ($metric in 'LINE','BRANCH') {
    $item = $actual | Where-Object Metric -eq $metric
    $raw = $fixture.report.SelectSingleNode("counter[@type='$metric']")
    $removed = if ($metric -eq 'LINE') { 17 } else { 95 }
    if ($item.Covered -ne [int]$raw.covered -or $item.Excluded -ne $removed -or
        $item.Remaining -ne [int]$raw.missed - $removed -or
        $item.Reachable -ne $item.Covered + $item.Remaining -or
        $item.Percent -ne [Math]::Round(100d * $item.Covered / $item.Reachable, 3)) {
        throw "Unexpected $metric normalization"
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

$guard.mb = '0'
$guard.cb = '2'
Assert-RejectedReport 'Review branch proof' { Measure-SpectrogramReport 'Now covered' $copy }
$copy = $fixture.Clone()
$copy.SelectSingleNode("//sourcefile[@name='AtomSpectraSpectrogramView.java']/line[@nr='3620']").ci = '1'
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
