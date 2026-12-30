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
    'org/fe57/atomspectra/SpectrogramChartsView.java' = '63A7699D2EA19834039D8AEEB4BDF95E73D08C301DE572499F07EC174820B895'
    'org/fe57/atomspectra/SpectrogramLevels.java' = '97A6E3A801D68DF639FC9A21BDF86A5F3AB0F215852A27D1AAD60226E2F6A99C'
    'org/fe57/atomspectra/SpectrogramMetadataCache.java' = 'BCD5BB927588B2948E929D7ED1F99ED4195851AC9EF2D1006C2BF83EBA7AE801'
    'org/fe57/atomspectra/SpectrogramSearchDialog.java' = '0403E5167AB775ABC42BDDD34B96FE00E381C55AC520DB06FDF4F9F8BA6D73E2'
    'org/fe57/atomspectra/SpectrogramCompareDialog.java' = '9C38CAA9FA27C13F103D99AB00C3F241B0FCE2D265917F320AC7E7E7435996F8'
    'org/fe57/atomspectra/SpectrogramSelectionPreview.java' = '2E8A3E8BD5CC845AE4559C5E5B58CA2335E8F110AD7FC4BB0217D898ED618B2A'
    'org/fe57/atomspectra/SpectrogramColors.java' = '51AA613FFDCBCE4BA887878B10F628F90D765A193B035E6506D9B6D411985ADA'
    'org/fe57/atomspectra/SpectrogramSheet.java' = 'EFDDAA48B7D037D42581D627378272C5E86089B39C12B880299FD819564FE978'
    'org/fe57/atomspectra/SpectrogramIntervals.java' = '61EC33DA5A696ACECE3BDFF036F7FFE1D6578C13759C974397E80A68D59AA4B1'
    'org/fe57/atomspectra/SpectrogramLoader.java' = 'A60C3C3D28233011DC161B1B9FD9818ED03BA262E8C466A7BA6A97CBF0D5FAAE'
    'org/fe57/atomspectra/SpectrogramPicker.java' = 'EACD385222B1132BECC38F86D350B5051AFA1FADDE3FF9F2A015EDCB329DE37E'
    'org/fe57/atomspectra/SpectrogramDisplay.java' = '5F7B280A48F89A89AEC0C2B0627AD67F022B9319E574A4C70DAA6246C75D90AC'
    'org/fe57/atomspectra/SpectrogramSlice.java' = '3CE1899BC686BE53FFAA2EF01E70AA8CA26B78CBCFC420484152184A02052343'
    'org/fe57/atomspectra/SpectrogramCatalog.java' = '8CBAE74355CBC928C2F48923CA8B611CD994964CE54DC2B564486B1D3A8BB2B3'
    'org/fe57/atomspectra/AtomSpectraSpectrogramPreviewView.java' = '91D77B615DAD2E3977FADA5EC6533BA868359E70BF6CCB87A327B99063AAA563'
    'org/fe57/atomspectra/SpectrogramProbe.java' = '7B47E809AF00AAA1AC8CECF9DB37DB40419B736A283E379001ABCE630262098A'
    'org/fe57/atomspectra/AtomSpectraSpectrogram.java' = 'EB2FBF0C62F136B74F555E9838F899CD85E6CFED51C7D1BBFC27317AA43947B8'
    'org/fe57/atomspectra/SpectrogramUIViewState.java' = '48CC1888968A7128548418884D0AD0EA8E3D4E8C16F92A131D13D3DC3C3ACB43'
    'org/fe57/atomspectra/SpectrogramDirect.java' = '8BF69CBBC448F17817BB93FB7F328FB52CFE54DB85A18F3D85B6F330E4D5EC23'
    'org/fe57/atomspectra/SpectrogramStorage.java' = '2F4176FE18F59D40A92214C89DEB6C6DE7B0067553ED265803C9AAD67759DAAA'
    'aswf/AswfReader.java' = 'F9004A049CB1986F7EBE2FBF530CB16B93A3D12FA8DFB72109F63407104003FD'
    'aswf8/AswfReader.java' = '884AE3725D264A4ECC74271D67C8293158F3E6E6D47EBF34D07681DB14F893D9'
    'org/fe57/atomspectra/SpectrogramNavigator.java' = 'A0A00960DC5676BEDEDB5ABF109FB8FA0EE2BCC1E49E1890316DE8FCB2F07859'
    'org/fe57/atomspectra/SpectrogramBins.java' = 'B11F822965B86C0E3A8E69F0651C53C7E2FD3B8AE3612F77B04107EB594FDBA7'
    'org/fe57/atomspectra/AtomTxtConverter.java' = 'C9CBB2362E7FF45099C6C30098A9871F118003032C2BF389AA3F4BD2743711A7'
    'org/fe57/atomspectra/AtomSpectraSpectrogramData.java' = 'C93276B41D2CEEA5F3396E03125CF819B71814DCB6AE6F57C78085A272828A8E'
    'org/fe57/atomspectra/SpectrogramRaster.java' = 'BD247D7921922CC11EA8B372880237698769DBBD6B280C48C17F3F56E920887E'
    'org/fe57/atomspectra/SpectrogramFrame.java' = '5BEF04A83E342B4656CAB6728838EA2CACA9F68ADA8C9B0F8469FB187A1DB757'
    'org/fe57/atomspectra/SpectrogramArchive.java' = 'EE0609216A372861ED7C9E067B516C6A255465D822C962894C97A87DE9DE07E5'
    'org/fe57/atomspectra/SpectrogramReader.java' = '09C52B4FE7E1AB51B4C79E54BD5A3D6308B7C9999AB31CD3E04DB0CE9EA80760'
    'org/fe57/atomspectra/SpectrogramBand.java' = '7A8210D883271D9E8D25082921ADAEAA67BF4A1E109E0AC3F2C18ECEB5796FD1'
    'org/fe57/atomspectra/SpectrogramBandDialog.java' = 'C59487A2291BBA74D1D7812C0FB9727445BDFC12AC87BFB15F8C6733510CC67C'
    'org/fe57/atomspectra/SpectrogramDialogs.java' = 'C3AD091717274991BFD8840AB373A8C6247F70A3BDB563A36D06FE0BC637C60A'
    'org/fe57/atomspectra/SpectrogramRatePlot.java' = '263757DAC3424DD062C72B9F43E9D30F20137A17ACF305513CDE5B0847CEF1B4'
    'org/fe57/atomspectra/AtomSpectraSpectrogramSettings.java' = '262EE37DBDA1549461F225E4264C47846DDE33CD258799DD3CADFA9F46A8FE4A'
    'org/fe57/atomspectra/SpectrogramRecovery.java' = '220751948CF6E7D7C784E9EAFCB88E61AB4C00EF57C6EAF2338A77BE68954643'
    'org/fe57/atomspectra/SpectrogramRecorder.java' = '8929CFF5D170D5A61519F523077D85EA605C4B7BCD020851714E22AAC65EBC36'
    'aswf/AswfWriter.java' = 'C1535B94676827598C71B4C0DC45D38CB0B176CE0BB951BCFE3690D00D5F0AB4'
    'aswf8/AswfWriter.java' = '5949E6357C7AECC5BB0C9E3990AA99F9FE65D26FB918066E8032276C8B707FA5'
    'aswf/WriterState.java' = 'B42F231AA39F26D021FD3CAF432DF679195AC5B050BE8D8B118FF3F210346C81'
    'aswf8/WriterState.java' = 'D035D41AEAB05F010645867E1EF5781FE7FA205DEEC52524B65CF97B2A0B0BA1'
    'aswf/Codec.java' = 'CA385F09CAA4B30317167D955EC1B689A0C15DC7AE125F6C68D034311976CFCC'
    'aswf8/Codec.java' = 'E9C7B8F9C4493E6CA371E07ABFD3C43CFAE3D672483EE779B67C08251FD434A7'
    'org/fe57/atomspectra/AtomSpectraSpectrogramView.java' = '68AEA30D667152D920E796F167EA0CE7A218CDC1C5FB6E5F7048626AF1FD2D1C'
}

