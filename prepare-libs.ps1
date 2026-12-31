param([string]$Mods)
$ErrorActionPreference = 'Stop'
if ($Mods) { python "$PSScriptRoot/prepare_libs.py" $Mods }
else { python "$PSScriptRoot/prepare_libs.py" }
if ($LASTEXITCODE) { throw 'Could not prepare dependencies' }
