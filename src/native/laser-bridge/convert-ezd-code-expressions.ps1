[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$SourceDirectory,
    [Parameter(Mandatory = $true)][string]$OutputDirectory,
    [Parameter(Mandatory = $true)][string]$SdkDirectory,
    [string]$BridgePath = (Join-Path $PSScriptRoot 'EzdMigrationBridge.exe')
)

$ErrorActionPreference = 'Stop'
$source = (Resolve-Path -LiteralPath $SourceDirectory).Path
$sdk = (Resolve-Path -LiteralPath $SdkDirectory).Path
$bridgeExe = (Resolve-Path -LiteralPath $BridgePath).Path
$output = [IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory))
if (Test-Path -LiteralPath $output) { throw 'Choose a new output directory.' }
foreach ($required in 'MarkEzd.dll', 'EZCAD.CFG') {
    if (!(Test-Path -LiteralPath (Join-Path $sdk $required) -PathType Leaf)) {
        throw "SDK directory is missing $required."
    }
}
$templates = @(Get-ChildItem -LiteralPath $source -File -Filter '*.ezd' | Sort-Object Name)
if (!$templates.Count) { throw 'No EZD files found in the source directory.' }

function Send-ConversionBridgeCommand {
    param(
        [ValidateSet('init', 'load', 'preview', 'migrationSnapshot', 'migrationRename', 'migrationSave')]
        [string]$Command,
        [hashtable]$Parameters = @{}
    )
    $script:requestId++
    $writer.WriteLine((@{id=$requestId; cmd=$Command; params=$Parameters} | ConvertTo-Json -Compress -Depth 8))
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    while ($true) {
        $line = $process.StandardOutput.ReadLineAsync()
        if (!$line.Wait([int][Math]::Max(0, ($deadline - [DateTime]::UtcNow).TotalMilliseconds)) -or
                $null -eq $line.Result) { throw "EZD bridge unavailable during $Command." }
        $response = $line.Result | ConvertFrom-Json
        if ($response.event) { continue }
        if ($response.id -ne $requestId -or !$response.ok) { throw "${Command}: $($response.error.message)" }
        return $response.result
    }
}

function Get-EzdFileHash([string]$Path) {
    $algorithm = [Security.Cryptography.SHA256]::Create()
    $stream = [IO.File]::OpenRead($Path)
    try {
        return [BitConverter]::ToString($algorithm.ComputeHash($stream)).Replace('-', '')
    } finally {
        $stream.Dispose()
        $algorithm.Dispose()
    }
}

