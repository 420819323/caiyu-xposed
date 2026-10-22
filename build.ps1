# RewardHook 手搓编译链（Windows PowerShell 版）：javac -> d8 -> aapt2 -> 打包 -> 签名
# 与 build-apk.sh 同链；SDK 三件套位于 ..\toolchain（JDK17 / android-34 / build-tools 34 / r8）
$ErrorActionPreference = "Continue"

# 10-21 修复：$PSScriptRoot 在被 `powershell -File` 以相对路径调用时可能解析为调用方 cwd，
# 导致后续 apksigner 收到空 --ks 路径（"\.keystore\debug.keystore" FileNotFound）。
# 改为 MyInvocation.MyCommand.Path 自解析（对该场景稳），并兜底用当前目录。
$ROOT = ""
try {
    if ($MyInvocation -and $MyInvocation.MyCommand -and $MyInvocation.MyCommand.Path) {
        $ROOT = (Resolve-Path (Split-Path $MyInvocation.MyCommand.Path -Parent)).Path
    }
} catch { $ROOT = "" }
if ([string]::IsNullOrEmpty($ROOT)) { $ROOT = (Get-Location).Path }
$WS   = Split-Path $ROOT -Parent
$VER     = if ($env:VER) { $env:VER } else { "1.3.0" }
$VERCODE = if ($env:VERCODE) { $env:VERCODE } else { "18" }
# 10-21：脚本内含中文的文件名在 PS5.1 + 本机编码下会写成乱码（"菜鱼"→"鑿滈奔"），
# 故内部一律用 ASCII 中间名，最后一步用 .NET 显式 UTF-8 改正确中文名。
# 关键：中文目标名绝不能用 PS5.1 字面量（会被 GBK 误码），改用 [char] 数组构造。
$OUT_APK = "caiyu-$VER.apk"
$CN_NAME = -join ([char]0x83DC, [char]0x9C7C, '-' + $VER + '.apk')   # 菜鱼-<VER>.apk

$JDK  = Get-ChildItem "$WS\toolchain\jdk17_x" -Directory | Select-Object -First 1 -ExpandProperty FullName
$JAVA = "$JDK\bin\java.exe"
$JAVAC= "$JDK\bin\javac.exe"
$JAR  = "$JDK\bin\jar.exe"
$KEYTOOL = "$JDK\bin\keytool.exe"
$AJ   = "$WS\toolchain\platform-34_x\android-34\android.jar"
$BT   = "$WS\toolchain\build-tools-34_x\android-14"
$R8   = "$WS\toolchain\r8.jar"
$PY   = "C:\Users\Administrator\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe"

if (!(Test-Path $AJ)) { throw "android.jar missing: $AJ" }
if (!(Test-Path "$BT\aapt2.exe")) { throw "build-tools missing: $BT" }
if (!(Test-Path $R8)) { throw "r8.jar missing: $R8" }

Set-Location $ROOT
New-Item -ItemType Directory -Force -Path ".keystore" | Out-Null
Remove-Item -Recurse -Force "build" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "build\classes","build\dex","build\gen" | Out-Null

Write-Host "[1/8] aapt2 compile + link"
& "$BT\aapt2.exe" compile --dir app/src/main/res -o build/res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
& "$BT\aapt2.exe" link -o build/base.apk -I $AJ `
    --manifest app/src/main/AndroidManifest.xml `
    --min-sdk-version 26 --target-sdk-version 34 `
    --version-code $VERCODE --version-name "$VER" `
    -A app/src/main/assets --java build/gen build/res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[2/8] javac"
$stub = Get-ChildItem "stub\de\robv\android\xposed\*.java","stub\de\robv\android\xposed\callbacks\*.java" | Select-Object -ExpandProperty FullName
$app  = Get-ChildItem "app\src\main\java\com\piggyhand\fish\*.java" | Select-Object -ExpandProperty FullName
$rjava = Get-ChildItem "build\gen\com\piggyhand\fish\*.java" | Select-Object -ExpandProperty FullName
$srcs = @($stub) + @($rjava) + @($app)
& $JAVAC -encoding UTF-8 -source 11 -target 11 -nowarn -classpath $AJ -d build/classes $srcs 2> build/javac.log
if ($LASTEXITCODE -ne 0) { Write-Host "javac FAILED:"; Get-Content build/javac.log | Where-Object { $_ -notmatch "bootstrap" }; throw "javac failed" }
Get-Content build/javac.log -ErrorAction SilentlyContinue | Where-Object { $_ -notmatch "bootstrap" } | ForEach-Object { Write-Host $_ }

Write-Host "[3/8] jar hook.jar"
& $JAR cf build/hook.jar -C build/classes com
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

Write-Host "[4/8] d8"
& $JAVA -cp $R8 com.android.tools.r8.D8 --release --lib $AJ --min-api 26 --output build/dex build/hook.jar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/8] merge dex"
$mergeCode = @'
import zipfile, os
src = 'build/base.apk'; dst = 'build/merged.apk'
zin = zipfile.ZipFile(src); zout = zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    data = zin.read(item.filename)
    zi = zipfile.ZipInfo(item.filename)
    zi.compress_type = zipfile.ZIP_STORED if item.filename == 'resources.arsc' else zipfile.ZIP_DEFLATED
    zout.writestr(zi, data)
