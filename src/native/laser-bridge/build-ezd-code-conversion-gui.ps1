$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../..')).Path
$target = Join-Path $repo 'target'
$kit = Join-Path $target 'EZD-code-conversion'
$null = New-Item -ItemType Directory -Path $kit -Force
$exe = Join-Path $target 'EZCAD2-CodeExpression-Conversion.exe'
$bridge = Join-Path $kit 'EzdMigrationBridge.exe'
$script = Join-Path $PSScriptRoot 'convert-ezd-code-expressions.ps1'
$csc = Join-Path $env:WINDIR 'Microsoft.NET/Framework/v4.0.30319/csc.exe'

Push-Location $PSScriptRoot
try {
    & $csc /nologo /target:exe /platform:x86 /optimize+ /define:EZD_MIGRATION /codepage:65001 /r:System.Web.Extensions.dll /r:System.Drawing.dll "/out:$bridge" LaserBridge.cs EzdMigration.cs
    if ($LASTEXITCODE) { throw "Migration bridge compilation failed ($LASTEXITCODE)." }
    & $csc /nologo /target:winexe /optimize+ /define:EZD_CODE_EXPRESSIONS /codepage:65001 /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll "/out:$exe" "/resource:$bridge,EzdMigrationBridge.exe" EzdMigrationWindow.cs EzdMigrationRunner.cs EzdCodeExpressionMigration.cs
    if ($LASTEXITCODE) { throw "Conversion window compilation failed ($LASTEXITCODE)." }
} finally { Pop-Location }

Copy-Item -LiteralPath $script -Destination $kit -Force
Compress-Archive -LiteralPath $exe -DestinationPath (Join-Path $target 'EZD-code-conversion-GUI.zip') -Force
Write-Host $exe