# These dependencies are part of the shared application, outside the spectrogram XML.
$supportHashes = @{
    'org/fe57/atomspectra/Spectrum.java' = 'CD151270880B3F82D893625C938C5386934ADB8E44DF9979820438F4DE059710'
    'org/fe57/atomspectra/Calibration.java' = '9CBAF2CF0F866A2EE08E04625C20A56588CB97504E8FFBE0FDA9B75F9F0C7E55'
}

$layoutHashes = @{
    'layout/activity_atom_spectra_spectrogram.xml' = '7F5E320272B01788141FDD4397285944E52B59E1890679ACCB22E0F223107DC9'
    'layout-land/activity_atom_spectra_spectrogram.xml' = 'F355A5C814EC74C37AEFD4945E141E2F53C82251D853C43850B904B5C9EDD72B'
    'layout/spectrogram_picker.xml' = 'A5B7A444E17B509095D5AE9810E557C379214907676F84DEE1613A70F1C877B1'
    'layout/spectrogram_plot.xml' = '35AD70F95F396C2CD9D97FDE50E17FC9FD35237C22522B21BD62CA281CBAD6DB'
    'layout/spectrogram_preview.xml' = '7F18A959A17A416277E1171DC824B2B0C422ACC83C55A5A8F3ABFE607C191FCF'
}

