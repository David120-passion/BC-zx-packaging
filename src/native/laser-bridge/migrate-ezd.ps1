param(
    [Parameter(Mandatory=$true)][string]$SourceDirectory,
    [Parameter(Mandatory=$true)][string]$OutputDirectory,
    [string]$SdkDirectory = (Join-Path $PSScriptRoot '../../main/laser-sdk'),
    [switch]$Offline,
    [string]$BridgeSourceDirectory = $PSScriptRoot
)

$ErrorActionPreference = 'Stop'
$source = (Resolve-Path -LiteralPath $SourceDirectory).Path
$sdk = (Resolve-Path -LiteralPath $SdkDirectory).Path
$output = [IO.Path]::GetFullPath($ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory))
if (Test-Path -LiteralPath $output) { throw "Choose a new output directory: $output" }

$maps = @{
 '16' = @{text_5='serialNo';text_9='expiryDate_yy_MM_dd';barcode_11='gs1_10__90';human_11_01_value='diNo';human_11_11_value='productionDate_1_yyMMdd';human_11_17_value='expiryDate_1_yyMMdd';human_11_10_value='serialNo_1';text_17='productionDate_yy_MM_dd'}
 '17' = @{}
 '30' = @{barcode_1='gs1_21__90';power='power';serial_text='serialNo';production_date='productionDate';expiry_date='expiryDate';di_value='diNo';production_value='productionDate_1_yyMMdd';expiry_value='expiryDate_1_yyMMdd';serial_value='serialNo_1'}
 '31' = @{power_value='power'}
 '32' = @{barcode_1='gs1_21__90';human_1_01_value='diNo';human_1_11_value='productionDate_1_yyMMdd';human_1_17_value='expiryDate_1_yyMMdd';human_1_21_value='serialNo';text_7='power';text_8='serialNo_1';text_10='productionDate';text_12='expiryDate'}
 '33' = @{text_20='power'}
 '35' = @{text_20='power'}
}
$maps['34'] = $maps['32']
$serial = '2607301629'
$gs1Prefix = [string][char]29 + '01069123456789011124022917311209'
$sampleText = @{
    diNo='06912345678901'; serialNo=$serial; serialNo_1=$serial; power='+20.0D'
    productionDate='2024-02-29'; productionDate_1_yyMMdd='240229'; productionDate_yy_MM_dd='24-02-29'
    expiryDate='2031-12-09'; expiryDate_1_yyMMdd='311209'; expiryDate_yy_MM_dd='31-12-09'
    gs1_10__90=($gs1Prefix + '10' + $serial); gs1_21__90=($gs1Prefix + '21' + $serial)
}

$files = @(Get-ChildItem -LiteralPath $source -File -Filter '*.ezd' | Sort-Object Name)
$prefixes = @($files | ForEach-Object { ($_.Name -split '-', 2)[0] })
if ($files.Count -ne $maps.Count -or @(Compare-Object ($maps.Keys | Sort-Object) ($prefixes | Sort-Object)).Count) {
    throw 'The source must contain the eight templates with prefixes 16, 17, and 30 through 35.'
}

