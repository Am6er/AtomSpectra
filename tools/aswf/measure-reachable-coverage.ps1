#requires -Version 7.4
# Read existing JaCoCo results without changing the report or the raw Gradle gate.
[CmdletBinding()]
param(
    [ValidateSet('Full', 'MultiApi', 'E2E')]
    [string[]]$Scope = @('Full'),
    [switch]$RequireComplete,
    [string]$GapsPath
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
    'org/fe57/atomspectra/AtomSpectraSpectrogram.java' = '6E6086DC4BEB47A0DB20CA52B658E3F27DC02B63CE61B1CF28E8B16461122002'
    'org/fe57/atomspectra/SpectrogramUIViewState.java' = '48CC1888968A7128548418884D0AD0EA8E3D4E8C16F92A131D13D3DC3C3ACB43'
    'org/fe57/atomspectra/SpectrogramDirect.java' = '8BF69CBBC448F17817BB93FB7F328FB52CFE54DB85A18F3D85B6F330E4D5EC23'
    'org/fe57/atomspectra/SpectrogramStorage.java' = '2F4176FE18F59D40A92214C89DEB6C6DE7B0067553ED265803C9AAD67759DAAA'
    'aswf/AswfReader.java' = 'F9004A049CB1986F7EBE2FBF530CB16B93A3D12FA8DFB72109F63407104003FD'
    'aswf8/AswfReader.java' = '884AE3725D264A4ECC74271D67C8293158F3E6E6D47EBF34D07681DB14F893D9'
    'org/fe57/atomspectra/SpectrogramNavigator.java' = '5ACF160F12727AF109DD74DEBAF2E8E29423689D8D5654685DED4B0E978D2B93'
    'org/fe57/atomspectra/SpectrogramBins.java' = 'B11F822965B86C0E3A8E69F0651C53C7E2FD3B8AE3612F77B04107EB594FDBA7'
    'org/fe57/atomspectra/AtomTxtConverter.java' = 'C9CBB2362E7FF45099C6C30098A9871F118003032C2BF389AA3F4BD2743711A7'
    'org/fe57/atomspectra/AtomSpectraSpectrogramData.java' = 'C93276B41D2CEEA5F3396E03125CF819B71814DCB6AE6F57C78085A272828A8E'
    'org/fe57/atomspectra/SpectrogramFrame.java' = '5BEF04A83E342B4656CAB6728838EA2CACA9F68ADA8C9B0F8469FB187A1DB757'
    'org/fe57/atomspectra/SpectrogramArchive.java' = 'EE0609216A372861ED7C9E067B516C6A255465D822C962894C97A87DE9DE07E5'
    'org/fe57/atomspectra/SpectrogramReader.java' = '09C52B4FE7E1AB51B4C79E54BD5A3D6308B7C9999AB31CD3E04DB0CE9EA80760'
    'org/fe57/atomspectra/SpectrogramRecovery.java' = '4D5075CD7C9CDAED871D63AB37512967A0A7AF4634946BCF5336EFF39896AB1D'
    'org/fe57/atomspectra/SpectrogramRecorder.java' = '8929CFF5D170D5A61519F523077D85EA605C4B7BCD020851714E22AAC65EBC36'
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
    'AswfWriter.java' = @{
        343 = @(4,1); 369 = @(2,1); 376 = @(2,1)
        585 = @(6,1); 625 = @(6,1); 774 = @(2,1); 775 = @(0,0)
    }
    'WriterState.java' = @{ 100 = @(4,2); 139 = @(12,1) }
    'Codec.java' = @{
        139 = @(2,1); 140 = @(2,1); 190 = @(4,1); 191 = @(6,1); 209 = @(18,1); 210 = @(4,1)
        450 = @(10,1); 509 = @(4,1); 521 = @(20,1); 524 = @(4,1); 533 = @(6,1)
        717 = @(4,1); 758 = @(6,1); 913 = @(2,1)
        955 = @(4,1); 972 = @(4,1); 1225 = @(4,1); 1243 = @(6,1); 1359 = @(4,1); 1591 = @(6,1)
    }
    'AtomTxtConverter.java' = @{ 304 = @(4,1) }
    'AtomSpectraSpectrogram.java' = @{ 337 = @(2,1); 338 = @(0,0) }
    'SpectrogramRecovery.java' = @{ 83 = @(2,1); 110 = @(4,1); 113 = @(6,1) }
    'SpectrogramStorage.java' = @{ 524 = @(4,1); 727 = @(6,1) }
    'AtomSpectraSpectrogramData.java' = @{ 217 = @(0,0); 238 = @(2,1) }
    'SpectrogramNavigator.java' = @{ 824 = @(2,1); 825 = @(0,0); 826 = @(0,0); 827 = @(0,0) }
    'AtomSpectraSpectrogramView.java' = @{
        493 = @(4,1); 535 = @(10,2); 609 = @(2,1); 848 = @(6,1); 915 = @(2,1); 1050 = @(2,1)
        1249 = @(6,1); 1283 = @(10,1); 1287 = @(6,1); 1295 = @(6,1); 1379 = @(12,1); 1508 = @(6,1)
        1733 = @(5,1); 1743 = @(0,0); 1761 = @(5,1); 1780 = @(4,1); 1812 = @(2,1); 1813 = @(0,0)
        1840 = @(4,1); 1906 = @(2,1); 1907 = @(0,0); 1908 = @(0,0)
        1946 = @(2,1); 1961 = @(0,0); 1962 = @(0,0)
        2435 = @(4,1); 2453 = @(2,1); 2454 = @(0,0)
        2633 = @(4,1); 2889 = @(4,1); 3510 = @(2,1); 3511 = @(0,0)
        3558 = @(4,1); 3589 = @(2,1); 3620 = @(0,0); 3753 = @(2,1); 3754 = @(0,0)
    }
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
        # Some hashes protect dependencies of a proof in a different source.
        if (!$rules.ContainsKey($file)) { continue }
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

function Get-SpectrogramGaps([xml]$Xml) {
    foreach ($node in $Xml.report.package.sourcefile) {
        $source = "$($node.ParentNode.name)/$($node.name)"
        $proofs = if ($hashes.ContainsKey($source)) { $rules[$node.name] }
        foreach ($line in $node.line) {
            $miss = [int]($line.ci -eq '0')
            $branches = [int]$line.mb
            if (!$miss -and !$branches) { continue }
            if ($proofs -and $proofs.ContainsKey([int]$line.nr)) {
                $total, $excluded = $proofs[[int]$line.nr]
                if (!$total) { continue }
                $branches -= $excluded
            }
            if ($miss -or $branches) {
                [pscustomobject]@{
                    source = $source
                    line = [int]$line.nr
                    missedLine = $miss
                    missedBranches = $branches
                    coveredBranches = [int]$line.cb
                }
            }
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
if ($GapsPath -and $Scope.Count -ne 1) { throw 'Choose exactly one scope for the gaps inventory' }
$results = @(foreach ($name in $Scope) {
    $path = Join-Path $root $reports[$name]
    $document = [xml]([IO.File]::ReadAllText($path) -replace '<!DOCTYPE[^>]*>', '')
    Measure-SpectrogramReport $name $document
})
if (!$results.Count) { throw 'No reports selected' }
if ($GapsPath) {
    $gaps = @(Get-SpectrogramGaps $document | Sort-Object Source, Line)
    if ([int]($gaps | Measure-Object MissedLine -Sum).Sum -ne ($results | Where-Object Metric -eq LINE).Remaining -or
        [int]($gaps | Measure-Object MissedBranches -Sum).Sum -ne ($results | Where-Object Metric -eq BRANCH).Remaining) {
        throw 'Gaps inventory does not match normalized totals'
    }
    $gaps | Export-Csv -LiteralPath $GapsPath -Delimiter "`t" -UseQuotes AsNeeded
}
$results
if ($RequireComplete) { Assert-SpectrogramComplete $results }
