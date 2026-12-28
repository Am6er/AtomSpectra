param(
    [ValidateSet('generate','measure','all')][string]$Mode = 'all',
    [string]$Work = 'D:/Dev/atomspectra-aswf-bench'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
New-Item -ItemType Directory -Force $Work | Out-Null
$json = (Get-ChildItem "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json" -Recurse -Filter '*.jar' | Select-Object -First 1).FullName
if (!$json) { throw 'org.json jar not found in Gradle cache' }
$android = "$HOME/AppData/Local/Android/Sdk/platforms/android-34/android.jar"
$classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
$rSource = "$root/app/build/intermediates/compile_and_runtime_not_namespaced_r_class_jar/debug/processDebugResources/R.jar"
if (!(Test-Path $classes) -or !(Test-Path $rSource)) { throw 'First build :app:assembleDebug to obtain application classes and resources' }
# Keep Gradle outputs unlocked while javac and the JVM run.
$r = "$Work/R.jar"
Copy-Item $rSource $r -Force
$core = (Get-ChildItem "$HOME/.gradle/caches/modules-2/files-2.1/androidx.core/core" -Recurse -Filter '*.aar' | Sort-Object FullName -Descending | Select-Object -First 1).FullName
if (!$core) { throw 'AndroidX core AAR not found' }
$zip = "$Work/core.zip"
Copy-Item $core $zip -Force
Expand-Archive $zip "$Work/core" -Force
$cp = "$Work/benchmark-classes17;$classes;$r;$Work/core/classes.jar;$json;$android"
New-Item -ItemType Directory -Force "$Work/benchmark-classes17" | Out-Null
$src = "$root/app/src/main/java"
$files = @(Get-ChildItem "$src/aswf","$src/aswf/common","$root/app/build/generated/source/aswf8/aswf8" -Filter '*.java' | ForEach-Object FullName)
$files += @('SpectrogramFrame','SpectrogramBand','SpectrogramReader','SpectrogramRangeExporter','SpectrogramWindowLoader','SpectrogramMemory','SpectrogramArchive','AtomSpectraSpectrogramData','RowTelemetry','CancellationToken','SpectrogramCatalog') | ForEach-Object { "$src/org/fe57/atomspectra/$_.java" }
$files += "$PSScriptRoot/YearBenchmark.java"
& "$env:JAVA_HOME/bin/javac.exe" -encoding UTF-8 -cp $cp -d "$Work/benchmark-classes17" $files
if ($LASTEXITCODE) { throw 'javac failed' }
foreach ($step in @(60, 10, 5)) {
    $file = if ($step -eq 5) { "$Work/year-v8-large.aswf" } else { "$Work/year-v8-$step.aswf" }
    if ($Mode -eq 'generate' -or ($Mode -eq 'all' -and !(Test-Path $file))) {
        & "$env:JAVA_HOME/bin/java.exe" -Xmx192m -cp $cp org.fe57.atomspectra.YearBenchmark generate $file $step
        if ($LASTEXITCODE) { throw 'Generation failed; remove incomplete file explicitly before retry' }
    }
    if ($Mode -ne 'generate') {
        & "$env:JAVA_HOME/bin/java.exe" -Xmx192m -cp $cp org.fe57.atomspectra.YearBenchmark measure $file $step
        if ($LASTEXITCODE) { throw 'Measurement failed' }
    }
}
