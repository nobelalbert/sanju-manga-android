<#
.SYNOPSIS
    Automated Device Safety & Banking-Safe Policy Gate for Sanju Android Manga & Manhwa Reader.
.DESCRIPTION
    Audits the Sanju Android manifest, Kotlin/Java source tree, Gradle release configuration,
    GitHub Actions APK workflow, and (optionally) a compiled release APK's binary AndroidManifest.xml
    to ensure full compliance with the Banking-Safe Mobile Engineering Standard.
    Windows PowerShell 5.1 compatible. Exits 0 only if 100% of checks pass.
#>

[CmdletBinding()]
param(
    [string]$RepoRoot = '',
    [string]$ApkPath = ''
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    $RepoRoot = Split-Path -Parent $PSScriptRoot
}

$SanjuAppRoot = Join-Path $RepoRoot 'sanju-android-app'
$ManifestPath = Join-Path $SanjuAppRoot 'app\src\main\AndroidManifest.xml'
$GradlePath   = Join-Path $SanjuAppRoot 'app\build.gradle.kts'
$WorkflowPath = Join-Path $RepoRoot '.github\workflows\build-sanju-apk.yml'

$AndroidNs = 'http://schemas.android.com/apk/res/android'
$ExpectedPackage = 'com.sanju.manga'
$AllowedAndroidXPerm = 'com.sanju.manga.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'

$BannedManifestTokens = @(
    'BIND_ACCESSIBILITY_SERVICE',
    'AccessibilityService',
    'SYSTEM_ALERT_WINDOW',
    'BIND_DEVICE_ADMIN',
    'REQUEST_INSTALL_PACKAGES',
    'PACKAGE_USAGE_STATS',
    'WRITE_SETTINGS',
    'QUERY_ALL_PACKAGES',
    'READ_SMS',
    'RECEIVE_SMS',
    'BIND_NOTIFICATION_LISTENER_SERVICE',
    'BIND_VPN_SERVICE',
    'MANAGE_EXTERNAL_STORAGE'
)

$script:PassCount = 0
$script:FailCount = 0
$script:Failures  = New-Object System.Collections.Generic.List[string]

function Write-Section {
    param([string]$Title)
    Write-Host ''
    Write-Host "=== $Title ===" -ForegroundColor Cyan
}

function Assert-Check {
    param(
        [string]$Name,
        [bool]$Condition,
        [string]$Detail = ''
    )
    if ($Condition) {
        $script:PassCount++
        if ($Detail) {
            Write-Host "  [PASS] $Name ($Detail)" -ForegroundColor Green
        }
        else {
            Write-Host "  [PASS] $Name" -ForegroundColor Green
        }
    }
    else {
        $script:FailCount++
        $msg = if ($Detail) { "$Name -- $Detail" } else { $Name }
        $script:Failures.Add($msg)
        Write-Host "  [FAIL] $msg" -ForegroundColor Red
    }
}