$outputParent = [IO.Path]::GetDirectoryName($output)
if (!(Test-Path -LiteralPath $outputParent -PathType Container)) { throw 'The output parent directory must exist.' }
$staging = Join-Path $outputParent ('.ezd-expression-' + [guid]::NewGuid().ToString('N'))
$publish = Join-Path $staging 'templates'
$sdkWork = Join-Path ([IO.Path]::GetTempPath()) ('iol-ezd-expression-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $staging, $publish
$utf8 = [Text.UTF8Encoding]::new($false)
$requestId = 0
$process = $null
$writer = $null
$report = @()

try {
    $null = New-Item -ItemType Directory -Path $sdkWork
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $bridgeExe
    $start.WorkingDirectory = $sdk
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.StandardOutputEncoding = $utf8
    $process = [Diagnostics.Process]::Start($start)
    $writer = [IO.StreamWriter]::new($process.StandardInput.BaseStream, $utf8)
    $writer.AutoFlush = $true
    $null = Send-ConversionBridgeCommand init @{sdkPath=$sdk; testMode=$false; initTimeoutMs=33000}

    foreach ($template in $templates) {
        $inputCopy = Join-Path $sdkWork 'input.ezd'
        $outputCopy = Join-Path $sdkWork 'output.ezd'
        $destination = Join-Path $publish $template.Name
        $sidecar = "$($template.FullName).gs1.json"
        $sourceHash = Get-EzdFileHash $template.FullName
        [IO.File]::Copy($template.FullName, $inputCopy, $true)
        $null = Send-ConversionBridgeCommand load @{templatePath=$inputCopy}
        $before = @((Send-ConversionBridgeCommand migrationSnapshot).entities)
        $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($object in $before) {
            if (!$names.Add($object.name)) { throw "Duplicate object in $($template.Name): $($object.name)" }
        }

        $rules = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
        if (Test-Path -LiteralPath $sidecar -PathType Leaf) {
            $stored = Get-Content -LiteralPath $sidecar -Encoding UTF8 -Raw | ConvertFrom-Json
            foreach ($entry in $stored.PSObject.Properties) { $rules[$entry.Name] = $entry.Value }
        }
        $renamed = [ordered]@{}
        $legacyObjects = @($before | Where-Object { $_.name -cmatch '^gs1_(10|21)__90$' })
        $originalPreview = if ($legacyObjects.Count) { (Send-ConversionBridgeCommand preview).png }
        $nextNumber = 1
        foreach ($object in $legacyObjects) {
            if ($null -eq $object.text) { throw "Object is not editable: $($object.name)" }
            $oldName = $object.name
            while ($true) {
                $newName = if ($nextNumber -eq 1) { 'udiCode' } else { "udiCode$nextNumber" }
                $nextNumber++
                if (!$rules.Contains($newName) -and $names.Add($newName)) { break }
            }
            $ai = if ($oldName -ceq 'gs1_10__90') { '10' } else { '21' }
            $variable = if ($ai -eq '10') { 'lotNo' } else { 'serialNo' }
            if ($rules.Contains($oldName)) {
                $rules[$newName] = $rules[$oldName]
                $rules.Remove($oldName)
            } else {
                $prefix = '(01){{diNo}}(11){{productionDate}}(17){{expiryDate}}'
                $rules[$newName] = @{expression=($prefix + "($ai)" + '{{' + $variable + '}}'); rotation=90}
            }
            $null = Send-ConversionBridgeCommand migrationRename @{name=$oldName; newName=$newName}
            $renamed[$oldName] = $newName
            $object.name = $newName
        }

        if ($renamed.Count) {
            [IO.File]::Delete($outputCopy)
            $null = Send-ConversionBridgeCommand migrationSave @{path=$outputCopy}
            $null = Send-ConversionBridgeCommand load @{templatePath=$outputCopy}
            $after = @((Send-ConversionBridgeCommand migrationSnapshot).entities)
            if ((ConvertTo-Json -InputObject $before -Depth 10 -Compress) -cne
                    (ConvertTo-Json -InputObject $after -Depth 10 -Compress)) {
                throw "Object readback changed unexpectedly: $($template.Name)"
            }
            if ($originalPreview -cne (Send-ConversionBridgeCommand preview).png) {
                throw "Template preview changed: $($template.Name)"
            }
            [IO.File]::Copy($outputCopy, $destination)
        } else {
            [IO.File]::Copy($inputCopy, $destination)
        }
        if ($rules.Count) {
            [IO.File]::WriteAllText("$destination.gs1.json", ($rules | ConvertTo-Json -Depth 8), $utf8)
        }
        if ((Get-EzdFileHash $template.FullName) -ne $sourceHash) {
            throw "Source file changed during verification: $($template.Name)"
        }
        $report += [ordered]@{file=$template.Name; renamed=$renamed; sourceSha256=$sourceHash;
            outputSha256=(Get-EzdFileHash $destination)}
        [Console]::WriteLine("$($template.Name) - renamed $($renamed.Count) object(s)")
    }
    [IO.File]::WriteAllText((Join-Path $publish 'conversion-report.json'),
        (ConvertTo-Json -InputObject $report -Depth 8), $utf8)
    [IO.Directory]::Move($publish, $output)
    [Console]::WriteLine("Verified templates: $output")
} finally {
    if ($null -ne $writer) { $writer.Dispose() }
    if ($null -ne $process) {
        if (!$process.WaitForExit(2000)) { $process.Kill(); $process.WaitForExit() }
        $process.Dispose()
    }
    # Remove only the files and directories created by this invocation.
    if ([IO.Directory]::Exists($publish)) {
        foreach ($file in [IO.Directory]::EnumerateFiles($publish)) { [IO.File]::Delete($file) }
        [IO.Directory]::Delete($publish)
    }
    if ([IO.Directory]::Exists($staging)) { [IO.Directory]::Delete($staging) }
    if ([IO.Directory]::Exists($sdkWork)) {
        [IO.File]::Delete((Join-Path $sdkWork 'input.ezd'))
        [IO.File]::Delete((Join-Path $sdkWork 'output.ezd'))
        [IO.Directory]::Delete($sdkWork)
    }
}