# Source line -> [expected branch count, impossible outcomes].
# Only a branch-free line with a zero pair is excluded as an entire line.
$rules = @{
    'SpectrogramLevels.java' = @{ 196 = @(2,1) }
    'SpectrogramMetadataCache.java' = @{ 245 = @(4,2) }
    'SpectrogramCompareDialog.java' = @{ 171 = @(2,1); 178 = @(2,1) }
    'SpectrogramSearchDialog.java' = @{ 187 = @(4,1); 431 = @(4,1); 440 = @(8,1); 497 = @(4,1); 628 = @(6,1); 653 = @(2,1) }
    'SpectrogramSelectionPreview.java' = @{ 127 = @(8,1) }
    'SpectrogramColors.java' = @{
        83 = @(4,1); 90 = @(10,4); 92 = @(2,1); 156 = @(4,1); 619 = @(2,1)
    }
    'SpectrogramRecorder.java' = @{
        350 = @(4,1); 553 = @(4,2); 558 = @(2,1); 612 = @(6,1); 613 = @(8,2)
    }
    'SpectrogramIntervals.java' = @{ 209 = @(6,1); 272 = @(2,1); 383 = @(8,1); 398 = @(4,1) }
    'SpectrogramBandDialog.java' = @{ 147 = @(4,1) }
    'SpectrogramChartsView.java' = @{ 180 = @(2,1) }
    'SpectrogramRatePlot.java' = @{ 200 = @(4,1); 301 = @(8,1); 360 = @(10,1) }
    'AtomSpectraSpectrogramSettings.java' = @{ 146 = @(2,1); 167 = @(2,1) }
    'SpectrogramDisplay.java' = @{ 175 = @(8,1); 198 = @(4,1) }
    'SpectrogramLoader.java' = @{
        102 = @(4,1); 106 = @(6,2); 267 = @(4,2); 282 = @(4,1); 323 = @(4,1); 324 = @(2,1)
    }
    'SpectrogramPicker.java' = @{
        389 = @(8,1); 524 = @(8,1); 678 = @(2,1); 841 = @(2,1); 866 = @(8,1); 873 = @(4,1); 895 = @(6,1)
    }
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
    'AtomSpectraSpectrogram.java' = @{
        153 = @(2,1); 214 = @(4,1); 225 = @(2,1); 267 = @(6,1); 318 = @(4,1); 327 = @(4,1)
        337 = @(2,1); 338 = @(0,0)
        340 = @(4,1); 341 = @(6,1); 407 = @(4,1); 439 = @(4,1); 456 = @(6,1); 475 = @(4,1)
        1200 = @(4,2); 1282 = @(6,1); 1342 = @(4,1); 1343 = @(2,1); 1442 = @(2,1)
        1494 = @(2,1); 1515 = @(2,1); 1579 = @(4,1); 1580 = @(6,1); 1733 = @(2,1); 1757 = @(2,1)
    }
    'SpectrogramRecovery.java' = @{ 83 = @(2,1); 110 = @(4,1); 113 = @(6,1) }
    'SpectrogramStorage.java' = @{
        111 = @(6,1); 351 = @(2,1); 361 = @(2,1); 368 = @(2,1); 449 = @(2,1)
        524 = @(4,1); 525 = @(2,1); 724 = @(2,1); 727 = @(6,1); 773 = @(2,1); 808 = @(10,4)
    }
    'SpectrogramProbe.java' = @{ 117 = @(4,1) }
    'AtomSpectraSpectrogramPreviewView.java' = @{
        62 = @(10,2); 65 = @(2,1); 640 = @(4,1); 720 = @(4,1); 787 = @(2,1)
    }
    'AtomSpectraSpectrogramData.java' = @{ 217 = @(0,0); 238 = @(2,1) }
    'SpectrogramNavigator.java' = @{
        81 = @(12,1); 584 = @(10,4); 590 = @(8,1); 716 = @(10,3); 888 = @(6,1)
        840 = @(2,1); 841 = @(0,0); 842 = @(0,0); 843 = @(0,0)
    }
    'AtomSpectraSpectrogramView.java' = @{
        782 = @(8,1); 838 = @(4,1); 1247 = @(10,1); 1393 = @(8,1); 1696 = @(14,2)
        493 = @(4,1); 535 = @(10,2); 609 = @(2,1); 848 = @(6,1); 915 = @(2,1); 1050 = @(2,1)
        1249 = @(6,1); 1283 = @(10,2); 1287 = @(6,1); 1295 = @(6,1); 1379 = @(12,1); 1508 = @(6,1); 1515 = @(4,1)
        1733 = @(5,1); 1743 = @(0,0); 1761 = @(5,1); 1780 = @(4,1); 1812 = @(2,1); 1813 = @(0,0)
        1837 = @(10,2); 1840 = @(4,1); 1905 = @(4,1); 1906 = @(2,1); 1907 = @(0,0); 1908 = @(0,0)
        2910 = @(4,1); 3439 = @(4,1); 3676 = @(6,1)
        1946 = @(2,1); 1961 = @(0,0); 1962 = @(0,0)
        2404 = @(6,1); 2435 = @(4,1); 2453 = @(2,1); 2454 = @(0,0); 2465 = @(8,2); 2516 = @(6,1)
        2633 = @(4,1); 2680 = @(6,1); 2688 = @(6,1); 2889 = @(4,1)
        3060 = @(4,2); 3061 = @(0,0); 3062 = @(0,0); 3097 = @(18,4)
        3249 = @(6,2); 3266 = @(2,1); 3391 = @(6,2); 3491 = @(6,2); 3510 = @(2,1); 3511 = @(0,0); 3624 = @(8,1)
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

function Get-SpectrogramSourceDirectories([string]$Source, [string[]]$Scopes) {
    if (!$Source.StartsWith('aswf8/')) { return 'app/src/main/java' }
    if ('Full' -in $Scopes -or 'MultiApi' -in $Scopes) { 'app/build/generated/source/aswf8' }
    if ('E2E' -in $Scopes) { 'app/build/spectrogramE2E/generated/source/aswf8' }
}

function Assert-DocumentFileContract([int]$MinSdk, [string]$Version) {
    if ($MinSdk -lt 21 -or $Version -cne '1.0.0') {
        throw "Review DocumentFile factories for minSdk $MinSdk and AndroidX $Version"
    }
}

function Assert-SpectrogramSources {
    # Check the resolved runtime dependency in each APK, including transitive upgrades.
    $builds = @(
        if ('Full' -in $Scope -or 'MultiApi' -in $Scope) { "$root/app/build" }
        if ('E2E' -in $Scope) { "$root/app/build/spectrogramE2E" }
    )
    foreach ($build in $builds) {
        $manifest = [xml][IO.File]::ReadAllText("$build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
        $apk = [IO.Compression.ZipFile]::OpenRead("$build/outputs/apk/debug/app-debug.apk")
        try {
            $entry = $apk.GetEntry('META-INF/androidx.documentfile_documentfile.version')
            if (!$entry) { throw "Missing DocumentFile version in $build" }
            $reader = [IO.StreamReader]::new($entry.Open())
            try { Assert-DocumentFileContract $manifest.manifest.'uses-sdk'.minSdkVersion $reader.ReadToEnd().Trim() }
            finally { $reader.Dispose() }
        } finally { $apk.Dispose() }
    }
    # A new layout qualifier can invalidate a view lookup even if the old XML is unchanged.
    $names = $layoutHashes.Keys | ForEach-Object { Split-Path $_ -Leaf }
    $layouts = @(Get-ChildItem "$root/app/src/main/res/layout*/*.xml" -File | Where-Object Name -in $names)
    if ($layouts.Count -ne $layoutHashes.Count) { throw 'Review spectrogram layout variants' }
    foreach ($layout in $layouts) {
        $key = "$($layout.Directory.Name)/$($layout.Name)"
        $content = [IO.File]::ReadAllText($layout.FullName).Replace("`r`n", "`n")
        if ((Get-SpectrogramDigest $content) -ne $layoutHashes[$key]) {
            throw "Review reachability for changed layout $key"
        }
    }
    $sources = $hashes + $supportHashes
    foreach ($source in $sources.Keys) {
        foreach ($dir in Get-SpectrogramSourceDirectories $source $Scope) {
            $content = [IO.File]::ReadAllText("$root/$dir/$source").Replace("`r`n", "`n")
            if ((Get-SpectrogramDigest $content) -ne $sources[$source]) {
                throw "Review reachability for changed source $source in $dir"
            }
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