function Read-Utf8Text {
    param([string]$Path)
    return [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
}

function Strip-XmlComments {
    param([string]$Text)
    return [regex]::Replace($Text, '<!--[\s\S]*?-->', '')
}

function Strip-CStyleComments {
    param([string]$Text)
    $noBlock = [regex]::Replace($Text, '/\*[\s\S]*?\*/', '')
    return [regex]::Replace($noBlock, '(?m)//.*$', '')
}

function Strip-YamlComments {
    param([string]$Text)
    $step1 = [regex]::Replace($Text, '(?m)^\s*#.*$', '')
    return [regex]::Replace($step1, '(?m)\s+#.*$', '')
}

function Get-BraceBlock {
    param(
        [string]$Source,
        [string]$HeaderPattern
    )
    $m = [regex]::Match($Source, $HeaderPattern)
    if (-not $m.Success) {
        return $null
    }
    $openIdx = $Source.IndexOf('{', $m.Index)
    if ($openIdx -lt 0) {
        return $null
    }
    $depth = 0
    for ($i = $openIdx; $i -lt $Source.Length; $i++) {
        $ch = $Source[$i]
        if ($ch -eq '{') {
            $depth++
        }
        elseif ($ch -eq '}') {
            $depth--
            if ($depth -eq 0) {
                return $Source.Substring($openIdx, ($i - $openIdx) + 1)
            }
        }
    }
    return $null
}

function Read-AxmlStringAt {
    param(
        [byte[]]$Bytes,
        [int]$Offset,
        [bool]$IsUtf8
    )
    if ($Offset -lt 0 -or $Offset -ge $Bytes.Length) {
        return ''
    }
    if ($IsUtf8) {
        $pos = $Offset
        # First length: UTF-16 code unit count (1 or 2 bytes)
        $u16Len = [int]$Bytes[$pos]
        $pos++
        if (($u16Len -band 0x80) -ne 0) {
            $pos++
        }
        # Second length: UTF-8 byte count (1 or 2 bytes)
        $u8Len = [int]$Bytes[$pos]
        $pos++
        if (($u8Len -band 0x80) -ne 0) {
            $u8Len = (($u8Len -band 0x7F) -shl 8) -bor [int]$Bytes[$pos]
            $pos++
        }
        if ($u8Len -le 0 -or ($pos + $u8Len) -gt $Bytes.Length) {
            return ''
        }
        return [System.Text.Encoding]::UTF8.GetString($Bytes, $pos, $u8Len)
    }
    else {
        $pos = $Offset
        $charLen = [int][System.BitConverter]::ToUInt16($Bytes, $pos)
        $pos += 2
        if (($charLen -band 0x8000) -ne 0) {
            $low = [int][System.BitConverter]::ToUInt16($Bytes, $pos)
            $pos += 2
            $charLen = (($charLen -band 0x7FFF) -shl 16) -bor $low
        }
        $byteLen = $charLen * 2
        if ($byteLen -le 0 -or ($pos + $byteLen) -gt $Bytes.Length) {
            return ''
        }
        return [System.Text.Encoding]::Unicode.GetString($Bytes, $pos, $byteLen)
    }
}

function Parse-AndroidBinaryManifest {
    param([byte[]]$Bytes)

    if ($Bytes.Length -lt 8) {
        throw 'AndroidManifest.xml binary payload is too short to be valid AXML.'
    }

    $rootType = [System.BitConverter]::ToUInt16($Bytes, 0)
    $rootHeaderSize = [System.BitConverter]::ToUInt16($Bytes, 2)
    $rootSize = [System.BitConverter]::ToUInt32($Bytes, 4)

    if ($rootType -ne 0x0003) {
        throw ("Unexpected AXML root chunk type: 0x{0:X4} (expected 0x0003)" -f $rootType)
    }

    $stringPool = New-Object System.Collections.Generic.List[string]
    $resourceIds = New-Object System.Collections.Generic.List[uint32]
    $permissions = New-Object System.Collections.Generic.List[string]
    $serviceCount = 0
    $packageName = ''
    $hasAllowBackup = $false
    $allowBackupVal = $null
    $hasCleartext = $false
    $cleartextVal = $null
    $hasDebuggable = $false
    $debuggableVal = $null

    $pos = [int]$rootHeaderSize
    $limit = [Math]::Min([int]$rootSize, $Bytes.Length)

    while (($pos + 8) -le $limit) {
        $chunkType = [System.BitConverter]::ToUInt16($Bytes, $pos)
        $chunkHeaderSize = [System.BitConverter]::ToUInt16($Bytes, $pos + 2)
        $chunkSize = [int][System.BitConverter]::ToUInt32($Bytes, $pos + 4)

        if ($chunkSize -lt 8 -or ($pos + $chunkSize) -gt $limit) {
            break
        }

        if ($chunkType -eq 0x0001) {
            # RES_STRING_POOL_TYPE
            $stringCount = [int][System.BitConverter]::ToUInt32($Bytes, $pos + 8)
            $flags = [System.BitConverter]::ToUInt32($Bytes, $pos + 16)
            $stringsStart = [int][System.BitConverter]::ToUInt32($Bytes, $pos + 20)
            $isUtf8 = (($flags -band 0x0100) -ne 0)

            $offsetsBase = $pos + [int]$chunkHeaderSize
            $dataBase = $pos + $stringsStart

            for ($i = 0; $i -lt $stringCount; $i++) {
                $strRelOffset = [int][System.BitConverter]::ToUInt32($Bytes, $offsetsBase + ($i * 4))
                $s = Read-AxmlStringAt -Bytes $Bytes -Offset ($dataBase + $strRelOffset) -IsUtf8 $isUtf8
                $stringPool.Add($s)
            }
        }
        elseif ($chunkType -eq 0x0180) {
            # RES_XML_RESOURCE_MAP_TYPE
            $idCount = [int](($chunkSize - $chunkHeaderSize) / 4)
            $idBase = $pos + [int]$chunkHeaderSize
            for ($i = 0; $i -lt $idCount; $i++) {
                $resId = [System.BitConverter]::ToUInt32($Bytes, $idBase + ($i * 4))
                $resourceIds.Add($resId)
            }
        }
        elseif ($chunkType -eq 0x0102) {
            # RES_XML_START_ELEMENT_TYPE
            $extOffset = $pos + [int]$chunkHeaderSize
            if (($extOffset + 20) -le ($pos + $chunkSize)) {
                $elemNameIdx = [System.BitConverter]::ToInt32($Bytes, $extOffset + 4)
                $attrStart = [int][System.BitConverter]::ToUInt16($Bytes, $extOffset + 8)
                $attrSize = [int][System.BitConverter]::ToUInt16($Bytes, $extOffset + 10)
                $attrCount = [int][System.BitConverter]::ToUInt16($Bytes, $extOffset + 12)

                $elemName = if ($elemNameIdx -ge 0 -and $elemNameIdx -lt $stringPool.Count) {
                    $stringPool[$elemNameIdx]
                } else { '' }

                if ($elemName -eq 'service') {
                    $serviceCount++
                }

                $attrsBase = $extOffset + $attrStart
                for ($a = 0; $a -lt $attrCount; $a++) {
                    $aOff = $attrsBase + ($a * $attrSize)
                    if (($aOff + 20) -gt ($pos + $chunkSize)) {
                        break
                    }
                    $aNameIdx = [System.BitConverter]::ToInt32($Bytes, $aOff + 4)
                    $aRawValIdx = [System.BitConverter]::ToInt32($Bytes, $aOff + 8)
                    $aDataType = [int]$Bytes[$aOff + 15]
                    $aData = [System.BitConverter]::ToUInt32($Bytes, $aOff + 16)

                    $aName = if ($aNameIdx -ge 0 -and $aNameIdx -lt $stringPool.Count) {
                        $stringPool[$aNameIdx]
                    } else { '' }
                    $aResId = if ($aNameIdx -ge 0 -and $aNameIdx -lt $resourceIds.Count) {
                        $resourceIds[$aNameIdx]
                    } else { [uint32]0 }

                    $strVal = ''
                    if ($aDataType -eq 0x03) {
                        $sIdx = [int]$aData
                        if ($sIdx -ge 0 -and $sIdx -lt $stringPool.Count) {
                            $strVal = $stringPool[$sIdx]
                        }
                    }
                    elseif ($aRawValIdx -ge 0 -and $aRawValIdx -lt $stringPool.Count) {
                        $strVal = $stringPool[$aRawValIdx]
                    }

                    $boolVal = $null
                    if ($aDataType -eq 0x12 -or $aDataType -eq 0x10 -or $aDataType -eq 0x11) {
                        $boolVal = ($aData -ne 0)
                    }
                    elseif ($strVal -ieq 'true') {
                        $boolVal = $true
                    }
                    elseif ($strVal -ieq 'false') {
                        $boolVal = $false
                    }

                    if ($elemName -eq 'manifest' -and $aName -eq 'package') {
                        $packageName = $strVal
                    }
                    elseif ($elemName -eq 'uses-permission' -or $elemName -eq 'uses-permission-sdk-23') {
                        if (($aName -eq 'name' -or $aResId -eq [uint32]0x01010003) -and -not [string]::IsNullOrWhiteSpace($strVal)) {
                            $permissions.Add($strVal)
                        }
                    }
                    elseif ($elemName -eq 'application') {
                        if ($aName -eq 'allowBackup' -or $aResId -eq [uint32]0x01010280) {
                            $hasAllowBackup = $true
                            $allowBackupVal = $boolVal
                        }
                        elseif ($aName -eq 'usesCleartextTraffic' -or $aResId -eq [uint32]0x010104EC) {
                            $hasCleartext = $true
                            $cleartextVal = $boolVal
                        }
                        elseif ($aName -eq 'debuggable' -or $aResId -eq [uint32]0x0101000F) {
                            $hasDebuggable = $true
                            $debuggableVal = $boolVal
                        }
                    }
                }
            }
        }

        $pos += $chunkSize
    }

    return [PSCustomObject]@{
        PackageName          = $packageName
        Permissions          = $permissions
        ServiceCount         = $serviceCount
        HasAllowBackup       = $hasAllowBackup
        AllowBackup          = $allowBackupVal
        HasCleartextTraffic  = $hasCleartext
        UsesCleartextTraffic = $cleartextVal
        HasDebuggable        = $hasDebuggable
        Debuggable           = $debuggableVal
        StringPool           = $stringPool
    }
}

Write-Host 'Sanju Banking-Safe Device Safety Audit' -ForegroundColor White
Write-Host "Workspace: $RepoRoot" -ForegroundColor DarkGray

# ==============================================================================
# 1. AndroidManifest.xml Audit
# ==============================================================================
Write-Section '1. AndroidManifest.xml Security Audit'

$manifestExists = Test-Path -LiteralPath $ManifestPath
Assert-Check -Name 'AndroidManifest.xml exists' -Condition $manifestExists -Detail $ManifestPath

if ($manifestExists) {
    $manifestRaw = Read-Utf8Text -Path $ManifestPath
    $manifestXml = $null
    $xmlValid = $false
    $xmlErr = ''
    try {
        [xml]$manifestXml = $manifestRaw
        $xmlValid = ($null -ne $manifestXml -and $null -ne $manifestXml.manifest)
    }
    catch {
        $xmlValid = $false
        $xmlErr = $_.Exception.Message
    }
    Assert-Check -Name 'AndroidManifest.xml is valid XML' -Condition $xmlValid -Detail $xmlErr

    $manifestActive = Strip-XmlComments -Text $manifestRaw
    $foundBanned = New-Object System.Collections.Generic.List[string]
    foreach ($token in $BannedManifestTokens) {
        if ($manifestActive -match [regex]::Escape($token)) {
            $foundBanned.Add($token)
        }
    }
    Assert-Check `
        -Name 'Manifest contains ZERO banned permissions or services (incl. MANAGE_EXTERNAL_STORAGE)' `
        -Condition ($foundBanned.Count -eq 0) `
        -Detail $(if ($foundBanned.Count -eq 0) { "0 of $($BannedManifestTokens.Count) banned tokens found" } else { 'Found: ' + ($foundBanned -join ', ') })

    if ($xmlValid) {
        $permNodes = @($manifestXml.SelectNodes('//uses-permission | //uses-permission-sdk-23'))
        $permNames = New-Object System.Collections.Generic.List[string]
        foreach ($node in $permNodes) {
            $pName = $node.GetAttribute('name', $AndroidNs)
            if (-not [string]::IsNullOrWhiteSpace($pName)) {
                $permNames.Add($pName)
            }
        }
        $nonInternetPerms = @($permNames | Where-Object { $_ -ne 'android.permission.INTERNET' })
        Assert-Check `
            -Name 'Manifest declares ONLY android.permission.INTERNET' `
            -Condition ($nonInternetPerms.Count -eq 0 -and $permNames.Count -eq 1) `
            -Detail $(if ($permNames.Count -gt 0) { 'Declared: ' + ($permNames -join ', ') } else { 'None declared' })

        $serviceNodes = @($manifestXml.SelectNodes('//service'))
        Assert-Check `
            -Name 'Manifest declares ZERO <service> elements' `
            -Condition ($serviceNodes.Count -eq 0) `
            -Detail ("service count = $($serviceNodes.Count)")

        $appNode = $manifestXml.SelectSingleNode('/manifest/application')
        Assert-Check -Name 'Manifest contains <application> element' -Condition ($null -ne $appNode)

        if ($null -ne $appNode) {
            $allowBackup = $appNode.GetAttribute('allowBackup', $AndroidNs)
            Assert-Check `
                -Name 'android:allowBackup="false"' `
                -Condition ($allowBackup -eq 'false') `
                -Detail ("actual='$allowBackup'")

            $cleartext = $appNode.GetAttribute('usesCleartextTraffic', $AndroidNs)
            Assert-Check `
                -Name 'android:usesCleartextTraffic="false"' `
                -Condition ($cleartext -eq 'false') `
                -Detail ("actual='$cleartext'")

            $debuggableAttr = $appNode.GetAttribute('debuggable', $AndroidNs)
            $hasDebuggableTrue = ($debuggableAttr -eq 'true') -or ($manifestActive -match 'android:debuggable\s*=\s*"true"')
            Assert-Check `
                -Name 'Manifest does NOT declare android:debuggable="true"' `
                -Condition (-not $hasDebuggableTrue) `
                -Detail $(if ([string]::IsNullOrEmpty($debuggableAttr)) { 'attribute omitted (safe)' } else { "actual='$debuggableAttr'" })
        }
    }
}

