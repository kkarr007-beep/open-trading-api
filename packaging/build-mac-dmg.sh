#!/bin/sh
# 맥 설치 파일(.dmg)을 만든다. Java 실행 환경을 앱 안에 넣어 따로 설치할 필요가 없다.
# libdmg-hfsplus의 ASCIIToUnicode는 UTF-8을 UTF-16으로 바꾸도록 고친 것을 써야 한글 이름이 깨지지 않는다.
# 사용: build-mac-dmg.sh <판 번호> <만들 dmg 경로> <맥용 Java 실행 환경 폴더(jlink 결과)> <libdmg-hfsplus 빌드 폴더>
#   실행 환경 만들기 예: jlink --module-path <맥 JDK>/Contents/Home/jmods --add-modules $(cat packaging/mac/modules.txt)
#                         --strip-java-debug-attributes --no-man-pages --no-header-files --compress=zip-6 --output rt-mac-x64
set -e
V="$1"; OUT="$2"; RT="$3"; TOOLS="$4"; ROOT="$(cd "$(dirname "$0")/.." && pwd)"
T="$(mktemp -d)"; STAGE="$T/stage"; APPN="경영진단 Portal.app"; APP="$STAGE/$APPN"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/app/lib"
sed "s/@VERSION@/$V/g" "$ROOT/packaging/mac/Info.plist" > "$APP/Contents/Info.plist"
printf 'APPL????' > "$APP/Contents/PkgInfo"
cp "$ROOT/packaging/mac/portal" "$APP/Contents/MacOS/portal"
python3 "$ROOT/packaging/mac/icns.py" "$ROOT/packaging/audit-record.png" "$APP/Contents/Resources/portal.icns"
cp "$ROOT/target/audit-record.jar" "$APP/Contents/Resources/app/"
cp "$ROOT"/target/lib/*.jar "$APP/Contents/Resources/app/lib/"
cp -R "$RT" "$APP/Contents/Resources/runtime"
# 읽기 전용 파일이 있으면 맥에서 보안 표시(xattr)를 지울 수 없으므로 모두 쓰기 가능으로
chmod -R u+w "$STAGE"
cp "$ROOT/packaging/mac/설치 안내.txt" "$STAGE/"
# 맥 HFS+는 한글 이름을 자모로 풀어(NFD) 저장하므로 미리 풀어 둔다
python3 -c 'import os,sys,unicodedata as u
for d,ds,fs in os.walk(sys.argv[1],topdown=False):
  for n in ds+fs:
    m=u.normalize("NFD",n)
    if m!=n: os.rename(os.path.join(d,n),os.path.join(d,m))' "$STAGE"
APPN="$(printf %s "$APPN" | python3 -c 'import sys,unicodedata as u;print(u.normalize("NFD",sys.stdin.read()),end="")')"
SIZE=$(( $(du -sm "$STAGE" | cut -f1) + 40 ))
IMG="$T/img.hfs"
truncate -s "${SIZE}M" "$IMG"
mkfs.hfsplus -v "경영진단 Portal" "$IMG" >/dev/null
H="$TOOLS/hfs/hfsplus"
"$H" "$IMG" addall "$STAGE" >/dev/null
"$H" "$IMG" symlink "/Applications" "/Applications" >/dev/null
# 실행 권한
"$H" "$IMG" chmod 755 "/$APPN/Contents/MacOS/portal" >/dev/null
for f in "$RT"/bin/* "$RT"/lib/jspawnhelper; do
  [ -f "$f" ] && "$H" "$IMG" chmod 755 "/$APPN/Contents/Resources/runtime/${f#$RT/}" >/dev/null
done
rm -f "$OUT"; "$TOOLS/dmg/dmg" -c lzma dmg "$IMG" "$OUT" >/dev/null
rm -rf "$T"; ls -la "$OUT"
