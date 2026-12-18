$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
$target = Join-Path $root 'target'
$package = Join-Path $target 'EZD-Side-Batch-Optimizer'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
$exe = Join-Path $package 'EZD-Side-Batch-Optimizer.exe'

New-Item -ItemType Directory -Path $package -Force | Out-Null
$source = 'Program.cs','Optimizer.cs','Sdk.cs','NativeFill.cs','TextFill.cs','BatchSide.cs' | ForEach-Object { Join-Path $PSScriptRoot $_ }
& $csc /nologo /warnaserror+ "/define:BATCH_SIDE,NATIVE_FILL,TEXT_FILL" /target:winexe /platform:x86 /optimize+ /codepage:65001 /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll "/out:$exe" $source
if ($LASTEXITCODE -ne 0) { throw "EZD optimizer build failed ($LASTEXITCODE)." }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $target 'EZD-Side-Batch-Optimizer.zip'
$temporaryZip = Join-Path $target ('ezd-optimizer-' + [Guid]::NewGuid().ToString('N') + '.zip')
try {
    [IO.Compression.ZipFile]::CreateFromDirectory($package, $temporaryZip, [IO.Compression.CompressionLevel]::Optimal, $false)
    Move-Item -LiteralPath $temporaryZip -Destination $zip -Force
}
finally {
    if (Test-Path -LiteralPath $temporaryZip) { Remove-Item -LiteralPath $temporaryZip }
}
Write-Output $exe
Write-Output $zip