# ==============================================================================
# 2. Sanju Kotlin / Java Source Tree Security Audit
# ==============================================================================
Write-Section '2. Sanju Source Tree & WebView Hardening Audit'

$sanjuRootExists = Test-Path -LiteralPath $SanjuAppRoot
Assert-Check -Name 'sanju-android-app directory exists' -Condition $sanjuRootExists -Detail $SanjuAppRoot

if ($sanjuRootExists) {
    $allFiles = @(Get-ChildItem -LiteralPath $SanjuAppRoot -Recurse -File)

    $accConfigFiles = @($allFiles | Where-Object { $_.Name -ieq 'accessibility_service_config.xml' })
    Assert-Check `
        -Name 'No accessibility_service_config.xml exists in sanju-android-app/' `
        -Condition ($accConfigFiles.Count -eq 0) `
        -Detail $(if ($accConfigFiles.Count -gt 0) { ($accConfigFiles.FullName -join '; ') } else { 'clean' })

    $sourceFiles = @($allFiles | Where-Object { $_.Extension -in @('.kt', '.java') })
    $bannedServiceHits = New-Object System.Collections.Generic.List[string]
    $unsafeWebViewHits = New-Object System.Collections.Generic.List[string]

    foreach ($sf in $sourceFiles) {
        $srcNoComments = Strip-CStyleComments -Text (Read-Utf8Text -Path $sf.FullName)

        if ($srcNoComments -match 'import\s+android\.accessibilityservice\.' -or
            $srcNoComments -match 'import\s+android\.net\.VpnService\b' -or
            $srcNoComments -match 'import\s+android\.service\.notification\.NotificationListenerService\b' -or
            $srcNoComments -match 'import\s+android\.app\.admin\.DeviceAdminReceiver\b' -or
            $srcNoComments -match '(?::|extends)\s*(?:AccessibilityService|VpnService|NotificationListenerService|DeviceAdminReceiver)\b' -or
            $srcNoComments -match '\bBIND_ACCESSIBILITY_SERVICE\b' -or
            $srcNoComments -match '\bBIND_VPN_SERVICE\b' -or
            $srcNoComments -match '\bBIND_NOTIFICATION_LISTENER_SERVICE\b' -or
            $srcNoComments -match '\bBIND_DEVICE_ADMIN\b') {
            $bannedServiceHits.Add($sf.Name)
        }

        if ($srcNoComments -match '\ballowFileAccess\s*=\s*true\b' -or
            $srcNoComments -match '\bsetAllowFileAccess\s*\(\s*true\s*\)' -or
            $srcNoComments -match '\ballowContentAccess\s*=\s*true\b' -or
            $srcNoComments -match '\bsetAllowContentAccess\s*\(\s*true\s*\)' -or
            $srcNoComments -match '\bMIXED_CONTENT_ALWAYS_ALLOW\b') {
            $unsafeWebViewHits.Add($sf.Name)
        }
    }

    Assert-Check `
        -Name 'Zero AccessibilityService / VpnService / NotificationListenerService / DeviceAdminReceiver imports or subclasses' `
        -Condition ($bannedServiceHits.Count -eq 0) `
        -Detail $(if ($bannedServiceHits.Count -gt 0) { 'Hits: ' + ($bannedServiceHits -join ', ') } else { "$($sourceFiles.Count) source file(s) scanned cleanly" })

    Assert-Check `
        -Name 'Zero unsafe WebView flags (allowFileAccess=true, allowContentAccess=true, MIXED_CONTENT_ALWAYS_ALLOW)' `
        -Condition ($unsafeWebViewHits.Count -eq 0) `
        -Detail $(if ($unsafeWebViewHits.Count -gt 0) { 'Hits: ' + ($unsafeWebViewHits -join ', ') } else { "$($sourceFiles.Count) source file(s) scanned cleanly" })
}

# ==============================================================================
# 3. Gradle Release Hardening & Signing Audit
# ==============================================================================
Write-Section '3. sanju-android-app/app/build.gradle.kts Release Configuration Audit'

$gradleExists = Test-Path -LiteralPath $GradlePath
Assert-Check -Name 'app/build.gradle.kts exists' -Condition $gradleExists -Detail $GradlePath

if ($gradleExists) {
    $gradleRaw = Read-Utf8Text -Path $GradlePath
    $gradleCode = Strip-CStyleComments -Text $gradleRaw

    $buildTypesBlock = Get-BraceBlock -Source $gradleCode -HeaderPattern '\bbuildTypes\s*\{'
    Assert-Check -Name 'buildTypes block present in app/build.gradle.kts' -Condition ($null -ne $buildTypesBlock)

    $releaseBlock = $null
    if ($null -ne $buildTypesBlock) {
        $releaseBlock = Get-BraceBlock -Source $buildTypesBlock -HeaderPattern '(?:\brelease\s*\{|getByName\s*\(\s*"release"\s*\)\s*\{|named\s*\(\s*"release"\s*\)\s*\{)'
    }
    Assert-Check -Name 'release buildType block present' -Condition ($null -ne $releaseBlock)

    if ($null -ne $releaseBlock) {
        $hasDebuggableFalse = ($releaseBlock -match '\bisDebuggable\s*=\s*false\b') -and (-not ($releaseBlock -match '\bisDebuggable\s*=\s*true\b'))
        Assert-Check -Name 'release buildType sets isDebuggable = false' -Condition $hasDebuggableFalse

        $hasMinifyTrue = ($releaseBlock -match '\bisMinifyEnabled\s*=\s*true\b')
        Assert-Check -Name 'release buildType sets isMinifyEnabled = true' -Condition $hasMinifyTrue

        $usesReleaseSigning = ($releaseBlock -match '\bsigningConfig\s*=\s*signingConfigs\.')
        Assert-Check -Name 'release buildType wires release signingConfig' -Condition $usesReleaseSigning
    }

    $signingBlock = Get-BraceBlock -Source $gradleCode -HeaderPattern '\bsigningConfigs\s*\{'
    $hasReleaseSigningConfig = ($null -ne $signingBlock) -and (
        $signingBlock -match 'create\s*\(\s*"release"\s*\)' -or
        $signingBlock -match 'getByName\s*\(\s*"release"\s*\)' -or
        $signingBlock -match '\brelease\s*\{'
    )
    Assert-Check -Name 'signingConfigs defines a release signing configuration' -Condition $hasReleaseSigningConfig
}

# ==============================================================================
# 4. GitHub Actions Workflow Safety Gate Audit
# ==============================================================================
Write-Section '4. .github/workflows/build-sanju-apk.yml Audit'

$workflowExists = Test-Path -LiteralPath $WorkflowPath
Assert-Check -Name 'build-sanju-apk.yml exists' -Condition $workflowExists -Detail $WorkflowPath

if ($workflowExists) {
    $wfRaw = Read-Utf8Text -Path $WorkflowPath
    $wfActive = Strip-YamlComments -Text $wfRaw

    $hasSafetyAuditStep = (
        ($wfActive -match '(?i)(device[- ]safety|banking[- ]safe|pre-build audit|safety.*audit)') -and
        ($wfActive -match 'BIND_ACCESSIBILITY_SERVICE') -and
        ($wfActive -match 'MANAGE_EXTERNAL_STORAGE') -and
        ($wfActive -match 'AndroidManifest\.xml')
    )
    Assert-Check -Name 'Workflow runs pre-build Device Safety Audit' -Condition $hasSafetyAuditStep

    $hasAssembleRelease = ($wfActive -match '\bassembleRelease\b')
    Assert-Check -Name 'Workflow builds release APK (assembleRelease)' -Condition $hasAssembleRelease

    $shipsDebugApk = ($wfActive -match '\bassembleDebug\b') -or ($wfActive -match 'outputs/apk/debug/') -or ($wfActive -match 'app-debug\.apk')
    Assert-Check -Name 'Workflow does NOT build or ship debug APK deliverable' -Condition (-not $shipsDebugApk)

    $hasApksigner = ($wfActive -match '\bapksigner\b')
    $hasAapt2 = ($wfActive -match '\baapt2\b')
    Assert-Check -Name 'Workflow performs post-build apksigner + aapt2 verification' -Condition ($hasApksigner -and $hasAapt2)

    $uploadsReleaseApk = (
        ($wfActive -match 'actions/upload-artifact') -and
        ($wfActive -match 'Sanju-BankingSafe-v1\.0\.0\.apk') -and
        ($wfActive -match 'SHA256SUMS-sanju\.txt')
    )
    Assert-Check -Name 'Workflow uploads release APK artifact and SHA256SUMS-sanju.txt' -Condition $uploadsReleaseApk
}

# ==============================================================================
# 5. Optional Compiled APK Binary AndroidManifest.xml Audit
# ==============================================================================
if (-not [string]::IsNullOrWhiteSpace($ApkPath)) {
    Write-Section '5. Compiled APK Binary AndroidManifest.xml Audit'

    $apkExists = Test-Path -LiteralPath $ApkPath
    Assert-Check -Name 'Target APK file exists' -Condition $apkExists -Detail $ApkPath

    if ($apkExists) {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $manifestBytes = $null
        $zip = $null
        try {
            $zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
            $entry = $zip.GetEntry('AndroidManifest.xml')
            if ($null -ne $entry) {
                $stream = $entry.Open()
                try {
                    $ms = New-Object System.IO.MemoryStream
                    try {
                        $stream.CopyTo($ms)
                        $manifestBytes = $ms.ToArray()
                    }
                    finally {
                        $ms.Dispose()
                    }
                }
                finally {
                    $stream.Dispose()
                }
            }
        }
        finally {
            if ($null -ne $zip) {
                $zip.Dispose()
            }
        }

        Assert-Check -Name 'APK contains binary AndroidManifest.xml' -Condition ($null -ne $manifestBytes -and $manifestBytes.Length -gt 0)

        if ($null -ne $manifestBytes -and $manifestBytes.Length -gt 0) {
            $parsed = $null
            $parseOk = $false
            $parseErr = ''
            try {
                $parsed = Parse-AndroidBinaryManifest -Bytes $manifestBytes
                $parseOk = $true
            }
            catch {
                $parseOk = $false
                $parseErr = $_.Exception.Message
            }

            Assert-Check -Name 'Binary AndroidManifest.xml parsed successfully' -Condition $parseOk -Detail $parseErr

            if ($parseOk -and $null -ne $parsed) {
                Assert-Check `
                    -Name "APK package equals $ExpectedPackage" `
                    -Condition ($parsed.PackageName -eq $ExpectedPackage) `
                    -Detail ("actual='$($parsed.PackageName)'")

                Assert-Check `
                    -Name 'APK sets android:allowBackup="false"' `
                    -Condition ($parsed.HasAllowBackup -and ($parsed.AllowBackup -eq $false)) `
                    -Detail ("present=$($parsed.HasAllowBackup), value=$($parsed.AllowBackup)")

                Assert-Check `
                    -Name 'APK sets android:usesCleartextTraffic="false"' `
                    -Condition ($parsed.HasCleartextTraffic -and ($parsed.UsesCleartextTraffic -eq $false)) `
                    -Detail ("present=$($parsed.HasCleartextTraffic), value=$($parsed.UsesCleartextTraffic)")

                $apkDebuggable = ($parsed.HasDebuggable -and ($parsed.Debuggable -eq $true))
                Assert-Check `
                    -Name 'APK is NOT debuggable (debuggable != true)' `
                    -Condition (-not $apkDebuggable) `
                    -Detail ("present=$($parsed.HasDebuggable), value=$($parsed.Debuggable)")

                Assert-Check `
                    -Name 'APK declares ZERO <service> elements' `
                    -Condition ($parsed.ServiceCount -eq 0) `
                    -Detail ("service count = $($parsed.ServiceCount)")

                $poolBannedHits = New-Object System.Collections.Generic.List[string]
                foreach ($token in $BannedManifestTokens) {
                    foreach ($s in $parsed.StringPool) {
                        if ($s -match [regex]::Escape($token)) {
                            $poolBannedHits.Add($token)
                            break
                        }
                    }
                }
                Assert-Check `
                    -Name 'APK binary manifest contains ZERO banned permissions or services' `
                    -Condition ($poolBannedHits.Count -eq 0) `
                    -Detail $(if ($poolBannedHits.Count -eq 0) { 'clean' } else { 'Found: ' + ($poolBannedHits -join ', ') })

                $hasInternet = ($parsed.Permissions -contains 'android.permission.INTERNET')
                $unauthorizedPerms = New-Object System.Collections.Generic.List[string]
                foreach ($p in $parsed.Permissions) {
                    if ($p -ne 'android.permission.INTERNET' -and $p -ne $AllowedAndroidXPerm) {
                        $unauthorizedPerms.Add($p)
                    }
                }
                Assert-Check `
                    -Name 'APK declares ONLY android.permission.INTERNET (+ AndroidX package-private receiver permission)' `
                    -Condition ($hasInternet -and $unauthorizedPerms.Count -eq 0) `
                    -Detail $(if ($unauthorizedPerms.Count -gt 0) { 'Unauthorized: ' + ($unauthorizedPerms -join ', ') } else { 'Declared: ' + ($parsed.Permissions -join ', ') })
            }
        }
    }
}

# ==============================================================================
# Summary
# ==============================================================================
Write-Host ''
Write-Host '============================================================' -ForegroundColor Cyan
Write-Host ("Sanju Device Safety Audit Summary: {0} passed, {1} failed" -f $script:PassCount, $script:FailCount) -ForegroundColor $(if ($script:FailCount -eq 0) { 'Green' } else { 'Red' })

if ($script:FailCount -gt 0) {
    Write-Host 'Failures:' -ForegroundColor Red
    foreach ($f in $script:Failures) {
        Write-Host "  - $f" -ForegroundColor Red
    }
    exit 1
}

exit 0
