# Run from the signing machine after pushing the tested commit to main.
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
$owner = 'plox-sumit'
$repo = "$owner/Kasumi"
$api = "https://api.github.com/repos/$repo"
$certificate = 'c0946e6c0e907758e93a590eca0fdb43b3af2b984f76ac7dd6482806e04367ab'

$commit = git rev-parse HEAD
if ($LASTEXITCODE -or (git status --porcelain)) { throw 'Commit your changes before publishing.' }
$remote = git ls-remote "https://github.com/$repo.git" refs/heads/main
if ($LASTEXITCODE -or ($remote -split '\s+')[0] -ne $commit) { throw 'Push the release commit to main first.' }

& .\gradlew.bat :app:assembleRelease --max-workers=4
if ($LASTEXITCODE) { throw 'Release build failed.' }
$dir = 'app/build/outputs/apk/release'
$metadata = Get-Content "$dir/output-metadata.json" -Raw | ConvertFrom-Json
$build = $metadata.elements[0]
$apk = Join-Path $dir $build.outputFile
$tag = "v$($build.versionName)"
if ($metadata.applicationId -ne 'dev.kasumi.camera' -or $tag -notmatch '^v\d+(\.\d+)+$') {
    throw 'Check applicationId and versionName.'
}
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$signer = Get-ChildItem "$sdk\build-tools\*\apksigner.bat" | Sort-Object FullName -Descending | Select-Object -First 1
$signatures = & $signer.FullName verify --print-certs $apk
if ($LASTEXITCODE -or !($signatures -match "certificate SHA-256 digest: $certificate$")) {
    throw 'The APK must be signed with the original Kasumi key.'
}

# Keep GitHub credentials in memory only.
$login = "protocol=https`nhost=github.com`nusername=$owner`n`n" | git credential fill
$token = ($login | Where-Object { $_ -like 'password=*' }) -replace '^password=', ''
if (!$token) { throw 'Sign in to GitHub with Git Credential Manager first.' }
$headers = @{Authorization="Bearer $token"; Accept='application/vnd.github+json'}
$releases = Invoke-RestMethod "$api/releases" -Headers $headers
foreach ($release in $releases) {
    if ($release.tag_name -eq $tag) { throw "$tag already exists. Check releases and drafts." }
    if ($release.body -match 'versionCode=(\d+)' -and $build.versionCode -le [int]$Matches[1]) {
        throw 'Increase versionCode before releasing.'
    }
}
$hash = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLowerInvariant()
$notes = "Requires Android 12 or later. Install Kasumi.apk over your current version to update.`n`nversionCode=$($build.versionCode)`n`nSHA-256: $hash"
$body = @{tag_name=$tag; target_commitish=$commit; name="Kasumi $($build.versionName)"; body=$notes; draft=$true}
$draft = Invoke-RestMethod "$api/releases" -Headers $headers -Method Post -ContentType 'application/json' -Body ($body | ConvertTo-Json)
$url = "https://uploads.github.com/repos/$repo/releases/$($draft.id)/assets?name=Kasumi.apk"
$asset = Invoke-RestMethod $url -Headers $headers -Method Post -InFile $apk -ContentType 'application/vnd.android.package-archive'
if ($asset.state -ne 'uploaded' -or $asset.size -ne (Get-Item $apk).Length -or $asset.digest -ne "sha256:$hash") {
    throw 'APK verification failed. The release is still a draft.'
}
$published = Invoke-RestMethod "$api/releases/$($draft.id)" -Headers $headers -Method Patch -ContentType 'application/json' -Body '{"draft":false,"make_latest":"true"}'
$published.html_url
