#requires -Version 7.4
# Read existing JaCoCo results without changing the report or the raw Gradle gate.
[CmdletBinding()]
param(
    [ValidateSet('Full', 'MultiApi', 'E2E')]
    [string[]]$Scope = @('Full'),
    [switch]$RequireComplete
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$reports = @{
    Full = 'app/build/reports/jacoco/spectrogramCoverage/spectrogramCoverage.xml'
    MultiApi = 'app/build/reports/jacoco/spectrogramMultiApiCoverage/spectrogramMultiApiCoverage.xml'
    E2E = 'app/build/spectrogramE2E/reports/jacoco/spectrogramE2ECoverage/spectrogramE2ECoverage.xml'
}

# Each proof in autotests/reachability.md applies to these exact sources (LF).
# Check generated v8 independently, since its generation rules can also change.
$hashes = @{
    'aswf/AswfWriter.java' = 'C1535B94676827598C71B4C0DC45D38CB0B176CE0BB951BCFE3690D00D5F0AB4'
    'aswf8/AswfWriter.java' = '5949E6357C7AECC5BB0C9E3990AA99F9FE65D26FB918066E8032276C8B707FA5'
    'aswf/WriterState.java' = 'B42F231AA39F26D021FD3CAF432DF679195AC5B050BE8D8B118FF3F210346C81'
    'aswf8/WriterState.java' = 'D035D41AEAB05F010645867E1EF5781FE7FA205DEEC52524B65CF97B2A0B0BA1'
    'aswf/Codec.java' = 'CA385F09CAA4B30317167D955EC1B689A0C15DC7AE125F6C68D034311976CFCC'
    'aswf8/Codec.java' = 'E9C7B8F9C4493E6CA371E07ABFD3C43CFAE3D672483EE779B67C08251FD434A7'
    'org/fe57/atomspectra/AtomSpectraSpectrogramView.java' = '9F6AEA1D485F7302DAA0F5A6A88A6EF061AAA009086AC96C54B876D82C3F21D9'
}

# Source line -> [expected branch count, impossible outcomes].
# Only a branch-free line with a zero pair is excluded as an entire line.
$rules = @{
    'AswfWriter.java' = @{ 774 = @(2,1); 775 = @(0,0) }
    'WriterState.java' = @{ 100 = @(4,2); 139 = @(12,1) }
    'Codec.java' = @{ 190 = @(4,1); 191 = @(6,1); 209 = @(18,1); 210 = @(4,1) }
    'AtomSpectraSpectrogramView.java' = @{ 3620 = @(0,0); 3753 = @(2,1); 3754 = @(0,0) }
}

function Get-SpectrogramDigest([string]$Text) {
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Text)))
}

function Measure-SpectrogramReport([string]$Name, [xml]$Xml) {
    $report = $xml.report
    # Include nested classes without executable instructions in the identity check.
    $classes = [string[]]$report.package.class.name
    [array]::Sort($classes, [StringComparer]::Ordinal)
    if ((Get-SpectrogramDigest ($classes -join "`n")) -ne 'C3C15EA89EBCC91F348E864DD1E6CAB26E102E6B716BAF9E996D7CCF42AEDCB3') {
        throw "Unexpected spectrogram class set in $Name"
    }

    $excluded = @{ LINE = 0; BRANCH = 0 }
    foreach ($source in $hashes.Keys) {
        $package, $file = $source -split '/(?=[^/]+$)'
        $nodes = $report.SelectNodes("package[@name='$package']/sourcefile[@name='$file']")
        if ($nodes.Count -ne 1) { throw "Missing or duplicate source $source" }
        foreach ($nr in $rules[$file].Keys) {
            $lines = $nodes[0].SelectNodes("line[@nr='$nr']")
            if ($lines.Count -ne 1) { throw "Missing or duplicate line $source#$nr" }
            $line = $lines[0]
            $total, $impossible = $rules[$file][$nr]
            if ([int]$line.mb + [int]$line.cb -ne $total -or [int]$line.mb -lt $impossible) {
                throw "Review branch proof for $source#$nr"
            }
            if ($total -eq 0) {
                if ($line.ci -cne '0' -or [int]$line.mi -le 0) { throw "Review line proof for $source#$nr" }
                $excluded.LINE++
            } else {
                $excluded.BRANCH += $impossible
            }
        }
    }
    # Reconcile the raw totals with every source line, including partially hit lines.
    $lines = $report.package.sourcefile.line
    $misses = @{ LINE = @($lines | Where-Object ci -eq '0').Count; BRANCH = [int]($lines | Measure-Object mb -Sum).Sum }
    $hits = @{ LINE = $lines.Count - $misses.LINE; BRANCH = [int]($lines | Measure-Object cb -Sum).Sum }
    foreach ($metric in 'LINE','BRANCH') {
        $c = $report.SelectNodes("counter[@type='$metric']")
        if ($c.Count -ne 1 -or $c[0].covered -ne [string]$hits[$metric] -or $c[0].missed -ne [string]$misses[$metric]) {
            throw "Inconsistent JaCoCo totals for $Name $metric"
        }
        $total = $hits[$metric] + $misses[$metric]
        $reachable = $total - $excluded[$metric]
        $remaining = $misses[$metric] - $excluded[$metric]
        if ($reachable -le 0 -or $remaining -lt 0) { throw "Invalid exclusions for $Name $metric" }
        [pscustomobject]@{
            Scope = $Name
            Metric = $metric
            Covered = $hits[$metric]
            Total = $total
            Excluded = $excluded[$metric]
            Reachable = $reachable
            Remaining = $remaining
            Percent = [Math]::Round(100d * $hits[$metric] / $reachable, 3)
        }
    }
}

function Assert-SpectrogramSources {
    foreach ($source in $hashes.Keys) {
        $dir = if ($source.StartsWith('aswf8/')) { 'app/build/generated/source/aswf8' } else { 'app/src/main/java' }
        $content = [IO.File]::ReadAllText("$root/$dir/$source").Replace("`r`n", "`n")
        if ((Get-SpectrogramDigest $content) -ne $hashes[$source]) {
            throw "Review reachability for changed source $source"
        }
    }
}

function Assert-SpectrogramComplete($Metrics) {
    if (!$Metrics -or ($Metrics | Where-Object Remaining -ne 0)) {
        throw 'Reachable spectrogram code still has missed lines or branches'
    }
}

Assert-SpectrogramSources
$results = @(foreach ($name in $Scope) {
    $path = Join-Path $root $reports[$name]
    Measure-SpectrogramReport $name ([xml]([IO.File]::ReadAllText($path) -replace '<!DOCTYPE[^>]*>', ''))
})
if (!$results.Count) { throw 'No reports selected' }
$results
if ($RequireComplete) { Assert-SpectrogramComplete $results }
