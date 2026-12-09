# 내려받기

## 3.8.0판으로 바꾸기 (패치)

이미 설치해서 쓰고 있으면(감사기록 1.3.0판 이상, 감사 포털 1.4.0~1.6.0판) `AuditRecord-Patch-3.8.0.exe` 하나만 받아 실행합니다.
파일 이름을 누른 뒤 오른쪽 위 **Download raw file** 단추로 받습니다. 프로그램 창은 먼저 닫습니다.

- exe가 막히면 `AuditRecord-Patch-3.8.0.zip`을 받아 풀고 `apply-patch.cmd`를 실행합니다.
- 패치는 프로그램 파일(audit-record.jar) 하나만 바꿉니다. 기록과 자료(사용자 폴더\감사기록)는 그대로 둡니다.
- exe 패치는 바탕화면·시작 메뉴의 이름도 **경영진단 Portal**로 바꿉니다. zip의 apply-patch.cmd는 프로그램 파일만 바꾸므로 바로가기 이름은 예전 그대로 남습니다.

```text
AuditRecord-Patch-3.8.0.exe  300913795ffb07f4d9e971966b1fc40d79828669e09801b5f2c1a2e314e71941
AuditRecord-Patch-3.8.0.zip  0540e7a2b69b18eb1e0698719541da57e33ea27bea813908f272ba8519646b5a
```

## 맥(인텔, macOS 11 빅서 이상)에 설치

`AuditRecord-Mac-Intel-3.8.0.dmg`(약 97MB) 하나만 받으면 됩니다. Java가 앱 안에 들어 있어 따로 설치할 것이 없습니다.
(인텔 맥용입니다. 예: MacBook Pro 2013~2020 인텔 모델)

1. 받은 `.dmg`를 두 번 눌러 엽니다.
2. 열린 창에서 `경영진단 Portal`을 옆의 `Applications` 폴더로 끌어 놓습니다.
3. 처음 한 번만: [응용 프로그램] 폴더에서 Control 키를 누른 채 클릭 → [열기] → [열기].
   그래도 열리지 않으면 터미널에서
   `xattr -dr com.apple.quarantine "/Applications/경영진단 Portal.app"` 실행 후 다시 엽니다.
4. 기록은 `~/감사기록`에 저장됩니다. 크롬·엣지가 있으면 전용 창, 없으면 사파리로 열립니다.
5. 새 판이 나오면 새 `.dmg`의 앱으로 바꾸면 됩니다. 기록은 그대로입니다.

```text
AuditRecord-Mac-Intel-3.8.0.dmg  32981c494b7e8c063f4236c40bf9cf74e2102add3e133a382d0cb1a3f443af56
```

받은 파일 확인(맥 터미널): `shasum -a 256 ~/Downloads/AuditRecord-Mac-Intel-3.8.0.dmg`

## 처음 설치 (윈도우)

1. `AuditRecord-Setup.exe`(1.6.0판, 약 98MB)를 받아 설치합니다.
   서명이 없어 Windows에서 경고가 뜨면 「추가 정보」 → 「실행」을 누릅니다.
2. 이어서 위의 `AuditRecord-Patch-3.8.0.exe`를 실행하면 3.8.0판이 됩니다.

```text
AuditRecord-Setup.exe  b31112f89aea70c12416a3fb0c0273e6a0ee32c0deabab650666a3fc0e91d448
```

받은 파일이 맞는지 보려면 명령 프롬프트에서 `certutil -hashfile 파일이름 SHA256`을 실행해 위 값과 견줍니다.

## 예전 데이터 옮기기

### 업무 일정 관리·사규 관리

1. 예전 업무·일정 관리 v2(HTML)에서 **설정 · 데이터 → JSON 내보내기**로 파일을 받습니다.
2. 예전 사규 관리 시스템 v4(HTML)에서 **설정·백업 → JSON 백업**으로 파일을 받습니다.
3. 왼쪽 메뉴 **프로그램 → 백업 옮겨 오기**에 두 파일을 한꺼번에 넣습니다. 처음에는 '전부 바꾸기'를 고릅니다.
   날짜가 다른 백업이 여럿이면 '합치기'로 차례로 넣으면 됩니다.

### 경영 현황판

- 1.7.0~1.9.0판 Portal에서 입력한 현황판 값은 패치 후 그대로 이어집니다(따로 할 일 없음).
- 예전 경영 현황판 HTML 파일에만 있던 값은 그 파일에서 **백업 · 복원 → 지금 파일로 내보내기**로 받은 뒤,
  Portal의 **경영 현황판 → 현황판 설정 → 데이터 → 불러오기**로 넣습니다(지금 현황판 자료를 그 파일 내용으로 바꿉니다).
