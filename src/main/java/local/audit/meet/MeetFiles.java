package local.audit.meet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.springframework.stereotype.Service;

import local.audit.Db;
import local.audit.Kst;
import local.audit.Op;
import local.audit.Txt;

/** 파트 회의 자료의 엑셀 가져오기·내보내기와 월간 업무보고 초안(Word). */
@Service
public class MeetFiles {
    private final MeetService meet;

    public MeetFiles(MeetService meet) { this.meet = meet; }

    // ───────── 엑셀 가져오기 ─────────

    /** 기존 양식(주간입력·회의록·1대1면담 시트)을 가져온다. 같은 주·같은 사람, 같은 날·같은 안건은 덮어쓴다. */
    public Op importExcel(String fileName, byte[] bytes) {
        List<local.audit.tools.Sheet.Table> tables;
        try { tables = local.audit.tools.Sheet.read(fileName, bytes); }
        catch (IOException | RuntimeException e) { return Op.bad("엑셀 파일을 읽지 못했습니다. xlsx·xls로 저장해 다시 올려 주세요."); }
        int[] n = new int[3];
        List<String> skipped = new ArrayList<>();
        Op r = meet.db().run(conn -> {
            for (local.audit.tools.Sheet.Table t : tables) {
                String name = t.name().replace(" ", "");
                if (name.contains("주간입력") || name.contains("주간")) n[0] += weekly(conn, t.rows());
                else if (name.contains("회의록")) n[1] += minutes(conn, t.rows());
                else if (name.contains("면담")) n[2] += ones(conn, t.rows());
                else skipped.add(t.name());
            }
            return Op.ok("가져왔습니다: 주간 입력 " + n[0] + "건, 결정 사항 " + n[1] + "건, 1:1 면담 " + n[2] + "건."
                + (skipped.isEmpty() ? "" : " (가져오지 않은 시트: " + String.join(", ", skipped) + " — 이행률은 다시 계산합니다)"));
        });
        if (r.ok && n[0] + n[1] + n[2] == 0) return Op.bad("가져올 내용이 없습니다. 시트 이름(주간입력·회의록·1대1면담)과 첫 줄 제목을 확인하세요.");
        return r;
    }

    /** 제목 줄을 찾아 열 위치를 정한다. 제목이 없으면 양식 순서대로. */
    static int[] columns(List<List<String>> rows, String must, String[][] keys, int[] header) {
        int[] col = new int[keys.length];
        for (int i = 0; i < keys.length; i++) col[i] = i;
        header[0] = -1;
        for (int r = 0; r < Math.min(rows.size(), 10); r++) {
            List<String> row = rows.get(r);
            if (row.stream().noneMatch(c -> c.replace(" ", "").contains(must))) continue;
            header[0] = r;
            for (int i = 0; i < keys.length; i++) {
                col[i] = -1;
                for (int c = 0; c < row.size() && col[i] < 0; c++) {
                    String h = row.get(c).replace(" ", "").replace("\n", "");
                    boolean all = true;
                    for (String k : keys[i]) if (!h.contains(k)) { all = false; break; }
                    if (all) col[i] = c;
                }
            }
            break;
        }
        return col;
    }

    static String at(List<String> row, int c) { return c < 0 || c >= row.size() ? "" : Txt.str(row.get(c)).strip(); }

