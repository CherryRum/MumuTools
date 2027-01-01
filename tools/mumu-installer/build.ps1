# JDK 17, Android SDK 36 with Build Tools 36.0.0. Run in PowerShell 7.
param(
    [string]$Platform="$env:ANDROID_HOME\platforms\android-36",
    [string]$Tools="$env:ANDROID_HOME\build-tools\36.0.0",
    [string]$KeyDir="$env:LOCALAPPDATA\MumuTools\keys\installer",
    [string]$Output="$PSScriptRoot\build"
)
$ErrorActionPreference='Stop'
$Platform=(Resolve-Path -LiteralPath $Platform).Path
$Tools=(Resolve-Path -LiteralPath $Tools).Path
$jar=Join-Path $Platform 'android.jar'
$src=Join-Path $PSScriptRoot 'src'
$sig=Join-Path $PSScriptRoot 'libs\apksig-8.7.3.jar'
if (!(Test-Path -LiteralPath $sig)) {
    New-Item -Type Directory -Force -Path (Split-Path $sig) | Out-Null
    Invoke-WebRequest 'https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.7.3/apksig-8.7.3.jar' -OutFile $sig
}
if ((Get-FileHash $sig).Hash -ne 'C070ED1394629D74641AA0906F60B2FFA1EE77E6366A1F93437F59717B1AEB89') { throw 'apksig check failed' }
$Output=(New-Item -Force -ItemType Directory -Path $Output).FullName
$job=(New-Item -ItemType Directory -Path (Join-Path $Output ([Guid]::NewGuid().ToString("N")))).FullName
$KeyDir=(New-Item -Force -ItemType Directory -Path $KeyDir).FullName
$keys=Join-Path $KeyDir 'pocket.p12'
$secret=Join-Path $KeyDir 'pocket.secret'
function Invoke-RequiredCommand {
    param([string]$Program)
    & $Program @args
    if ($LASTEXITCODE -ne 0) { throw "Failed to run $Program" }
}
Push-Location $job
try {
    New-Item -ItemType Directory -Path classes,gen,dex | Out-Null
    Invoke-RequiredCommand "$Tools\aapt2.exe" compile --dir "$PSScriptRoot\res" -o res.zip
    Invoke-RequiredCommand "$Tools\aapt2.exe" link -I $jar --manifest "$PSScriptRoot\AndroidManifest.xml" --java gen -o resources.apk res.zip
    $files=@(Get-ChildItem -Path $src,gen -Filter '*.java' -File -Recurse | ForEach-Object { $_.FullName })
    Invoke-RequiredCommand javac '-J-Duser.language=en' -encoding UTF-8 --release 11 -classpath "$jar;$sig" -d classes @files
    Invoke-RequiredCommand jar cf app.jar -C classes .
    Invoke-RequiredCommand java -cp "$Tools\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 28 --lib $jar --output dex app.jar $sig
    Invoke-RequiredCommand jar uf resources.apk -C dex classes.dex
    Invoke-RequiredCommand "$Tools\zipalign.exe" -f 4 resources.apk aligned.apk
    if (!(Test-Path -LiteralPath $secret)) {
        if (Test-Path -LiteralPath $keys) { throw 'Existing key found without its password' }
        $random=[System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
        ConvertTo-SecureString -AsPlainText -Force -String ([Convert]::ToBase64String($random)) |
            ConvertFrom-SecureString | Set-Content -LiteralPath $secret -Encoding ascii
    }
    $protected=Get-Content -LiteralPath $secret | ConvertTo-SecureString
    $env:POCKET_SIGN_PWD=[System.Net.NetworkCredential]::new('',$protected).Password
    if (!(Test-Path -LiteralPath $keys)) {
        Invoke-RequiredCommand keytool -genkeypair -noprompt -dname 'CN=Mumu Installer Local' -alias pocket -keystore $keys '-storepass:env' POCKET_SIGN_PWD -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 10000 -startdate '2025/01/01 00:00:00'
    }
    Invoke-RequiredCommand java -jar "$Tools\lib\apksigner.jar" sign --ks $keys --ks-pass env:POCKET_SIGN_PWD --ks-key-alias pocket --v4-signing-enabled false --out "$Output\MumuInstaller.apk" aligned.apk
    Invoke-RequiredCommand java -jar "$Tools\lib\apksigner.jar" verify --verbose --print-certs "$Output\MumuInstaller.apk"
    Invoke-RequiredCommand "$Tools\zipalign.exe" -c 4 "$Output\MumuInstaller.apk"
    Invoke-RequiredCommand javac -encoding UTF-8 --release 11 -classpath "classes;$sig" -d classes "$PSScriptRoot\tests\ArchiveCheck.java"
    Invoke-RequiredCommand java '-Dfile.encoding=UTF-8' "-Djava.io.tmpdir=$job" -cp "classes;$sig" cn.pocket.installer.ArchiveCheck "$Output\MumuInstaller.apk"
} finally {
    Remove-Item -LiteralPath Env:POCKET_SIGN_PWD -ErrorAction SilentlyContinue
    Pop-Location
}
