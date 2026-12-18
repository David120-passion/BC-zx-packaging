$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$target = Join-Path $repo 'target'
$null = New-Item -ItemType Directory -Path $target -Force
$exe = Join-Path $target 'EZCAD2Migration.exe'
$bridge = Join-Path $target 'EzdMigrationBridge.exe'
$manifestFile = Join-Path $target 'MigrationManifest.json'
$csc = Join-Path $env:WINDIR 'Microsoft.NET/Framework/v4.0.30319/csc.exe'

# Use the same mapping and readback samples as the command-line tool.
$tokens = $null
$parseErrors = $null
$scriptPath = Join-Path $PSScriptRoot 'migrate-ezd.ps1'
$ast = [System.Management.Automation.Language.Parser]::ParseFile($scriptPath, [ref]$tokens, [ref]$parseErrors)
if ($parseErrors) { throw ($parseErrors | Out-String) }
$definitions = $ast.EndBlock.Statements | Where-Object {
    $_ -is [System.Management.Automation.Language.AssignmentStatementAst] -and
    $_.Left.Extent.Text -in '$maps', '$maps[''34'']', '$serial', '$gs1Prefix', '$sampleText'
}
. ([scriptblock]::Create($definitions.Extent.Text -join [Environment]::NewLine))
if ($maps.Count -ne 8 -or !$sampleText) { throw 'Migration rules are incomplete' }
$shortDates = @{productionDate_1='productionDate_1_yyMMdd'; expiryDate_1='expiryDate_1_yyMMdd'}
$recipeMaps = @{
    'R1-正面' = $shortDates + @{productionDate='productionDate_yy_MM_dd'; expiryDate='expiryDate_yy_MM_dd'}
    'R1-侧面' = @{}
    'R2-正面' = @{}
    'R2-侧面' = $shortDates
    'R3-正面' = @{}
    'R3-侧面' = $shortDates
    'R4-正面' = @{}
    'R4-侧面' = $shortDates
}
@{mappingsByPrefix=$maps; mappingsByRecipe=$recipeMaps; sampleText=$sampleText} | ConvertTo-Json -Depth 8 -Compress |
    Set-Content -LiteralPath $manifestFile -Encoding utf8

Push-Location $PSScriptRoot
try {
    & $csc /nologo /target:exe /platform:x86 /optimize+ /define:EZD_MIGRATION /codepage:65001 /r:System.Web.Extensions.dll /r:System.Drawing.dll /out:"$bridge" LaserBridge.cs EzdMigration.cs
    if ($LASTEXITCODE) { throw "Migration bridge compilation failed ($LASTEXITCODE)" }
    & $csc /nologo /target:winexe /optimize+ /codepage:65001 /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /out:"$exe" "/resource:$bridge,EzdMigrationBridge.exe" "/resource:$manifestFile,MigrationManifest.json" EzdMigrationWindow.cs EzdMigrationRunner.cs
    if ($LASTEXITCODE) { throw "Migration tool compilation failed ($LASTEXITCODE)" }
} finally { Pop-Location }

Compress-Archive -LiteralPath $exe -DestinationPath (Join-Path $target 'EZD-migration-GUI.zip') -Force
Write-Host $exe