    /** 날짜 칸: 2027-01-04, 2027.1.4, 엑셀 날짜 번호(46391) 모두. */
    static LocalDate date(String s) {
        String t = Txt.str(s).strip();
        if (t.matches("\\d{5}(\\.0+)?")) return LocalDate.of(1899, 12, 30).plusDays((long) Double.parseDouble(t));
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(20\\d\\d)\\s*[-./년]\\s*(\\d{1,2})\\s*[-./월]\\s*(\\d{1,2})").matcher(t);
        if (m.find()) {
            try { return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))); } catch (RuntimeException e) { return null; }
        }
        return Kst.date(t);
    }

    static Integer num(String s) {
        String t = Txt.str(s).strip().replaceAll("\\.0+$", "");
        return t.matches("\\d{1,3}") ? Integer.parseInt(t) : null;
    }

    int weekly(java.sql.Connection conn, List<List<String>> rows) throws java.sql.SQLException {
        String[][] keys = { { "주" }, { "이름" }, { "완료" }, { "지난주", "약속" }, { "이행률" }, { "약속", "1" }, { "약속", "2" }, { "약속", "3" }, { "막힌" }, { "논의" }, { "코멘트" } };
        int[] h = new int[1];
        int[] c = columns(rows, "이름", keys, h);
        int n = 0;
        for (int r = h[0] + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            LocalDate d = date(at(row, c[0]));
            String name = Txt.clean(at(row, c[1]), 30, false);
            if (d == null || name.isEmpty()) continue;
            LocalDate w = MeetService.monday(d);
            String mid = MeetService.memberId(conn, name, 0);
            String id = MeetService.ensureEntry(conn, w, mid);
            String p1 = Txt.clean(at(row, c[5]), 200, false), p2 = Txt.clean(at(row, c[6]), 200, false), p3 = Txt.clean(at(row, c[7]), 200, false);
            String blk = Txt.clean(at(row, c[8]), 2000, true), need = at(row, c[9]).toUpperCase(), com = Txt.clean(at(row, c[10]), 2000, true);
            Db.update(conn, "UPDATE MtEntries SET P1=CASE WHEN ?<>'' THEN ? ELSE P1 END, P2=CASE WHEN ?<>'' THEN ? ELSE P2 END, P3=CASE WHEN ?<>'' THEN ? ELSE P3 END,"
                + " Blocker=CASE WHEN ?<>'' THEN ? ELSE Blocker END, Need=?, Comment=CASE WHEN ?<>'' THEN ? ELSE Comment END, CommentAt=CASE WHEN ?<>'' AND CommentAt='' THEN ? ELSE CommentAt END, Updated=? WHERE Id=?",
                p1, p1, p2, p2, p3, p3, blk, blk, need.startsWith("Y") || need.startsWith("예") || need.equals("O") ? 1 : 0, com, com, com, Kst.stamp(), Kst.stamp(), id);
            // 지난주 완료 수·약속 수는 지난주에 한 약속의 이행으로(약속별 완료 여부는 모름)
            Integer done = num(at(row, c[2])), count = num(at(row, c[3]));
            if (count != null && count > 0) {
                String pid = MeetService.ensureEntry(conn, w.minusWeeks(1), mid);
                Db.update(conn, "UPDATE MtEntries SET ImpDone=?, ImpCount=? WHERE Id=?", done == null ? 0 : Math.min(done, count), count, pid);
            }
            n++;
        }
        return n;
    }

    int minutes(java.sql.Connection conn, List<List<String>> rows) throws java.sql.SQLException {
        String[][] keys = { { "회의일" }, { "안건" }, { "제기" }, { "결정" }, { "담당" }, { "기한" }, { "상태" } };
        int[] h = new int[1];
        int[] c = columns(rows, "결정", keys, h);
        int n = 0;
        for (int r = h[0] + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            LocalDate d = date(at(row, c[0]));
            String agenda = Txt.clean(at(row, c[1]), 300, true), dec = Txt.clean(at(row, c[3]), 1000, true);
            if (d == null || agenda.isEmpty() && dec.isEmpty()) continue;
            String st = at(row, c[6]);
            if (!MeetService.DSTATUS.contains(st)) st = "진행";
            LocalDate due = date(at(row, c[5]));
            Map<String, Object> same = Db.row(conn, "SELECT Id FROM MtDecisions WHERE MeetDate=? AND Agenda=? AND Decision=?", d.toString(), agenda, dec);
            if (same != null) Db.update(conn, "UPDATE MtDecisions SET RaisedBy=?, Owner=?, Due=?, Status=? WHERE Id=?",
                Txt.clean(at(row, c[2]), 30, false), Txt.clean(at(row, c[4]), 30, false), due == null ? "" : due.toString(), st, same.get("Id"));
            else Db.update(conn, "INSERT INTO MtDecisions(Id, MeetDate, Agenda, RaisedBy, Decision, Owner, Due, Status, Created, Closed) VALUES (?,?,?,?,?,?,?,?,?,?)",
                Txt.newId(), d.toString(), agenda, Txt.clean(at(row, c[2]), 30, false), dec, Txt.clean(at(row, c[4]), 30, false),
                due == null ? "" : due.toString(), st, Kst.stamp(), "완료".equals(st) ? d.toString() : "");
            n++;
        }
        return n;
    }

    int ones(java.sql.Connection conn, List<List<String>> rows) throws java.sql.SQLException {
        String[][] keys = { { "면담일" }, { "대상" }, { "고민" }, { "지원" }, { "후속" }, { "결과" } };
        int[] h = new int[1];
        int[] c = columns(rows, "대상", keys, h);
        int n = 0;
        for (int r = h[0] + 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            LocalDate d = date(at(row, c[0]));
            String name = Txt.clean(at(row, c[1]), 30, false);
            if (d == null || name.isEmpty()) continue;
            String mid = MeetService.memberId(conn, name, 0);
            String concern = Txt.clean(at(row, c[2]), 2000, true);
            LocalDate fd = date(at(row, c[4]));
            Map<String, Object> same = Db.row(conn, "SELECT Id FROM MtOne WHERE Date=? AND MemberId=? AND Concern=?", d.toString(), mid, concern);
            Object[] v = { Txt.clean(at(row, c[3]), 2000, true), fd == null ? "" : fd.toString(), Txt.clean(at(row, c[5]), 2000, true) };
            if (same != null) Db.update(conn, "UPDATE MtOne SET Support=?, FollowDate=?, FollowResult=? WHERE Id=?", v[0], v[1], v[2], same.get("Id"));
            else Db.update(conn, "INSERT INTO MtOne(Id, Date, MemberId, Concern, Support, FollowDate, FollowResult) VALUES (?,?,?,?,?,?,?)", Txt.newId(), d.toString(), mid, concern, v[0], v[1], v[2]);
            n++;
        }
        return n;
    }

    // ───────── 엑셀 내보내기 ─────────

    public static final List<String> SHEETS = List.of("weekly", "minutes", "one", "rate", "plan", "month", "retro", "history");

    public byte[] exportXls(Set<String> what) throws IOException {
        Map<String, String> names = meet.memberNameById();
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle head = wb.createCellStyle();
            Font bold = wb.createFont();
            bold.setBold(true);
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle wrap = wb.createCellStyle();
            wrap.setWrapText(true);
            if (what.contains("weekly")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> e : meet.db().rows("SELECT e.* FROM MtEntries e LEFT JOIN MtMembers m ON m.Id=e.MemberId ORDER BY e.WeekStart, m.Ord")) {
                    if (!MeetService.submitted(e) && e.get("ImpCount") == null) continue;
                    LocalDate w = LocalDate.parse(Txt.str(e.get("WeekStart")));
                    int[] prev = MeetService.rate(meet.entry(w.minusWeeks(1), Txt.str(e.get("MemberId"))));
                    rows.add(List.of(w.toString(), names.getOrDefault(Txt.str(e.get("MemberId")), ""), prev == null ? "" : prev[0], prev == null ? "" : prev[1], MeetService.pct(prev),
                        e.get("P1"), dmark(e, 1), e.get("P2"), dmark(e, 2), e.get("P3"), dmark(e, 3), e.get("Blocker"), Integer.valueOf(1).equals(e.get("Need")) ? "Y" : "N", e.get("Comment")));
                }
                sheet(wb, head, wrap, "주간입력", List.of("주차(월)", "이름", "지난주 완료 수", "지난주 약속 수", "이행률", "이번 주 약속 1", "완료", "이번 주 약속 2", "완료", "이번 주 약속 3", "완료", "막힌 것·도움 필요", "회의 논의(Y/N)", "파트장 코멘트"), rows);
            }
            if (what.contains("minutes")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> d : meet.db().rows("SELECT * FROM MtDecisions ORDER BY MeetDate, Created"))
                    rows.add(List.of(d.get("MeetDate"), d.get("Agenda"), d.get("RaisedBy"), d.get("Decision"), d.get("Owner"), d.get("Due"), d.get("Status"), d.get("Closed")));
                sheet(wb, head, wrap, "회의록", List.of("회의일", "안건(막힌 것)", "제기자", "결정 사항", "담당", "기한", "상태", "완료일"), rows);
            }
            if (what.contains("one")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> o : meet.db().rows("SELECT * FROM MtOne ORDER BY Date"))
                    rows.add(List.of(o.get("Date"), names.getOrDefault(Txt.str(o.get("MemberId")), ""), o.get("Concern"), o.get("Support"), o.get("FollowDate"), o.get("FollowResult")));
                sheet(wb, head, wrap, "1대1면담", List.of("면담일", "대상", "고민·건의", "파트장 지원 약속", "후속 확인일", "확인 결과"), rows);
            }
            if (what.contains("rate")) {
                Map<String, Object> t = meet.rateTable(MeetService.monday(Kst.today()).minusWeeks(1), 26);
                List<String> h = new ArrayList<>(List.of("이름"));
                for (Object w : (List<?>) t.get("weeks")) h.add(Txt.str(((Map<?, ?>) w).get("w")));
                h.add("평균");
                List<List<Object>> rows = new ArrayList<>();
                for (Object o : (List<?>) t.get("rows")) {
                    Map<?, ?> r = (Map<?, ?>) o;
                    List<Object> row = new ArrayList<>(List.of(r.get("name")));
                    row.addAll((List<?>) r.get("cells"));
                    row.add(r.get("avg"));
                    rows.add(row);
                }
                List<Object> tot = new ArrayList<>(List.of("파트 전체"));
                tot.addAll((List<?>) t.get("total"));
                tot.add(t.get("avg"));
                rows.add(tot);
                sheet(wb, head, wrap, "이행률", h, rows);
            }
            if (what.contains("plan")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> p : meet.plan(null, null, null, null))
                    rows.add(List.of(p.get("No"), p.get("Area"), p.get("Category"), p.get("Name"), p.get("Cycle"), p.get("Quarters"), p.get("Type"), p.get("OpAudit"),
                        Integer.valueOf(1).equals(p.get("NeedsParent")) ? "Y" : "", p.get("Owner"), p.get("Note")));
                sheet(wb, head, wrap, "업무계획", List.of("번호", "영역", "분류", "업무명", "주기", "수행 분기", "구분", "운영·검증", "화재 자료 협조", "담당", "참고 메모"), rows);
            }
            if (what.contains("history")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> h : meet.planHistory(null, null))
                    rows.add(List.of(h.get("AtDisplay"), Txt.str(h.get("PlanName")), h.get("Field"), h.get("Old"), h.get("New"), h.get("Reason")));
                sheet(wb, head, wrap, "계획 변경 이력", List.of("바꾼 때", "업무", "항목", "전", "후", "사유"), rows);
            }
            if (what.contains("month")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> m : meet.db().rows("SELECT m.*, p.No, p.Name, p.Owner FROM MtMonthly m LEFT JOIN MtPlan p ON p.Id=m.PlanId ORDER BY m.Ym, p.No"))
                    rows.add(List.of(m.get("Ym"), Txt.str(m.get("No")), Txt.str(m.get("Name")), Txt.str(m.get("Owner")), m.get("Status"), m.get("Memo")));
                sheet(wb, head, wrap, "월간 진척", List.of("월", "번호", "업무명", "담당", "상태", "메모"), rows);
                List<List<Object>> mm = new ArrayList<>();
                for (Map<String, Object> m : meet.db().rows("SELECT * FROM MtMonthMeet ORDER BY Ym"))
                    mm.add(List.of(m.get("Ym"), m.get("Presenter"), m.get("Title"), m.get("Notes"), Txt.str(m.get("FindTotal")), Txt.str(m.get("FindClosed")), m.get("Env"), m.get("Changes"), m.get("Priorities")));
                sheet(wb, head, wrap, "월간회의", List.of("월", "발표자", "과제명", "발표 메모", "지적 건수", "조치 완료", "환경 변화", "계획 조정", "다음 달 우선순위"), mm);
            }
            if (what.contains("retro")) {
                List<List<Object>> rows = new ArrayList<>();
                for (Map<String, Object> r : meet.db().rows("SELECT * FROM MtRetro ORDER BY Ym"))
                    rows.add(List.of(r.get("Ym"), names.getOrDefault(Txt.str(r.get("MemberId")), ""), r.get("Good"), r.get("Regret"), r.get("ChangeText")));
                sheet(wb, head, wrap, "회고", List.of("월", "이름", "잘된 것", "아쉬운 것", "바꿀 것"), rows);
            }
            if (wb.getNumberOfSheets() == 0) wb.createSheet("빈 시트");
            wb.write(out);
            return out.toByteArray();
        }
    }

    static String dmark(Map<String, Object> e, int i) {
        if (Txt.blank(e.get("P" + i))) return "";
        String d = Txt.str(e.get("D" + i));
        return d.equals("1") ? "완료" : d.equals("0") ? "미완료" : "";
    }

    static void sheet(HSSFWorkbook wb, CellStyle head, CellStyle wrap, String name, List<String> header, List<List<Object>> rows) {
        Sheet s = wb.createSheet(name);
        Row h = s.createRow(0);
        for (int i = 0; i < header.size(); i++) { var c = h.createCell(i); c.setCellValue(header.get(i)); c.setCellStyle(head); }
        int r = 1;
        for (List<Object> row : rows) {
            Row x = s.createRow(r++);
            for (int i = 0; i < row.size(); i++) {
                Object v = row.get(i);
                var c = x.createCell(i);
                if (v instanceof Number n) c.setCellValue(n.doubleValue());
                else { String t = Txt.str(v); if (t.length() > 32000) t = t.substring(0, 32000); c.setCellValue(t); if (t.contains("\n")) c.setCellStyle(wrap); }
            }
        }
        for (int i = 0; i < header.size(); i++) s.setColumnWidth(i, Math.min(60, Math.max(10, header.get(i).length() * 2 + 4)) * 256);
        s.createFreezePane(0, 1);
    }

    // ───────── 월간 업무보고 초안(Word) ─────────

    /** 파트 문서 표준: 여백 위·아래 2.5cm, 좌·우 2cm, 바탕체, 제목 22pt·본문 15pt·표 13pt·꼬마글씨 10pt(파란색), 줄간격 1.3, □→-→· 구조, 표는 음영 없이 모든 테두리. */
    public byte[] reportDocx(YearMonth ym) throws IOException {
        Map<String, Object> s = meet.monthSummary(ym);
        Map<String, Object> mm = meet.monthMeet(ym);
        YearMonth next = ym.plusMonths(1);
        @SuppressWarnings("unchecked") Map<String, Integer> cnt = (Map<String, Integer>) s.get("counts");
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) s.get("rows");
        @SuppressWarnings("unchecked") List<Map<String, Object>> late = (List<Map<String, Object>>) s.get("late");
        StringBuilder b = new StringBuilder();
        b.append(para("▶ (보고) " + ym.getMonthValue() + "월 업무 진척 및 " + next.getMonthValue() + "월 계획", 44, true, null, 0, true));
        b.append(para("", 30, false, null, 0, false));
        int total = (int) s.get("total");
        int done = cnt.get("완료"), normal = cnt.get("정상"), delay = cnt.get("지연"), notyet = cnt.get("미착수");
        String judge = delay == 0 ? "대체로 계획대로 진행" : "지연 " + delay + "건 관리 필요";
        b.append(box(ym.getMonthValue() + "월 대상 업무 " + total + "건 중 완료 " + done + "건, " + judge));
        b.append(dash("상태별: 완료 " + done + "건 · 정상 " + normal + "건 · 지연 " + delay + "건 · 미착수 " + notyet + "건" + (cnt.get("미입력") > 0 ? " · 미입력 " + cnt.get("미입력") + "건" : "")));
        if (!"—".equals(s.get("findRate"))) b.append(dot("지적사항 조치율 " + s.get("findRate") + " (조치 완료 " + s.get("findClosed") + "건 / 지적 " + s.get("findTotal") + "건)"));
        if (!"—".equals(s.get("monthRate"))) b.append(dot("주간 약속 이행률 " + s.get("monthRate")));
        List<List<String>> table = new ArrayList<>();
        table.add(List.of("번호", "업무명", "담당", "상태", "메모"));
        for (Map<String, Object> r : rows) table.add(List.of(Txt.str(r.get("No")), Txt.str(r.get("Name")), Txt.str(r.get("Owner")), Txt.blank(r.get("St")) ? "-" : Txt.str(r.get("St")), Txt.str(r.get("Memo"))));
        if (rows.size() > 0) b.append(table(table, new int[] { 700, 3800, 1300, 1000, 2838 }));
        b.append(para("", 30, false, null, 0, false));
        if (!late.isEmpty()) {
            b.append(box("지연 업무 " + late.size() + "건, 사유 확인 후 일정 조정"));
            for (Map<String, Object> r : late) b.append(dash(r.get("Name") + (Txt.blank(r.get("Owner")) ? "" : "(" + r.get("Owner") + ")") + (Txt.blank(r.get("Memo")) ? "" : ": " + r.get("Memo"))));
            b.append(para("", 30, false, null, 0, false));
        }
        List<Map<String, Object>> nt = meet.targets(next);
        b.append(box(next.getMonthValue() + "월 계획 " + nt.size() + "건" + (Txt.blank(mm.get("Priorities")) ? "" : ", 우선순위 중심 추진")));
        for (String line : lines(mm.get("Priorities"))) b.append(dash(line));
        StringBuilder names = new StringBuilder();
        for (Map<String, Object> x : nt) names.append(names.length() == 0 ? "" : ", ").append(x.get("Name"));
        if (nt.size() > 0) b.append(dot("대상 업무: " + names));
        b.append(para("", 30, false, null, 0, false));
        List<Map<String, Object>> hist = meet.planHistory(null, ym.toString());
        List<String> ch = lines(mm.get("Changes"));
        if (!hist.isEmpty() || !ch.isEmpty() || !lines(mm.get("Env")).isEmpty()) {
            b.append(box("계획 조정 사항"));
            for (String line : lines(mm.get("Env"))) b.append(dash("환경 변화: " + line));
            for (String line : ch) b.append(dash(line));
            for (Map<String, Object> h : hist)
                b.append(dot(Txt.str(h.get("PlanName")) + " " + h.get("Field") + (Txt.blank(h.get("Old")) && Txt.blank(h.get("New")) ? "" : ": " + h.get("Old") + " → " + h.get("New"))
                    + (Txt.blank(h.get("Reason")) ? "" : " (" + h.get("Reason") + ")")));
        }
        b.append(para("* 진척 상태는 " + Kst.today() + " 기준 담당자 입력 내용", 20, false, "0070C0", 0, false));
        return docx(b.toString());
    }

    static List<String> lines(Object text) {
        List<String> out = new ArrayList<>();
        for (String l : Txt.str(text).split("\\R")) { String t = l.strip().replaceFirst("^[-·□▶*]\\s*", ""); if (!t.isEmpty()) out.add(t); }
        return out;
    }

    static String box(String t) { return para("□ " + t, 30, true, null, 0, false); }
    static String dash(String t) { return para("- " + t, 30, false, null, 300, false); }
    static String dot(String t) { return para("· " + t, 30, false, null, 600, false); }

    static String para(String text, int halfPt, boolean bold, String color, int indent, boolean center) {
        StringBuilder p = new StringBuilder("<w:p><w:pPr>");
        if (indent > 0) p.append("<w:ind w:left=\"").append(indent).append("\" w:hanging=\"").append(240).append("\"/>");
        if (center) p.append("<w:jc w:val=\"left\"/>");
        p.append("</w:pPr>");
        if (!text.isEmpty()) p.append(run(text, halfPt, bold, color));
        return p.append("</w:p>").toString();
    }

    static String run(String text, int halfPt, boolean bold, String color) {
        return "<w:r><w:rPr>" + (bold ? "<w:b/>" : "") + (color == null ? "" : "<w:color w:val=\"" + color + "\"/>") + "<w:sz w:val=\"" + halfPt + "\"/><w:szCs w:val=\"" + halfPt + "\"/></w:rPr><w:t xml:space=\"preserve\">"
            + xml(text) + "</w:t></w:r>";
    }

    static String table(List<List<String>> rows, int[] widths) {
        StringBuilder t = new StringBuilder("<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>");
        for (String side : new String[] { "top", "left", "bottom", "right", "insideH", "insideV" }) t.append("<w:").append(side).append(" w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"000000\"/>");
        t.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid>");
        for (int w : widths) t.append("<w:gridCol w:w=\"").append(w).append("\"/>");
        t.append("</w:tblGrid>");
        for (int r = 0; r < rows.size(); r++) {
            t.append("<w:tr>");
            List<String> row = rows.get(r);
            for (int c = 0; c < widths.length; c++) {
                t.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(widths[c]).append("\" w:type=\"dxa\"/></w:tcPr><w:p><w:pPr><w:spacing w:line=\"276\" w:lineRule=\"auto\"/>")
                    .append(r == 0 || c == 0 || c == 3 ? "<w:jc w:val=\"center\"/>" : "").append("</w:pPr>")
                    .append(run(c < row.size() ? row.get(c) : "", 26, r == 0, null)).append("</w:p></w:tc>");
            }
            t.append("</w:tr>");
        }
        return t.append("</w:tbl>").toString();
    }

    static String xml(String s) {
        StringBuilder b = new StringBuilder();
        for (char ch : Txt.str(s).toCharArray()) {
            switch (ch) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                default -> { if (ch >= 0x20 || ch == '\t') b.append(ch); }
            }
        }
        return b.toString();
    }

    static byte[] docx(String body) throws IOException {
        String W = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"";
        String doc = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document " + W + "><w:body>" + body
            + "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1418\" w:right=\"1134\" w:bottom=\"1418\" w:left=\"1134\" w:header=\"851\" w:footer=\"851\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>";
        String styles = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:styles " + W + "><w:docDefaults><w:rPrDefault><w:rPr>"
            + "<w:rFonts w:ascii=\"바탕\" w:eastAsia=\"바탕\" w:hAnsi=\"바탕\" w:cs=\"바탕\"/><w:sz w:val=\"30\"/><w:szCs w:val=\"30\"/><w:lang w:val=\"ko-KR\" w:eastAsia=\"ko-KR\"/></w:rPr></w:rPrDefault>"
            + "<w:pPrDefault><w:pPr><w:spacing w:after=\"0\" w:line=\"312\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>"
            + "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"a\"><w:name w:val=\"Normal\"/></w:style></w:styles>";
        String types = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
            + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
            + "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>";
        String rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>";
        String docRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            put(z, "[Content_Types].xml", types);
            put(z, "_rels/.rels", rels);
            put(z, "word/document.xml", doc);
            put(z, "word/styles.xml", styles);
            put(z, "word/_rels/document.xml.rels", docRels);
        }
        return out.toByteArray();
    }

    static void put(ZipOutputStream z, String name, String text) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(text.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
}
