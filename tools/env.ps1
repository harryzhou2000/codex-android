# Dot-source before running the wrapper with a checkout-local Windows toolchain.
$toolRoot = Join-Path (Split-Path $PSScriptRoot -Parent) '.toolchain'
$jdk = Get-ChildItem -Path $toolRoot -Filter 'jdk*' -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'bin/javac.exe') } | Select-Object -First 1
if (!$jdk) { throw 'Unpack a JDK 17 directory under .toolchain first.' }
$env:JAVA_HOME = $jdk.FullName
$env:ANDROID_HOME = Join-Path $toolRoot 'sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = Join-Path $toolRoot 'android-user'
$env:ANDROID_AVD_HOME = Join-Path $env:ANDROID_USER_HOME 'avd'
$env:ANDROID_EMULATOR_HOME = $env:ANDROID_USER_HOME
$env:GRADLE_USER_HOME = Join-Path $toolRoot 'gradle-home'
$env:KOTLIN_HOME = Join-Path $toolRoot 'kotlin'
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\cmdline-tools\latest\bin;$env:ANDROID_HOME\platform-tools;$env:ANDROID_HOME\emulator;$env:Path"
New-Item -ItemType Directory -Force -Path $env:GRADLE_USER_HOME,$env:ANDROID_AVD_HOME | Out-Null
