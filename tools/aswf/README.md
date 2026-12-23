# JVM ASWF year benchmark

Run from the repository root with PowerShell 7 and JAVA_HOME set to JDK 17 or newer. First build
`.\gradlew.bat :app:assembleDebug` to generate the v8 sources
and debug classes/resources. The script uses the cached org.json and AndroidX
core artifacts and Android SDK platform 34. No Gradle process runs during
measurement. The Android SDK jar supplies type definitions for unused UI
methods. The measured code uses the real reader, window loader, data model
and range exporter.

~~~powershell
.\tools\aswf\YearBenchmark.ps1 -Mode all
.\tools\aswf\YearBenchmark.ps1 -Mode measure
~~~

The default work directory is D:/Dev/atomspectra-aswf-bench. Use `-Work`
to change it. Generation requires approximately 10.3 GB free. Existing files
are reused by `all`. To regenerate, choose a new work directory. Generation
never overwrites an existing archive.

The three ASWF v8 mask 15 files have 1,024 channels and 60, 10 and 5 second rows.
Each row has 192 nonzero background channels. One extra peak of 1,000,000
counts appears halfway through each year in channel 777. Ten 256-row window requests per
size cycle through the beginning, midpoint and end. The loader cache is
retained between requests. Each request reports elapsed time and heap after
an explicit GC. The 5 ms heap sampler can miss short spikes. The OS file
cache is uncontrolled, so these timings do not measure cold disk access.
Each file is also summed independently with the production exporter.

## Windows JVM run, 23 December 2026

JVM maximum heap 192 MiB. The peak position and adjacent rows were verified
in all three files. The opening time includes reading the first and last
rows. Each window also prepares a frame with channel binning of two.

| Step | Rows | File bytes | Open | Sampled peak heap, bytes | Exact impulses | Sum time |
|---:|---:|---:|---:|---:|---:|---:|
| 60 s | 525,600 | 538,436,400 | 32.27 ms | 40,253,400 | 10,101,158,401,600 | 2.5 s |
| 10 s | 3,153,600 | 3,230,617,020 | 33.38 ms | 37,415,520 | 60,606,945,409,600 | 14.8 s |
| 5 s | 6,307,200 | 6,461,233,872 | 29.43 ms | 40,049,800 | 121,213,889,819,200 | 36.3 s |

These are desktop JVM measurements. Android heap, rendering, battery and
device latency are outside this benchmark.
