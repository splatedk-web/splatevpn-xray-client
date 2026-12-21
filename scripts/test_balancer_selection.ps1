param([switch]$Device, [switch]$Live)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    & .\gradlew.bat :app:testDebugUnitTest --tests '*MultiServiceSelectionTest' --tests '*CandidateMeasurementTest' --tests '*BalancerPreferencesTest' --tests '*QuickServerSelectionTest' --tests '*QuickServerListSnapshotTest' --tests '*ServerSelectionTest' --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Balancer unit tests failed' }
    if ($Device) {
        $classes = 'com.danieldk.splatevpn.ui.components.BalancerQuickControlsTest,com.danieldk.splatevpn.ui.screens.QuickServerPickerTest,com.danieldk.splatevpn.data.MultiServiceSettingsTest,com.danieldk.splatevpn.data.BackupRestoreTest#multipleServicesAndPreferredCountryRoundTripThroughBackup'
        if ($Live) { $classes += ',com.danieldk.splatevpn.data.CandidateExitCountryNativeTest' }
        & .\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes" --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Balancer device tests failed' }
    }
} finally { Pop-Location }
