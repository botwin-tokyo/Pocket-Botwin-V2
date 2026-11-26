param([string[]]$Tasks = @(':app:assembleDebug'))
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    if (-not $env:JAVA_HOME) {
        $jdkCandidates = @(
            Get-ChildItem (Join-Path $env:USERPROFILE '.jdks') -Directory -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName
            Join-Path $env:ProgramFiles 'Android/Android Studio/jbr'
        )
        $jdk21 = $jdkCandidates | Where-Object {
            (Test-Path (Join-Path $_ 'bin/java.exe')) -and
            (Test-Path (Join-Path $_ 'lib/jvm.cfg')) -and
            (Test-Path (Join-Path $_ 'release')) -and
            (Select-String -LiteralPath (Join-Path $_ 'release') -Pattern '^JAVA_VERSION="21[.\"]' -Quiet)
        } | Select-Object -First 1
        if ($jdk21) { $env:JAVA_HOME = $jdk21 }
        else { throw 'Install JDK 21 under your .jdks directory or set JAVA_HOME to an installed JDK 21. Newer Android Studio versions may bundle a different Java version.' }
    }
    if (-not $env:ANDROID_HOME) {
        $installedSdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
        if (Test-Path $installedSdk) { $env:ANDROID_HOME = $installedSdk }
        else { throw 'Set ANDROID_HOME to your installed Android SDK.' }
    }
    $env:PYTHONUTF8 = '1'
    & ./gradlew.bat --dependency-verification strict @Tasks
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE." }
} finally { Pop-Location }
