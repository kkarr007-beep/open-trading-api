#!/bin/sh
# 맥용 앱 묶음(zip)을 만든다.  사용: build-mac.sh <판 번호> <만들 zip 경로>   (먼저 mvn package)
set -e
V="$1"; OUT="$2"; ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="$(mktemp -d)"; APP="$T/경영진단 Portal.app"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/app/lib"
sed "s/@VERSION@/$V/g" "$ROOT/packaging/mac/Info.plist" > "$APP/Contents/Info.plist"
printf 'APPL????' > "$APP/Contents/PkgInfo"
cp "$ROOT/packaging/mac/portal" "$APP/Contents/MacOS/portal"; chmod 755 "$APP/Contents/MacOS/portal"
python3 "$ROOT/packaging/mac/icns.py" "$ROOT/packaging/audit-record.png" "$APP/Contents/Resources/portal.icns"
cp "$ROOT/target/audit-record.jar" "$APP/Contents/Resources/app/"
cp "$ROOT"/target/lib/*.jar "$APP/Contents/Resources/app/lib/"
cp "$ROOT/packaging/mac/읽어보세요.txt" "$T/"
rm -f "$OUT"; (cd "$T" && zip -q -r -X -y "$OUT" "경영진단 Portal.app" "읽어보세요.txt")
rm -rf "$T"; ls -la "$OUT"