with open('build/dex/classes.dex','rb') as f: data = f.read()
zi = zipfile.ZipInfo('classes.dex'); zi.compress_type = zipfile.ZIP_DEFLATED
zout.writestr(zi, data)
zout.close(); zin.close()
print('merged:', os.path.getsize(dst), 'bytes')
'@
Set-Content "build\merge.py" $mergeCode -Encoding UTF8
& $PY "build\merge.py"
if ($LASTEXITCODE -ne 0) { throw "merge failed" }

Write-Host "[6/8] zipalign"
& "$BT\zipalign.exe" -f 4 build/merged.apk build/aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[7/8] keystore + sign"
if (!(Test-Path ".keystore\debug.keystore")) {
    & $KEYTOOL -genkeypair -keystore .keystore/debug.keystore -alias androiddebugkey `
        -storepass android -keypass android `
        -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000
}
# ps5.1 quirk: 反斜杠绝对路径进 apksigner jar 启动参数会 canonicalize 失败（Bad pathname），统切正斜杠
# 另：含中文的输出名在部分 JDK/apksigner 组合下同样触发 Bad pathname —— 先签 ASCII 中间名再改名
# 10-21：这里不信任跨段传递的 $ROOT（here-string 段后有被清空的个案），用 MyInvocation 自解析
$SELF = ""
try {
    if ($MyInvocation -and $MyInvocation.MyCommand -and $MyInvocation.MyCommand.Path) {
        $SELF = (Resolve-Path (Split-Path $MyInvocation.MyCommand.Path -Parent)).Path
    }
} catch { $SELF = "" }
if ([string]::IsNullOrEmpty($SELF)) { $SELF = (Get-Location).Path }
$ROOTF = ($SELF -replace '\\', '/')
$BTF   = ($BT   -replace '\\', '/')
$OUT_MID = "$ROOTF/build/signed_mid.apk"
& $JAVA -jar "$BTF/lib/apksigner.jar" sign `
    --ks "$ROOTF/.keystore/debug.keystore" --ks-pass pass:android --key-pass pass:android `
    --out "$OUT_MID" "$ROOTF/build/aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }
# 10-21 事故2：here-string 段后 $OUT_APK/$CN_NAME 被清空 → copy 落到目录静默失败。
# 此处强制重定义（不信任跨段变量）。
$OUT_APK = "caiyu-$VER.apk"
$CN_NAME = -join ([char]0x83DC, [char]0x9C7C, '-', $VER, '.apk')   # 菜鱼-<VER>.apk
Copy-Item "$ROOTF/build/signed_mid.apk" "$ROOTF/$OUT_APK" -Force
$OUT_APKF = "$ROOTF/$OUT_APK"

Write-Host "[8/8] verify"
& $JAVA -jar "$BTF/lib/apksigner.jar" verify --print-certs "$OUT_APKF" | Select-Object -First 3
# 改正确中文名（.NET 显式 UTF-8，避免 PS5.1 中文文件名乱码）
$asciiPath = Join-Path $SELF $OUT_APK
$cnPath = Join-Path $SELF $CN_NAME
# 10-21 定稿：复制失败绝不能静默——否则旧 菜鱼-*.apk 会冒充新产物（本次事故根因）
$midSize = (Get-Item "$SELF\build\signed_mid.apk").Length
if (Test-Path $asciiPath -PathType Leaf) {
    Copy-Item $asciiPath $cnPath -Force
    Remove-Item $asciiPath -Force -ErrorAction SilentlyContinue
} else {
    # $OUT_APK copy 阶段异常时直接从 signed_mid 兜底复制
    Copy-Item "$SELF\build\signed_mid.apk" $cnPath -Force
}
$cnSize  = (Get-Item $cnPath).Length
if ($cnSize -ne $midSize) { throw "OUTPUT STALE: $cnPath=$cnSize != signed_mid=$midSize" }
$size = $cnSize
Write-Host "=== DONE: $cnPath ($size bytes) ==="
# ---------- 签名兜底（10-21 定稿） ----------
# 若上面的 apksigner 因 JDK/路径 canonicalize 差异失败（Bad pathname / FileNotFound），
# 用绝对路径 + ASCII 中间名重签一次，保证构建一定有产物
if (!(Test-Path $cnPath)) {
    Write-Host "[fallback] 重试签名（绝对路径 + ASCII 中间名）"
    $ROOT_ABS = $SELF
    $ROOTF2 = ($ROOT_ABS -replace '\\', '/')
    $WS_ABS = (Split-Path $ROOT_ABS -Parent)
    $BT2 = "$WS_ABS\toolchain\build-tools-34_x\android-14"
    $BTF2 = ($BT2 -replace '\\', '/')
    $JAVA2 = (Get-ChildItem "$WS_ABS\toolchain\jdk17_x" -Directory | Select-Object -First 1).FullName + "\bin\java.exe"
    & $JAVA2 -jar "$BTF2/lib/apksigner.jar" sign `
        --ks "$ROOTF2/.keystore/debug.keystore" --ks-pass pass:android --key-pass pass:android `
        --out "$ROOTF2/build/signed_mid.apk" "$ROOTF2/build/aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "apksigner fallback failed" }
    Copy-Item "$ROOT_ABS\build\signed_mid.apk" "$ROOT_ABS\$OUT_APK" -Force
    try { [System.IO.File]::Copy("$ROOT_ABS\$OUT_APK", (Join-Path $ROOT_ABS $CN_NAME), $true) } catch { }
    $size = (Get-Item $cnPath).Length
    Write-Host "=== DONE (fallback): $cnPath ($size bytes) ==="
}
