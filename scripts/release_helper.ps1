param(
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$Action,
    [Parameter(Position = 1)]
    [string]$Arg1 = "",
    [Parameter(Position = 2)]
    [string]$Arg2 = "",
    [Parameter(Position = 3)]
    [string]$Arg3 = "",
    [Parameter(Position = 4)]
    [string]$Arg4 = ""
)

$ErrorActionPreference = "Stop"

switch ($Action.ToLowerInvariant()) {
    "read-version" {
        if (-not (Test-Path -LiteralPath $Arg1)) {
            [Console]::Error.WriteLine("Gradle file not found: $Arg1")
            exit 1
        }
        $content = [IO.File]::ReadAllText($Arg1)
        $vcMatch = [regex]::Match($content, '(?m)^\s*versionCode\s*=\s*(\d+)')
        $vnMatch = [regex]::Match($content, '(?m)^\s*versionName\s*=\s*"([^"]+)"')
        $vc = if ($vcMatch.Success) { $vcMatch.Groups[1].Value } else { "1" }
        $vn = if ($vnMatch.Success) { $vnMatch.Groups[1].Value } else { "1.0" }
        $cleanVn = ($vn -split '[-+]')[0]
        $parts = $cleanVn.Split('.')
        if ($parts.Length -eq 2 -and ($parts[0] -match '^\d+$') -and ($parts[1] -match '^\d+$')) {
            $suggested = "v$($parts[0]).$($parts[1]).1"
        } elseif ($parts.Length -ge 3 -and ($parts[0] -match '^\d+$') -and ($parts[1] -match '^\d+$') -and ($parts[2] -match '^\d+$')) {
            $patch = [int]$parts[2] + 1
            $suggested = "v$($parts[0]).$($parts[1]).$patch"
        } else {
            $suggested = "v1.0.1"
        }
        Write-Output "CURRENT_VERSION_CODE=$vc"
        Write-Output "CURRENT_VERSION_NAME=$vn"
        Write-Output "SUGGESTED_NEXT_TAG=$suggested"
        exit 0
    }

    "validate-version" {
        if ($Arg1 -match '^\d+\.\d+(\.\d+)?([-+][0-9A-Za-z\.-]+)?$') {
            exit 0
        }
        exit 1
    }

    "bump-version" {
        if (-not (Test-Path -LiteralPath $Arg1)) {
            [Console]::Error.WriteLine("Gradle file not found: $Arg1")
            exit 1
        }
        $newCode = $Arg2
        $newName = $Arg3
        $content = [IO.File]::ReadAllText($Arg1)
        $content = [regex]::Replace($content, '(?m)(^\s*versionCode\s*=\s*)\d+', ('${1}' + $newCode), 1)
        $content = [regex]::Replace($content, '(?m)(^\s*versionName\s*=\s*)"[^"]+"', ('${1}"' + $newName + '"'), 1)
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [IO.File]::WriteAllText($Arg1, $content, $utf8NoBom)
        exit 0
    }

    "read-secret" {
        $prompt = if ($Arg1) { $Arg1 } else { "Secret" }
        $secure = Read-Host -Prompt $prompt -AsSecureString
        $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        try {
            $plain = [Runtime.InteropServices.Marshal]::PtrToStringAuto($ptr)
            Write-Output $plain
        } finally {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
        }
        exit 0
    }

    "ensure-release-keystore" {
        $appHome = $Arg1
        $javaHome = $Arg2
        if ([string]::IsNullOrWhiteSpace($appHome)) {
            [Console]::Error.WriteLine("appHome argument is required.")
            exit 1
        }

        if (-not [string]::IsNullOrWhiteSpace($env:KEYSTORE_PATH) -and
            -not [string]::IsNullOrWhiteSpace($env:STORE_PASSWORD) -and
            -not [string]::IsNullOrWhiteSpace($env:KEY_PASSWORD) -and
            (Test-Path -LiteralPath $env:KEYSTORE_PATH)) {
            Write-Output "KEYSTORE_PATH=$($env:KEYSTORE_PATH)"
            Write-Output "STORE_PASSWORD=$($env:STORE_PASSWORD)"
            Write-Output "KEY_PASSWORD=$($env:KEY_PASSWORD)"
            exit 0
        }

        $envFile = Join-Path $appHome ".release-keystore.env"
        if (Test-Path -LiteralPath $envFile) {
            $map = @{}
            foreach ($line in [IO.File]::ReadAllLines($envFile)) {
                $trimmed = $line.Trim()
                if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith("#")) {
                    continue
                }
                $idx = $trimmed.IndexOf("=")
                if ($idx -gt 0) {
                    $k = $trimmed.Substring(0, $idx).Trim()
                    $v = $trimmed.Substring($idx + 1).Trim()
                    $map[$k] = $v
                }
            }
            $ks = $map["KEYSTORE_PATH"]
            $sp = $map["STORE_PASSWORD"]
            $kp = $map["KEY_PASSWORD"]
            if (-not [string]::IsNullOrWhiteSpace($ks) -and
                -not [string]::IsNullOrWhiteSpace($sp) -and
                -not [string]::IsNullOrWhiteSpace($kp) -and
                (Test-Path -LiteralPath $ks)) {
                Write-Output "KEYSTORE_PATH=$ks"
                Write-Output "STORE_PASSWORD=$sp"
                Write-Output "KEY_PASSWORD=$kp"
                exit 0
            }
        }

        $defaultKs = Join-Path $appHome "my-upload-key.jks"
        if (Test-Path -LiteralPath $defaultKs) {
            [Console]::Error.WriteLine("Keystore exists at '$defaultKs' but .release-keystore.env or signing passwords are missing.")
            exit 2
        }

        $keytool = if (-not [string]::IsNullOrWhiteSpace($javaHome)) {
            $candidate = Join-Path $javaHome "bin\keytool.exe"
            if (Test-Path -LiteralPath $candidate) { $candidate } else { "keytool.exe" }
        } else {
            "keytool.exe"
        }

        $chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        $bytes = New-Object byte[] 24
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $rng.GetBytes($bytes)
        } finally {
            $rng.Dispose()
        }
        $sb = New-Object System.Text.StringBuilder 24
        foreach ($b in $bytes) {
            [void]$sb.Append($chars[$b % $chars.Length])
        }
        $pwd = $sb.ToString()

        [Console]::Error.WriteLine("Generating local release keystore at '$defaultKs'...")
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            $keytoolOutput = & $keytool -genkeypair -v -keystore $defaultKs -alias upload -keyalg RSA -keysize 2048 -validity 10000 -storepass $pwd -keypass $pwd -dname "CN=LocalHost, OU=Android, O=LocalHost, L=Local, ST=Local, C=PT" 2>&1
            $ktExit = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $prevEap
        }
        if ($ktExit -ne 0) {
            foreach ($outLine in $keytoolOutput) {
                [Console]::Error.WriteLine($outLine)
            }
            [Console]::Error.WriteLine("keytool failed with exit code $ktExit.")
            exit 1
        }

        $envLines = @(
            "KEYSTORE_PATH=$defaultKs",
            "STORE_PASSWORD=$pwd",
            "KEY_PASSWORD=$pwd"
        )
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [IO.File]::WriteAllText($envFile, ($envLines -join "`r`n") + "`r`n", $utf8NoBom)
        [Console]::Error.WriteLine("Saved release signing configuration to '$envFile'. Back up both files safely.")

        Write-Output "KEYSTORE_PATH=$defaultKs"
        Write-Output "STORE_PASSWORD=$pwd"
        Write-Output "KEY_PASSWORD=$pwd"
        exit 0
    }

    "publish-github" {
        $repoSlug = $Arg1
        $tag = $Arg2
        $apkPath = $Arg3
        $shaPath = $Arg4
        $token = $env:GITHUB_TOKEN
        if ([string]::IsNullOrWhiteSpace($token)) {
            $token = $env:GH_TOKEN
        }
        if ([string]::IsNullOrWhiteSpace($token)) {
            [Console]::Error.WriteLine("GITHUB_TOKEN is empty.")
            exit 1
        }
        if (-not (Test-Path -LiteralPath $apkPath)) {
            [Console]::Error.WriteLine("APK not found: $apkPath")
            exit 1
        }
        if (-not (Test-Path -LiteralPath $shaPath)) {
            [Console]::Error.WriteLine("SHA-256 file not found: $shaPath")
            exit 1
        }

        $headers = @{
            Authorization          = "Bearer $token"
            Accept                 = "application/vnd.github+json"
            "X-GitHub-Api-Version" = "2022-11-28"
            "User-Agent"           = "LocalHost-Release-Script"
        }

        $release = $null
        try {
            $release = Invoke-RestMethod -Method Get -Uri "https://api.github.com/repos/$repoSlug/releases/tags/$tag" -Headers $headers
        } catch {
            $resp = $_.Exception.Response
            $statusCode = if ($null -ne $resp) { [int]$resp.StatusCode } else { 0 }
            if ($statusCode -ne 404) {
                throw
            }
        }

        if ($null -eq $release) {
            $body = @{
                tag_name               = $tag
                name                   = "LocalHost $tag"
                body                   = "Release $tag - APK and SHA-256 checksum attached."
                draft                  = $false
                prerelease             = $false
                generate_release_notes = $true
            } | ConvertTo-Json
            $release = Invoke-RestMethod -Method Post -Uri "https://api.github.com/repos/$repoSlug/releases" -Headers $headers -ContentType "application/json" -Body $body
        }

        $uploadBase = $release.upload_url -replace '\{\?.*\}$', ''
        $assetsToUpload = @(
            @{ path = $apkPath; mime = "application/vnd.android.package-archive" },
            @{ path = $shaPath; mime = "text/plain" }
        )

        foreach ($item in $assetsToUpload) {
            $name = [IO.Path]::GetFileName($item.path)
            $existing = $null
            if ($null -ne $release.assets) {
                $existing = $release.assets | Where-Object { $_.name -eq $name } | Select-Object -First 1
            }
            if ($null -ne $existing) {
                Invoke-RestMethod -Method Delete -Uri "https://api.github.com/repos/$repoSlug/releases/assets/$($existing.id)" -Headers $headers | Out-Null
            }
            $escapedName = [Uri]::EscapeDataString($name)
            $uploadUri = "${uploadBase}?name=${escapedName}"
            Write-Host "Uploading asset: $name ..."
            Invoke-RestMethod -Method Post -Uri $uploadUri -Headers $headers -ContentType $item.mime -InFile $item.path | Out-Null
        }

        Write-Host "Release URL: $($release.html_url)"
        exit 0
    }

    default {
        [Console]::Error.WriteLine("Unknown action: $Action")
        exit 1
    }
}