$stage = Join-Path ([IO.Path]::GetTempPath()) ('iol-ezd-migrate-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $output, $stage
$report = [ordered]@{
    source = $source
    sdk = $sdk
    sdkTestMode = $Offline.IsPresent
    method = 'lmc1_ChangeEntName / lmc1_SaveEntLibToFile and SDK reload'
    mappingsByPrefix = $maps
    files = @()
}
$process = $null
$writer = $null
$id = 0

function Invoke-Bridge([string]$Command, [hashtable]$Arguments = @{}) {
    $script:id++
    $writer.WriteLine((@{id=$id; cmd=$Command; params=$Arguments} | ConvertTo-Json -Compress -Depth 8))
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    do {
        $remaining = [Math]::Max(0, ($deadline - [DateTime]::UtcNow).TotalMilliseconds)
        $read = $process.StandardOutput.ReadLineAsync()
        if (!$read.Wait([int]$remaining) -or $null -eq $read.Result) { throw "Bridge unavailable during $Command" }
        $response = $read.Result | ConvertFrom-Json
        if ($response.event -eq 'initDiagnostic') { [Console]::WriteLine($response.data.message) }
    } while ($response.event)
    if (!$response.ok -or $response.id -ne $id) { throw "$($Command): $($response.error.message)" }
    return $response.result
}

try {
    $csc = Join-Path $env:WINDIR 'Microsoft.NET/Framework/v4.0.30319/csc.exe'
    Copy-Item -LiteralPath (Join-Path $BridgeSourceDirectory 'LaserBridge.cs'), (Join-Path $BridgeSourceDirectory 'EzdMigration.cs') -Destination $stage
    Push-Location $stage
    try {
        & $csc /nologo /platform:x86 /define:EZD_MIGRATION /r:System.Web.Extensions.dll /r:System.Drawing.dll /out:EzdMigration.exe LaserBridge.cs EzdMigration.cs
        if ($LASTEXITCODE) { throw "Migration bridge compilation failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = Join-Path $stage 'EzdMigration.exe'
    $start.WorkingDirectory = $sdk
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    $process = [Diagnostics.Process]::Start($start)
    $writer = [IO.StreamWriter]::new($process.StandardInput.BaseStream, [Text.UTF8Encoding]::new($false))
    $writer.AutoFlush = $true
    $null = Invoke-Bridge init @{sdkPath=$sdk; testMode=$Offline.IsPresent; initTimeoutMs=33000}

    foreach ($file in $files) {
        $prefix = ($file.Name -split '-', 2)[0]
        $map = $maps[$prefix]
        $entry = [ordered]@{file=$file.Name; mapping=$map; verified=$false}
        $report.files += $entry
        try {
            $inputCopy = Join-Path $stage "$prefix-input.ezd"
            $outputCopy = Join-Path $stage "$prefix-output.ezd"
            $entry.sourceSha256 = (Get-FileHash -LiteralPath $file.FullName).Hash
            Copy-Item -LiteralPath $file.FullName -Destination $inputCopy
            $null = Invoke-Bridge load @{templatePath=$inputCopy}
            $before = @( (Invoke-Bridge migrationSnapshot).entities )
            $preview = (Invoke-Bridge preview).png
            $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            foreach ($entity in $before) {
                if (!$seen.Add($entity.name)) { throw "Duplicate entity: $($entity.name)" }
            }
            foreach ($mapping in $map.GetEnumerator()) {
                if (!$seen.Contains($mapping.Key)) { throw "Missing entity: $($mapping.Key)" }
                if ($mapping.Key -ceq $mapping.Value) { continue }
                if (!$seen.Add($mapping.Value)) { throw "Destination name exists: $($mapping.Value)" }
                $null = Invoke-Bridge migrationRename @{name=$mapping.Key; newName=$mapping.Value}
            }
            if ($map.Count) { $null = Invoke-Bridge migrationSave @{path=$outputCopy} }
            else { Copy-Item -LiteralPath $inputCopy -Destination $outputCopy }

            $null = Invoke-Bridge load @{templatePath=$outputCopy}
            $after = @( (Invoke-Bridge migrationSnapshot).entities )
            if ($before.Count -ne $after.Count) { throw 'Entity count changed' }
            for ($i = 0; $i -lt $before.Count; $i++) {
                $original = $before[$i]
                $oldName = $original.name
                foreach ($mapping in $map.GetEnumerator()) {
                    if ($oldName -ceq $mapping.Key) { $original.name = $mapping.Value; break }
                }
                if (($original | ConvertTo-Json -Compress) -cne ($after[$i] | ConvertTo-Json -Compress)) {
                    throw "Entity changed at index ${i}: $oldName"
                }
            }
            if ($preview -cne (Invoke-Bridge preview).png) { throw 'SDK preview changed' }
            $entry.outputSha256 = (Get-FileHash -LiteralPath $outputCopy).Hash
            if ($entry.sourceSha256 -cne (Get-FileHash -LiteralPath $file.FullName).Hash) { throw 'Source SHA-256 changed' }
            if (!$map.Count -and $entry.sourceSha256 -cne $entry.outputSha256) { throw 'Unchanged file is not byte-identical' }
            $entry.dynamicReadback = @()
            if ($map.Count) {
                foreach ($name in $map.Values) {
                    $null = Invoke-Bridge change @{name=$name; text=$sampleText[$name]}
                }
                $readback = @((Invoke-Bridge entities).entities)
                if ($after.Count -ne $readback.Count) { throw 'Entity count changed during sample write' }
                for ($i = 0; $i -lt $after.Count; $i++) {
                    $entity = $after[$i]
                    $actual = $readback[$i]
                    $expected = $entity.text
                    if ($map.Values -ccontains $entity.name) { $expected = $sampleText[$entity.name] }
                    if ($entity.name -cne $actual.name -or $expected -cne $actual.text) {
                        throw "Sample write readback mismatch: $($entity.name)"
                    }
                }
                if ($entry.outputSha256 -cne (Get-FileHash -LiteralPath $outputCopy).Hash) {
                    throw 'Sample write changed the saved EZD'
                }
                $entry.dynamicReadback = @($map.Values | Sort-Object)
            }
            Copy-Item -LiteralPath $outputCopy -Destination (Join-Path $output $file.Name)
            $entry.checked = @('name','order','text','bounds and Z','pen','SDK preview')
            $entry.entities = $after
            $entry.verified = $true
            [Console]::WriteLine("Verified $($file.Name)")
        } catch {
            $entry.error = $_.Exception.Message
            [Console]::Error.WriteLine("$($file.Name): $($entry.error)")
            if ($process.HasExited) { throw }
        }
    }
    if (@($report.files | Where-Object { !$_.verified }).Count) { throw 'One or more templates failed verification' }
} catch {
    $report.error = $_.Exception.Message
    throw
} finally {
    $report | ConvertTo-Json -Depth 12 | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $output 'verification.json')
    if ($null -ne $writer) { $writer.Dispose() }
    if ($null -ne $process) {
        if (!$process.WaitForExit(2000)) { $process.Kill(); $process.WaitForExit() }
        $process.Dispose()
    }
    foreach ($artifact in Get-ChildItem -LiteralPath $stage -File) { Remove-Item -LiteralPath $artifact.FullName }
    Remove-Item -LiteralPath $stage
    [Console]::WriteLine("Verification report: $output")
}
