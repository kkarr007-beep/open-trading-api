package local.audit.meet;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import local.audit.Db;
import local.audit.Kst;
import local.audit.Op;
import local.audit.Settings;
import local.audit.Txt;

/**
 * 파트 회의 자료: 주간 사전 입력(약속 3개·막힌 것), 파트장 코멘트, 주간회의 결정 사항(미완료는 다음 회의로 이월),
 * 이행률, 1:1 면담, 업무계획(연간 업무 목록과 변경 이력), 월간 진척, 월간회의(발표·회고·우선순위), 월간 업무보고 초안.
 * 혼자 쓰는 프로그램이므로 파트원 입력도 파트장이 직접 적는다. 사람은 이 화면의 '파트 명단'으로 관리한다.
 */
@Service
public class MeetService {
    public static final List<String> STATUS = List.of("정상", "지연", "완료", "미착수");
    public static final List<String> DSTATUS = List.of("진행", "완료", "보류");
    public static final List<String> TYPES = List.of("신규", "기존", "통합", "확장");
    public static final List<String> CYCLES = List.of("매월", "분기", "반기", "연 1회", "연중");
    public static final String[] DAYS = { "", "월", "화", "수", "목", "금" };
    /** 1:1 면담 주기(일). 이 기간 넘게 면담이 없으면 표시한다. */
    public static final int ONE_GAP_DAYS = 14;

    private final Db db;
    private final Settings settings;

    public MeetService(Db db, Settings settings) {
        this.db = db;
        this.settings = settings;
        db.tx(conn -> {
            try (var st = conn.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS MtMembers (Id TEXT PRIMARY KEY, Name TEXT NOT NULL, Ord INTEGER NOT NULL DEFAULT 0, Active INTEGER NOT NULL DEFAULT 1)");
                st.execute("""
                    CREATE TABLE IF NOT EXISTS MtEntries (Id TEXT PRIMARY KEY, WeekStart TEXT NOT NULL, MemberId TEXT NOT NULL,
                      P1 TEXT NOT NULL DEFAULT '', P2 TEXT NOT NULL DEFAULT '', P3 TEXT NOT NULL DEFAULT '',
                      D1 TEXT NOT NULL DEFAULT '', D2 TEXT NOT NULL DEFAULT '', D3 TEXT NOT NULL DEFAULT '',
                      Blocker TEXT NOT NULL DEFAULT '', Need INTEGER NOT NULL DEFAULT 0, Comment TEXT NOT NULL DEFAULT '', CommentAt TEXT NOT NULL DEFAULT '',
                      ImpDone INTEGER, ImpCount INTEGER, Updated TEXT NOT NULL DEFAULT '', UNIQUE(WeekStart, MemberId))""");
                st.execute("""
                    CREATE TABLE IF NOT EXISTS MtDecisions (Id TEXT PRIMARY KEY, MeetDate TEXT NOT NULL, Agenda TEXT NOT NULL DEFAULT '', RaisedBy TEXT NOT NULL DEFAULT '',
                      Decision TEXT NOT NULL DEFAULT '', Owner TEXT NOT NULL DEFAULT '', Due TEXT NOT NULL DEFAULT '', Status TEXT NOT NULL DEFAULT '진행',
                      Created TEXT NOT NULL DEFAULT '', Closed TEXT NOT NULL DEFAULT '')""");
                st.execute("""
                    CREATE TABLE IF NOT EXISTS MtOne (Id TEXT PRIMARY KEY, Date TEXT NOT NULL, MemberId TEXT NOT NULL, Concern TEXT NOT NULL DEFAULT '',
                      Support TEXT NOT NULL DEFAULT '', FollowDate TEXT NOT NULL DEFAULT '', FollowResult TEXT NOT NULL DEFAULT '')""");
                st.execute("""
                    CREATE TABLE IF NOT EXISTS MtPlan (Id TEXT PRIMARY KEY, No INTEGER NOT NULL DEFAULT 0, Area TEXT NOT NULL DEFAULT '', Category TEXT NOT NULL DEFAULT '',
                      Name TEXT NOT NULL, Cycle TEXT NOT NULL DEFAULT '', Quarters TEXT NOT NULL DEFAULT '', Type TEXT NOT NULL DEFAULT '', OpAudit TEXT NOT NULL DEFAULT '',
                      NeedsParent INTEGER NOT NULL DEFAULT 0, Owner TEXT NOT NULL DEFAULT '', Note TEXT NOT NULL DEFAULT '', Active INTEGER NOT NULL DEFAULT 1)""");
                st.execute("CREATE TABLE IF NOT EXISTS MtPlanHist (Id TEXT PRIMARY KEY, PlanId TEXT NOT NULL, At TEXT NOT NULL, Field TEXT NOT NULL, Old TEXT NOT NULL DEFAULT '', New TEXT NOT NULL DEFAULT '', Reason TEXT NOT NULL DEFAULT '')");
                st.execute("CREATE TABLE IF NOT EXISTS MtMonthly (Ym TEXT NOT NULL, PlanId TEXT NOT NULL, Status TEXT NOT NULL DEFAULT '', Memo TEXT NOT NULL DEFAULT '', Updated TEXT NOT NULL DEFAULT '', PRIMARY KEY(Ym, PlanId))");
                st.execute("""
                    CREATE TABLE IF NOT EXISTS MtMonthMeet (Ym TEXT PRIMARY KEY, Presenter TEXT NOT NULL DEFAULT '', Title TEXT NOT NULL DEFAULT '', Notes TEXT NOT NULL DEFAULT '',
                      FindTotal INTEGER, FindClosed INTEGER, Priorities TEXT NOT NULL DEFAULT '', Changes TEXT NOT NULL DEFAULT '', Env TEXT NOT NULL DEFAULT '', Updated TEXT NOT NULL DEFAULT '')""");
                st.execute("CREATE TABLE IF NOT EXISTS MtRetro (Ym TEXT NOT NULL, MemberId TEXT NOT NULL, Good TEXT NOT NULL DEFAULT '', Regret TEXT NOT NULL DEFAULT '', ChangeText TEXT NOT NULL DEFAULT '', PRIMARY KEY(Ym, MemberId))");
            }
            if (Settings.meta(conn, "meet.seeded", "").isEmpty()) {
                if (Db.intOf(conn, "SELECT COUNT(*) FROM MtPlan") == 0) seedPlan(conn);
                Settings.put(conn, "meet.seeded", "1");
            }
            return null;
        });
    }

    // ───────── 설정·명단 ─────────

    /** 주간회의 요일(1=월 … 5=금). */
    public int meetDay() { Integer d = Txt.intOrNull(settings.get("meet.day", "1")); return d == null || d < 1 || d > 5 ? 1 : d; }
    public int deadlineHour() { Integer h = Txt.intOrNull(settings.get("meet.deadline", "17")); return h == null || h < 0 || h > 23 ? 17 : h; }
    public String meetTime() { return settings.get("meet.time", "09:00"); }

    public List<Map<String, Object>> members() { return db.rows("SELECT * FROM MtMembers WHERE Active=1 ORDER BY Ord, Name"); }
    public List<Map<String, Object>> allMembers() { return db.rows("SELECT * FROM MtMembers ORDER BY Active DESC, Ord, Name"); }
    public List<String> memberNames() { return members().stream().map(m -> Txt.str(m.get("Name"))).toList(); }

    public Map<String, String> memberNameById() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Map<String, Object> r : allMembers()) m.put(Txt.str(r.get("Id")), Txt.str(r.get("Name")));
        return m;
    }

    /** 명단을 한 줄에 한 명씩 받아 바꾼다. 빠진 사람은 지우지 않고 '쉼'으로 둔다(기록 보존). */
    public Op saveSettings(String roster, String day, String time, String deadline) {
        List<String> names = new ArrayList<>();
        for (String line : Txt.str(roster).split("\\R")) {
            String n = Txt.clean(line, 30, false).strip();
            if (!n.isEmpty() && !names.contains(n)) names.add(n);
        }
        if (names.size() > 30) return Op.bad("명단은 30명까지입니다.");
        Integer d = Txt.intOrNull(day), h = Txt.intOrNull(deadline);
        if (d != null && d >= 1 && d <= 5) settings.set("meet.day", d.toString());
        if (h != null && h >= 0 && h <= 23) settings.set("meet.deadline", h.toString());
        if (Txt.str(time).matches("\\d{1,2}:\\d{2}")) settings.set("meet.time", time);
        return db.run(conn -> {
            Db.update(conn, "UPDATE MtMembers SET Active=0");
            for (int i = 0; i < names.size(); i++) memberId(conn, names.get(i), i + 1);
            return Op.ok("파트 명단과 회의 설정을 저장했습니다. (" + names.size() + "명)");
        });
    }

    /** 이름으로 사람을 찾고, 없으면 만든다. ord가 0보다 크면 순서·활성도 맞춘다. */
    static String memberId(Connection conn, String name, int ord) throws SQLException {
        Map<String, Object> r = Db.row(conn, "SELECT Id FROM MtMembers WHERE Name=?", name);
        if (r != null) {
            if (ord > 0) Db.update(conn, "UPDATE MtMembers SET Ord=?, Active=1 WHERE Id=?", ord, r.get("Id"));
            return Txt.str(r.get("Id"));
        }
        String id = Txt.newId();
        int o = ord > 0 ? ord : Db.intOf(conn, "SELECT COALESCE(MAX(Ord),0)+1 FROM MtMembers");
        Db.update(conn, "INSERT INTO MtMembers(Id, Name, Ord, Active) VALUES (?,?,?,1)", id, name, o);
        return id;
    }

    // ───────── 주 계산 ─────────

    public static LocalDate monday(LocalDate d) { return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)); }

    public static LocalDate week(String text) {
        LocalDate d = Kst.date(text);
        return monday(d == null ? Kst.today() : d);
    }

    public static String weekLabel(LocalDate w) {
        // 그 주 목요일이 속한 달 기준 몇째 주
        LocalDate th = w.plusDays(3);
        int n = (th.getDayOfMonth() - 1) / 7 + 1;
        return th.getMonthValue() + "월 " + n + "주 (" + w.getMonthValue() + "/" + w.getDayOfMonth() + "~" + w.plusDays(4).getMonthValue() + "/" + w.plusDays(4).getDayOfMonth() + ")";
    }

    public LocalDate meetingDate(LocalDate w) { return w.plusDays(meetDay() - 1); }

    /** 사전 입력 마감: 회의 전 영업일 마감 시각. */
    public String deadline(LocalDate w) {
        LocalDate m = meetingDate(w), d = m.minusDays(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.minusDays(1);
        return d.getMonthValue() + "/" + d.getDayOfMonth() + "(" + "월화수목금토일".charAt(d.getDayOfWeek().getValue() - 1) + ") " + deadlineHour() + "시";
    }

    public boolean deadlinePassed(LocalDate w) {
        LocalDate m = meetingDate(w), d = m.minusDays(1);
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.minusDays(1);
        var now = Kst.now();
        return now.toLocalDate().isAfter(d) || now.toLocalDate().equals(d) && now.getHour() >= deadlineHour();
    }

    // ───────── 주간 입력 ─────────

    public Map<String, Object> entry(LocalDate w, String memberId) {
        return db.row("SELECT * FROM MtEntries WHERE WeekStart=? AND MemberId=?", w.toString(), memberId);
    }

    public static boolean submitted(Map<String, Object> e) {
        return e != null && (!Txt.blank(e.get("P1")) || !Txt.blank(e.get("P2")) || !Txt.blank(e.get("P3")) || !Txt.blank(e.get("Blocker")));
    }

    /** 이 주에 한 약속의 이행: {완료, 확인한 약속 수}. 약속별 표시가 없고 엑셀에서 가져온 개수가 있으면 그것으로. 셀 것이 없으면 null. */
    public static int[] rate(Map<String, Object> e) {
        if (e == null) return null;
        int done = 0, total = 0;
        for (int i = 1; i <= 3; i++) {
            if (Txt.blank(e.get("P" + i))) continue;
            String d = Txt.str(e.get("D" + i));
            if (d.equals("1")) { done++; total++; } else if (d.equals("0")) total++;
        }
        if (total > 0) return new int[] { done, total };
        Object ic = e.get("ImpCount"), id = e.get("ImpDone");
        if (ic instanceof Number c && c.intValue() > 0) return new int[] { id instanceof Number n ? Math.min(n.intValue(), c.intValue()) : 0, c.intValue() };
        return null;
    }

    public static String pct(int[] r) { return r == null || r[1] == 0 ? "—" : Math.round(r[0] * 100.0 / r[1]) + "%"; }

    /** 주간 입력 화면: 사람마다 이번 주 입력과 지난주 약속. */
    public List<Map<String, Object>> weekView(LocalDate w) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : members()) {
            String id = Txt.str(m.get("Id"));
            Map<String, Object> e = entry(w, id), prev = entry(w.minusWeeks(1), id);
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("m", m);
            v.put("e", e == null ? Map.of() : e);
            v.put("submitted", submitted(e));
            List<Map<String, Object>> pp = new ArrayList<>();
            if (prev != null) for (int i = 1; i <= 3; i++) {
                if (Txt.blank(prev.get("P" + i))) continue;
                pp.add(Map.of("seq", i, "text", Txt.str(prev.get("P" + i)), "done", Txt.str(prev.get("D" + i))));
            }
            v.put("prev", pp);
            v.put("prevImp", prev != null && pp.isEmpty() && prev.get("ImpCount") != null ? pct(rate(prev)) + " (엑셀에서 가져온 개수)" : "");
            v.put("prevRate", pct(rate(prev)));
            v.put("noComment", submitted(e) && Txt.blank(e.get("Comment")));
            out.add(v);
        }
        return out;
    }

    public Op saveEntry(LocalDate w, String memberId, Map<String, String> p) {
        return db.run(conn -> {
            if (Db.row(conn, "SELECT 1 FROM MtMembers WHERE Id=?", memberId) == null) return Op.fail(404, "사람을 찾지 못했습니다.");
            String id = ensureEntry(conn, w, memberId);
            Map<String, Object> cur = Db.row(conn, "SELECT * FROM MtEntries WHERE Id=?", id);
            String comment = Txt.clean(p.get("comment"), 2000, true);
            boolean commentChanged = p.containsKey("comment") && !comment.equals(Txt.str(cur.get("Comment")));
            Db.update(conn, "UPDATE MtEntries SET P1=?, P2=?, P3=?, Blocker=?, Need=?, Comment=?, CommentAt=?, Updated=? WHERE Id=?",
                Txt.clean(p.get("p1"), 200, false), Txt.clean(p.get("p2"), 200, false), Txt.clean(p.get("p3"), 200, false),
                Txt.clean(p.get("blocker"), 2000, true), "1".equals(p.get("need")) ? 1 : 0,
                p.containsKey("comment") ? comment : cur.get("Comment"),
                commentChanged ? (comment.isEmpty() ? "" : Kst.stamp()) : cur.get("CommentAt"), Kst.stamp(), id);
            // 지난주 약속 완료 체크
            Map<String, Object> prev = Db.row(conn, "SELECT * FROM MtEntries WHERE WeekStart=? AND MemberId=?", w.minusWeeks(1).toString(), memberId);
            if (prev != null) for (int i = 1; i <= 3; i++) {
                String v = p.get("d" + i);
                if (v != null && (v.equals("1") || v.equals("0") || v.isEmpty())) Db.update(conn, "UPDATE MtEntries SET D" + i + "=? WHERE Id=?", v, prev.get("Id"));
            }
            String name = Txt.str(Db.row(conn, "SELECT Name FROM MtMembers WHERE Id=?", memberId).get("Name"));
            return Op.ok(name + " 님의 " + weekLabel(w) + " 입력을 저장했습니다.");
        });
    }

    /** 코멘트만 저장(주간 현황·회의 화면에서). */
    public Op saveComment(LocalDate w, String memberId, String text) {
        return db.run(conn -> {
            String id = ensureEntry(conn, w, memberId);
            String c = Txt.clean(text, 2000, true);
            Db.update(conn, "UPDATE MtEntries SET Comment=?, CommentAt=? WHERE Id=?", c, c.isEmpty() ? "" : Kst.stamp(), id);
            return Op.ok(c.isEmpty() ? "코멘트를 지웠습니다." : "코멘트를 남겼습니다.");
        });
    }

    static String ensureEntry(Connection conn, LocalDate w, String memberId) throws SQLException {
        Map<String, Object> r = Db.row(conn, "SELECT Id FROM MtEntries WHERE WeekStart=? AND MemberId=?", w.toString(), memberId);
        if (r != null) return Txt.str(r.get("Id"));
        String id = Txt.newId();
        Db.update(conn, "INSERT INTO MtEntries(Id, WeekStart, MemberId, Updated) VALUES (?,?,?,?)", id, w.toString(), memberId, Kst.stamp());
        return id;
    }

    // ───────── 이행률 ─────────

    /** 약속한 주 기준 이행률 표. weeks는 오래된 주부터. */
    public Map<String, Object> rateTable(LocalDate lastWeek, int count) {
        List<LocalDate> weeks = new ArrayList<>();
        for (int i = count - 1; i >= 0; i--) weeks.add(lastWeek.minusWeeks(i));
        List<Map<String, Object>> rows = new ArrayList<>();
        int[][] tot = new int[weeks.size()][2];
        for (Map<String, Object> m : members()) {
            List<String> cells = new ArrayList<>();
            int sd = 0, st = 0;
            for (int i = 0; i < weeks.size(); i++) {
                int[] r = rate(entry(weeks.get(i), Txt.str(m.get("Id"))));
                cells.add(r == null ? "—" : pct(r) + " (" + r[0] + "/" + r[1] + ")");
                if (r != null) { tot[i][0] += r[0]; tot[i][1] += r[1]; sd += r[0]; st += r[1]; }
            }
            rows.add(Map.of("name", Txt.str(m.get("Name")), "cells", cells, "avg", pct(new int[] { sd, st })));
        }
        List<String> total = new ArrayList<>();
        List<Integer> points = new ArrayList<>();
        int ad = 0, at = 0;
        for (int[] t : tot) { total.add(t[1] == 0 ? "—" : pct(t) + " (" + t[0] + "/" + t[1] + ")"); points.add(t[1] == 0 ? null : (int) Math.round(t[0] * 100.0 / t[1])); ad += t[0]; at += t[1]; }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("weeks", weeks.stream().map(x -> Map.of("w", x.toString(), "label", x.getMonthValue() + "/" + x.getDayOfMonth())).toList());
        v.put("rows", rows);
        v.put("total", total);
        v.put("avg", pct(new int[] { ad, at }));
        v.put("chart", chart(weeks, points));
        return v;
    }

    /** 파트 전체 이행률 선 그래프(글자 없이 숫자·날짜만 그리는 SVG). */
    static String chart(List<LocalDate> weeks, List<Integer> pts) {
        int W = 720, H = 220, L = 40, R = 16, T = 16, B = 34, n = weeks.size();
        double dx = n <= 1 ? 0 : (W - L - R) / (double) (n - 1);
        StringBuilder s = new StringBuilder("<svg class=\"mt-chart\" viewBox=\"0 0 " + W + " " + H + "\" role=\"img\" aria-label=\"파트 전체 이행률 추이\">");
        for (int y = 0; y <= 100; y += 25) {
            double yy = T + (H - T - B) * (1 - y / 100.0);
            s.append("<line x1=\"").append(L).append("\" x2=\"").append(W - R).append("\" y1=\"").append(f(yy)).append("\" y2=\"").append(f(yy)).append("\" class=\"g\"/>");
            s.append("<text x=\"").append(L - 6).append("\" y=\"").append(f(yy + 4)).append("\" text-anchor=\"end\">").append(y).append("%</text>");
        }
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < n; i++) {
            double x = L + dx * i;
            s.append("<text x=\"").append(f(x)).append("\" y=\"").append(H - 12).append("\" text-anchor=\"middle\">").append(weeks.get(i).getMonthValue()).append('/').append(weeks.get(i).getDayOfMonth()).append("</text>");
            Integer p = pts.get(i);
            if (p == null) continue;
            double y = T + (H - T - B) * (1 - p / 100.0);
            path.append(path.length() == 0 ? "M" : "L").append(f(x)).append(' ').append(f(y));
            s.append("<circle cx=\"").append(f(x)).append("\" cy=\"").append(f(y)).append("\" r=\"3.5\" class=\"p\"/>");
            s.append("<text x=\"").append(f(x)).append("\" y=\"").append(f(y - 8)).append("\" text-anchor=\"middle\" class=\"v\">").append(p).append("</text>");
        }
        if (path.length() > 0) s.append("<path d=\"").append(path).append("\" class=\"l\"/>");
        return s.append("</svg>").toString();
    }

    static String f(double d) { return String.valueOf(Math.round(d * 10) / 10.0); }

    // ───────── 결정 사항 ─────────

    /** 이 회의 전에 정했는데 아직 끝나지 않은 결정(이월). 진행·보류. */
    public List<Map<String, Object>> carried(LocalDate meetDate) {
        List<Map<String, Object>> r = db.rows("SELECT * FROM MtDecisions WHERE MeetDate<? AND Status<>'완료' ORDER BY MeetDate, Created", meetDate.toString());
        for (Map<String, Object> d : r) decorate(d);
        return r;
    }

    public List<Map<String, Object>> decisionsOn(LocalDate meetDate) {
        List<Map<String, Object>> r = db.rows("SELECT * FROM MtDecisions WHERE MeetDate=? ORDER BY Created", meetDate.toString());
        for (Map<String, Object> d : r) decorate(d);
        return r;
    }

    public List<Map<String, Object>> decisions(String status) {
        List<Map<String, Object>> r = Txt.blank(status) ? db.rows("SELECT * FROM MtDecisions ORDER BY MeetDate DESC, Created DESC")
            : db.rows("SELECT * FROM MtDecisions WHERE Status=? ORDER BY MeetDate DESC, Created DESC", status);
        for (Map<String, Object> d : r) decorate(d);
        return r;
    }

    void decorate(Map<String, Object> d) {
        String due = Txt.str(d.get("Due"));
        d.put("late", !due.isEmpty() && !"완료".equals(d.get("Status")) && due.compareTo(Kst.today().toString()) < 0);
        LocalDate md = Kst.date(d.get("MeetDate"));
        d.put("weeksOpen", md == null || "완료".equals(d.get("Status")) ? 0 : (int) ChronoUnit.WEEKS.between(md, Kst.today()));
    }

    public Op addDecision(Map<String, String> p) {
        LocalDate md = Kst.date(p.get("meetDate"));
        String decision = Txt.clean(p.get("decision"), 1000, true), agenda = Txt.clean(p.get("agenda"), 300, true);
        if (md == null) return Op.bad("회의일을 넣으세요.");
        if (decision.isEmpty() && agenda.isEmpty()) return Op.bad("안건이나 결정 내용을 적으세요.");
        LocalDate due = Kst.date(p.get("due"));
        String id = Txt.newId();
        return db.run(conn -> {
            Db.update(conn, "INSERT INTO MtDecisions(Id, MeetDate, Agenda, RaisedBy, Decision, Owner, Due, Status, Created) VALUES (?,?,?,?,?,?,?,?,?)",
                id, md.toString(), agenda, Txt.clean(p.get("raisedBy"), 30, false), decision, Txt.clean(p.get("owner"), 30, false),
                due == null ? "" : due.toString(), "진행", Kst.stamp());
            return Op.ok("결정 사항을 기록했습니다.", id);
        });
    }

    public Op updateDecision(String id, Map<String, String> p) {
        return db.run(conn -> {
            Map<String, Object> d = Db.row(conn, "SELECT * FROM MtDecisions WHERE Id=?", id);
            if (d == null) return Op.fail(404, "결정 사항을 찾지 못했습니다.");
            String st = p.getOrDefault("status", Txt.str(d.get("Status")));
            if (!DSTATUS.contains(st)) return Op.bad("상태는 진행·완료·보류 중 하나입니다.");
            LocalDate due = p.containsKey("due") ? Kst.date(p.get("due")) : Kst.date(d.get("Due"));
            Db.update(conn, "UPDATE MtDecisions SET Status=?, Closed=?, Due=?, Owner=?, Decision=?, Agenda=? WHERE Id=?", st,
                "완료".equals(st) ? (Txt.blank(d.get("Closed")) ? Kst.today().toString() : d.get("Closed")) : "",
                due == null ? "" : due.toString(),
                p.containsKey("owner") ? Txt.clean(p.get("owner"), 30, false) : d.get("Owner"),
                p.containsKey("decision") ? Txt.clean(p.get("decision"), 1000, true) : d.get("Decision"),
                p.containsKey("agenda") ? Txt.clean(p.get("agenda"), 300, true) : d.get("Agenda"), id);
            return Op.ok("결정 사항을 '" + st + "'(으)로 바꿨습니다.");
        });
    }

    public Op deleteDecision(String id) {
        return db.run(conn -> Db.update(conn, "DELETE FROM MtDecisions WHERE Id=?", id) == 0 ? Op.fail(404, "결정 사항을 찾지 못했습니다.") : Op.ok("결정 사항을 지웠습니다."));
    }

    // ───────── 1:1 면담 ─────────

    public List<Map<String, Object>> ones(String memberId) {
        Map<String, String> names = memberNameById();
        List<Map<String, Object>> r = Txt.blank(memberId) ? db.rows("SELECT * FROM MtOne ORDER BY Date DESC")
            : db.rows("SELECT * FROM MtOne WHERE MemberId=? ORDER BY Date DESC", memberId);
        String today = Kst.today().toString();
        Set<String> active = new java.util.HashSet<>();
        for (Map<String, Object> m : members()) active.add(Txt.str(m.get("Id")));
        for (Map<String, Object> o : r) {
            o.put("Name", names.getOrDefault(Txt.str(o.get("MemberId")), "?"));
            o.put("Rested", !active.contains(Txt.str(o.get("MemberId"))));
            String fd = Txt.str(o.get("FollowDate"));
            o.put("followDue", !fd.isEmpty() && fd.compareTo(today) <= 0 && Txt.blank(o.get("FollowResult")));
        }
        return r;
    }

    /** 후속 확인일이 지났는데 확인 결과가 없는 면담. */
    public List<Map<String, Object>> followDue() { return ones("").stream().filter(o -> (Boolean) o.get("followDue")).toList(); }

    /** 2주 넘게 면담이 없는 사람(한 번도 없으면 '기록 없음'). */
    public List<Map<String, Object>> oneGaps() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : members()) {
            Map<String, Object> last = db.row("SELECT MAX(Date) AS D FROM MtOne WHERE MemberId=?", m.get("Id"));
            LocalDate d = last == null ? null : Kst.date(last.get("D"));
            long days = d == null ? -1 : ChronoUnit.DAYS.between(d, Kst.today());
            if (d == null || days >= ONE_GAP_DAYS)
                out.add(Map.of("id", m.get("Id"), "name", m.get("Name"), "last", d == null ? "기록 없음" : d.toString(), "days", days));
        }
        return out;
    }

    public Op saveOne(String id, Map<String, String> p) {
        LocalDate date = Kst.date(p.get("date"));
        String member = Txt.str(p.get("memberId"));
        if (date == null) return Op.bad("면담일을 넣으세요.");
        LocalDate fd = Kst.date(p.get("followDate"));
        return db.run(conn -> {
            if (Db.row(conn, "SELECT 1 FROM MtMembers WHERE Id=?", member) == null) return Op.bad("대상을 고르세요.");
            Object[] vals = { date.toString(), member, Txt.clean(p.get("concern"), 2000, true), Txt.clean(p.get("support"), 2000, true),
                fd == null ? "" : fd.toString(), Txt.clean(p.get("followResult"), 2000, true) };
            if (Txt.blank(id)) {
                String nid = Txt.newId();
                Db.update(conn, "INSERT INTO MtOne(Date, MemberId, Concern, Support, FollowDate, FollowResult, Id) VALUES (?,?,?,?,?,?,?)", append(vals, nid));
                return Op.ok("면담 기록을 남겼습니다.", nid);
            }
            if (Db.update(conn, "UPDATE MtOne SET Date=?, MemberId=?, Concern=?, Support=?, FollowDate=?, FollowResult=? WHERE Id=?", append(vals, id)) == 0)
                return Op.fail(404, "면담 기록을 찾지 못했습니다.");
            return Op.ok("면담 기록을 고쳤습니다.", id);
        });
    }

    public Op deleteOne(String id) {
        return db.run(conn -> Db.update(conn, "DELETE FROM MtOne WHERE Id=?", id) == 0 ? Op.fail(404, "면담 기록을 찾지 못했습니다.") : Op.ok("면담 기록을 지웠습니다."));
    }

    static Object[] append(Object[] a, Object x) { Object[] b = java.util.Arrays.copyOf(a, a.length + 1); b[a.length] = x; return b; }

    // ───────── 업무계획 ─────────

    static final String[][] FIELDS = { { "No", "번호" }, { "Area", "영역" }, { "Category", "분류" }, { "Name", "업무명" }, { "Cycle", "주기" }, { "Quarters", "수행 분기" },
        { "Type", "구분" }, { "OpAudit", "운영·검증" }, { "NeedsParent", "화재 자료 협조" }, { "Owner", "담당" }, { "Note", "참고 메모" } };

    public List<Map<String, Object>> plan(String area, String quarter, String owner, String q) {
        List<Map<String, Object>> all = db.rows("SELECT * FROM MtPlan WHERE Active=1 ORDER BY No, Name");
        Integer qq = Txt.intOrNull(quarter);
        all.removeIf(x -> !Txt.blank(area) && !area.equals(x.get("Area"))
            || qq != null && !quarters(Txt.str(x.get("Quarters")), Txt.str(x.get("Cycle"))).contains(qq)
            || !Txt.blank(owner) && !Txt.str(x.get("Owner")).contains(owner)
            || !Txt.blank(q) && !(Txt.str(x.get("Name")) + " " + x.get("Category") + " " + x.get("Note")).contains(q.strip()));
        return all;
    }

    public List<String> areas() { return db.rows("SELECT Area FROM MtPlan WHERE Active=1 AND Area<>'' GROUP BY Area ORDER BY MIN(No)").stream().map(r -> Txt.str(r.get("Area"))).toList(); }

    public Map<String, Object> planItem(String id) { return db.row("SELECT * FROM MtPlan WHERE Id=?", id); }

    public List<Map<String, Object>> planHistory(String planId, String ym) {
        List<Map<String, Object>> r;
        if (!Txt.blank(planId)) r = db.rows("SELECT h.*, p.Name AS PlanName FROM MtPlanHist h LEFT JOIN MtPlan p ON p.Id=h.PlanId WHERE h.PlanId=? ORDER BY h.At DESC", planId);
        else if (!Txt.blank(ym)) r = db.rows("SELECT h.*, p.Name AS PlanName FROM MtPlanHist h LEFT JOIN MtPlan p ON p.Id=h.PlanId WHERE substr(h.At,1,7)=? ORDER BY h.At", ym);
        else r = db.rows("SELECT h.*, p.Name AS PlanName FROM MtPlanHist h LEFT JOIN MtPlan p ON p.Id=h.PlanId ORDER BY h.At DESC LIMIT 200");
        for (Map<String, Object> h : r) h.put("AtDisplay", Kst.display(Txt.str(h.get("At"))));
        return r;
    }

    /** 업무계획을 고친다(새로 넣기는 id 없음). 바뀐 칸마다 이력을 남긴다. */
    public Op savePlan(String id, Map<String, String> p) {
        String name = Txt.clean(p.get("name"), 200, false);
        if (name.isEmpty()) return Op.bad("업무명을 적으세요.");
        String reason = Txt.clean(p.get("reason"), 300, false);
        Map<String, String> nv = new LinkedHashMap<>();
        Integer no = Txt.intOrNull(p.get("no"));
        nv.put("No", no == null ? "0" : no.toString());
        nv.put("Area", Txt.clean(p.get("area"), 40, false));
        nv.put("Category", Txt.clean(p.get("category"), 40, false));
        nv.put("Name", name);
        nv.put("Cycle", Txt.clean(p.get("cycle"), 20, false));
        nv.put("Quarters", Txt.clean(p.get("quarters"), 40, false));
        nv.put("Type", Txt.clean(p.get("type"), 10, false));
        nv.put("OpAudit", Txt.clean(p.get("opAudit"), 10, false));
        nv.put("NeedsParent", "1".equals(p.get("needsParent")) ? "1" : "0");
        nv.put("Owner", Txt.clean(p.get("owner"), 60, false));
        nv.put("Note", Txt.clean(p.get("note"), 4000, true));
        return db.run(conn -> {
            String at = Kst.stamp();
            if (Txt.blank(id)) {
                String nid = Txt.newId();
                if (no == null) nv.put("No", String.valueOf(Db.intOf(conn, "SELECT COALESCE(MAX(No),0)+1 FROM MtPlan WHERE Active=1")));
                Db.update(conn, "INSERT INTO MtPlan(Id, No, Area, Category, Name, Cycle, Quarters, Type, OpAudit, NeedsParent, Owner, Note, Active) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,1)",
                    nid, Integer.parseInt(nv.get("No")), nv.get("Area"), nv.get("Category"), nv.get("Name"), nv.get("Cycle"), nv.get("Quarters"), nv.get("Type"),
                    nv.get("OpAudit"), Integer.parseInt(nv.get("NeedsParent")), nv.get("Owner"), nv.get("Note"));
                hist(conn, nid, at, "추가", "", name, reason);
                return Op.ok("업무계획에 '" + name + "'을(를) 넣었습니다.", nid);
            }
            Map<String, Object> cur = Db.row(conn, "SELECT * FROM MtPlan WHERE Id=?", id);
            if (cur == null) return Op.fail(404, "업무를 찾지 못했습니다.");
            int n = 0;
            for (String[] f : FIELDS) {
                String old = Txt.str(cur.get(f[0])), now = nv.get(f[0]);
                if (old.equals(now)) continue;
                Db.update(conn, "UPDATE MtPlan SET " + f[0] + "=? WHERE Id=?", f[0].equals("No") || f[0].equals("NeedsParent") ? (Object) Integer.parseInt(now) : now, id);
                if (!f[0].equals("Note")) hist(conn, id, at, f[1], f[0].equals("NeedsParent") ? yn(old) : old, f[0].equals("NeedsParent") ? yn(now) : now, reason);
                else hist(conn, id, at, f[1], "", "고침", reason);
                n++;
            }
            return Op.ok(n == 0 ? "바뀐 내용이 없습니다." : "'" + name + "'의 " + n + "개 항목을 고치고 이력을 남겼습니다.", id);
        });
    }

    static String yn(String v) { return "1".equals(v) ? "필요" : "-"; }

    public Op deletePlan(String id, String reason) {
        return db.run(conn -> {
            Map<String, Object> cur = Db.row(conn, "SELECT * FROM MtPlan WHERE Id=? AND Active=1", id);
            if (cur == null) return Op.fail(404, "업무를 찾지 못했습니다.");
            Db.update(conn, "UPDATE MtPlan SET Active=0 WHERE Id=?", id);
            hist(conn, id, Kst.stamp(), "삭제", Txt.str(cur.get("Name")), "", Txt.clean(reason, 300, false));
            return Op.ok("'" + cur.get("Name") + "'을(를) 업무계획에서 뺐습니다. 지난 진척 기록과 이력은 남습니다.");
        });
    }

    static void hist(Connection conn, String planId, String at, String field, String old, String now, String reason) throws SQLException {
        Db.update(conn, "INSERT INTO MtPlanHist(Id, PlanId, At, Field, Old, New, Reason) VALUES (?,?,?,?,?,?,?)", Txt.newId(), planId, at, field, old, now, reason);
    }

    private static final Pattern RANGE = Pattern.compile("([1-4])\\s*~\\s*([1-4])"), ONE = Pattern.compile("([1-4])\\s*Q", Pattern.CASE_INSENSITIVE);

    /** 수행 분기 글('1~4Q', '2Q, 4Q', '상반기', '하반기(보류)')을 분기 번호로. 보류는 빈 집합. */
    public static Set<Integer> quarters(String text, String cycle) {
        Set<Integer> s = new TreeSet<>();
        String t = Txt.str(text);
        if (t.contains("보류")) return s;
        Matcher m = RANGE.matcher(t);
        while (m.find()) for (int i = Integer.parseInt(m.group(1)); i <= Integer.parseInt(m.group(2)); i++) s.add(i);
        m = ONE.matcher(t);
        while (m.find()) s.add(Integer.parseInt(m.group(1)));
        if (t.contains("상반기")) { s.add(1); s.add(2); }
        if (t.contains("하반기")) { s.add(3); s.add(4); }
        if (t.contains("연중") || s.isEmpty() && (Txt.str(cycle).contains("매월") || Txt.str(cycle).contains("연중"))) for (int i = 1; i <= 4; i++) s.add(i);
        return s;
    }

    /** 그 달에 할 업무: 수행 분기에 그 달이 들어가는 업무. */
    public static boolean inMonth(Map<String, Object> item, YearMonth ym) {
        return quarters(Txt.str(item.get("Quarters")), Txt.str(item.get("Cycle"))).contains((ym.getMonthValue() - 1) / 3 + 1);
    }

    public List<Map<String, Object>> targets(YearMonth ym) {
        return db.rows("SELECT * FROM MtPlan WHERE Active=1 ORDER BY No, Name").stream().filter(x -> inMonth(x, ym)).toList();
    }

    public List<Map<String, Object>> onHold() {
        return db.rows("SELECT * FROM MtPlan WHERE Active=1 ORDER BY No").stream().filter(x -> Txt.str(x.get("Quarters")).contains("보류")).toList();
    }

    // ───────── 월간 진척 ─────────

    public static YearMonth ym(String text) {
        try { return Txt.blank(text) ? YearMonth.from(Kst.today()) : YearMonth.parse(text.strip().substring(0, 7)); }
        catch (RuntimeException e) { return YearMonth.from(Kst.today()); }
    }

    /** 이번 달 대상 업무와 상태·메모(입력 전이면 지난달 상태를 참고로). */
    public List<Map<String, Object>> monthRows(YearMonth ym) {
        Map<String, Map<String, Object>> cur = new LinkedHashMap<>(), prev = new LinkedHashMap<>();
        for (Map<String, Object> r : db.rows("SELECT * FROM MtMonthly WHERE Ym=?", ym.toString())) cur.put(Txt.str(r.get("PlanId")), r);
        for (Map<String, Object> r : db.rows("SELECT * FROM MtMonthly WHERE Ym=?", ym.minusMonths(1).toString())) prev.put(Txt.str(r.get("PlanId")), r);
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> x : targets(ym)) {
            out.add(monthRow(x, cur.get(Txt.str(x.get("Id"))), prev.get(Txt.str(x.get("Id"))), false));
            seen.add(Txt.str(x.get("Id")));
        }
        // 대상이 아닌데 이 달 기록이 있는 업무(계획을 바꾼 경우)도 보여 준다
        for (Map.Entry<String, Map<String, Object>> e : cur.entrySet()) {
            if (seen.contains(e.getKey())) continue;
            Map<String, Object> x = planItem(e.getKey());
            if (x != null) out.add(monthRow(x, e.getValue(), prev.get(e.getKey()), true));
        }
        return out;
    }

    static Map<String, Object> monthRow(Map<String, Object> x, Map<String, Object> cur, Map<String, Object> prev, boolean extra) {
        Map<String, Object> v = new LinkedHashMap<>(x);
        v.put("St", cur == null ? "" : Txt.str(cur.get("Status")));
        v.put("Memo", cur == null ? "" : Txt.str(cur.get("Memo")));
        v.put("PrevSt", prev == null ? "" : Txt.str(prev.get("Status")));
        v.put("extra", extra);
        return v;
    }

    public Op saveMonth(YearMonth ym, Map<String, String> p) {
        return db.run(conn -> {
            int n = 0;
            for (Map.Entry<String, String> e : p.entrySet()) {
                if (!e.getKey().startsWith("st_")) continue;
                String pid = e.getKey().substring(3);
                if (!Txt.isId(pid)) continue;
                String st = STATUS.contains(e.getValue()) ? e.getValue() : "";
                String memo = Txt.clean(p.get("memo_" + pid), 300, false);
                if (st.isEmpty() && memo.isEmpty()) { Db.update(conn, "DELETE FROM MtMonthly WHERE Ym=? AND PlanId=?", ym.toString(), pid); continue; }
                Db.update(conn, "INSERT INTO MtMonthly(Ym, PlanId, Status, Memo, Updated) VALUES (?,?,?,?,?) ON CONFLICT(Ym, PlanId) DO UPDATE SET Status=excluded.Status, Memo=excluded.Memo, Updated=excluded.Updated",
                    ym.toString(), pid, st, memo, Kst.stamp());
                n++;
            }
            if (p.containsKey("findTotal")) {
                ensureMonthMeet(conn, ym);
                Db.update(conn, "UPDATE MtMonthMeet SET FindTotal=?, FindClosed=?, Updated=? WHERE Ym=?", Txt.intOrNull(p.get("findTotal")), Txt.intOrNull(p.get("findClosed")), Kst.stamp(), ym.toString());
            }
            return Op.ok(ym.getMonthValue() + "월 진척 " + n + "건을 저장했습니다.");
        });
    }

    public Map<String, Object> monthMeet(YearMonth ym) {
        Map<String, Object> r = db.row("SELECT * FROM MtMonthMeet WHERE Ym=?", ym.toString());
        if (r == null) {
            r = new LinkedHashMap<>();
            for (String k : List.of("Presenter", "Title", "Notes", "Priorities", "Changes", "Env", "Updated")) r.put(k, "");
            r.put("FindTotal", null);
            r.put("FindClosed", null);
        }
        return r;
    }

    static void ensureMonthMeet(Connection conn, YearMonth ym) throws SQLException {
        Db.update(conn, "INSERT OR IGNORE INTO MtMonthMeet(Ym) VALUES (?)", ym.toString());
    }

    /** 이번 달 발표 차례: 지난달 발표자 다음 사람(명단 순서). */
    public String nextPresenter(YearMonth ym) {
        List<String> names = memberNames();
        if (names.isEmpty()) return "";
        for (int back = 1; back <= 12; back++) {
            String last = Txt.str(monthMeet(ym.minusMonths(back)).get("Presenter"));
            int i = names.indexOf(last);
            if (i >= 0) return names.get((i + back) % names.size());
        }
        return names.get(0);
    }

    public Op saveMonthMeet(YearMonth ym, String section, Map<String, String> p) {
        return db.run(conn -> {
            ensureMonthMeet(conn, ym);
            String y = ym.toString(), at = Kst.stamp();
            switch (section) {
                case "present" -> Db.update(conn, "UPDATE MtMonthMeet SET Presenter=?, Title=?, Notes=?, Updated=? WHERE Ym=?",
                    Txt.clean(p.get("presenter"), 30, false), Txt.clean(p.get("title"), 200, false), Txt.clean(p.get("notes"), 4000, true), at, y);
                case "adjust" -> Db.update(conn, "UPDATE MtMonthMeet SET Env=?, Changes=?, Updated=? WHERE Ym=?",
                    Txt.clean(p.get("env"), 4000, true), Txt.clean(p.get("changes"), 4000, true), at, y);
                case "next" -> Db.update(conn, "UPDATE MtMonthMeet SET Priorities=?, Updated=? WHERE Ym=?", Txt.clean(p.get("priorities"), 4000, true), at, y);
                case "find" -> Db.update(conn, "UPDATE MtMonthMeet SET FindTotal=?, FindClosed=?, Updated=? WHERE Ym=?", Txt.intOrNull(p.get("findTotal")), Txt.intOrNull(p.get("findClosed")), at, y);
                case "retro" -> {
                    for (Map<String, Object> m : members()) {
                        String id = Txt.str(m.get("Id"));
                        String g = Txt.clean(p.get("g_" + id), 300, false), r = Txt.clean(p.get("r_" + id), 300, false), c = Txt.clean(p.get("c_" + id), 300, false);
                        Db.update(conn, "INSERT INTO MtRetro(Ym, MemberId, Good, Regret, ChangeText) VALUES (?,?,?,?,?) ON CONFLICT(Ym, MemberId) DO UPDATE SET Good=excluded.Good, Regret=excluded.Regret, ChangeText=excluded.ChangeText",
                            y, id, g, r, c);
                    }
                }
                default -> { return Op.bad("저장할 항목을 알 수 없습니다."); }
            }
            return Op.ok(ym.getMonthValue() + "월 월간회의 기록을 저장했습니다.");
        });
    }

    public Map<String, Map<String, Object>> retros(YearMonth ym) {
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        for (Map<String, Object> r : db.rows("SELECT * FROM MtRetro WHERE Ym=?", ym.toString())) m.put(Txt.str(r.get("MemberId")), r);
        return m;
    }

    /** 월간 요약: 상태별 건수, 지연 목록, 지적사항 조치율, 그 달 주간 이행률. */
    public Map<String, Object> monthSummary(YearMonth ym) {
        List<Map<String, Object>> rows = monthRows(ym);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String s : STATUS) counts.put(s, 0);
        counts.put("미입력", 0);
        List<Map<String, Object>> late = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String st = Txt.str(r.get("St"));
            counts.merge(st.isEmpty() ? "미입력" : st, 1, Integer::sum);
            if ("지연".equals(st)) late.add(r);
        }
        Map<String, Object> mm = monthMeet(ym);
        Integer ft = mm.get("FindTotal") instanceof Number n ? n.intValue() : null, fc = mm.get("FindClosed") instanceof Number n2 ? n2.intValue() : null;
        // 그 달에 월요일이 있는 주들의 이행률(그 주에 한 약속 기준)
        List<Map<String, Object>> weeks = new ArrayList<>();
        int sd = 0, stt = 0;
        for (LocalDate w = monday(ym.atDay(1)); !w.isAfter(ym.atEndOfMonth()); w = w.plusWeeks(1)) {
            if (w.isBefore(ym.atDay(1))) continue;
            int d = 0, t = 0;
            for (Map<String, Object> m : members()) { int[] r = rate(entry(w, Txt.str(m.get("Id")))); if (r != null) { d += r[0]; t += r[1]; } }
            weeks.add(Map.of("label", weekLabel(w), "rate", pct(new int[] { d, t })));
            sd += d; stt += t;
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("rows", rows);
        v.put("counts", counts);
        v.put("late", late);
        v.put("total", rows.size());
        v.put("findTotal", ft);
        v.put("findClosed", fc);
        v.put("findRate", ft == null || ft == 0 || fc == null ? "—" : Math.round(fc * 100.0 / ft) + "%");
        v.put("weeks", weeks);
        v.put("monthRate", pct(new int[] { sd, stt }));
        return v;
    }

    // ───────── 회의 홈 ─────────

    public Map<String, Object> home() {
        LocalDate w = monday(Kst.today());
        List<Map<String, Object>> wk = weekView(w);
        List<String> missing = new ArrayList<>(), noComment = new ArrayList<>();
        for (Map<String, Object> v : wk) {
            String n = Txt.str(((Map<?, ?>) v.get("m")).get("Name"));
            if (!(Boolean) v.get("submitted")) missing.add(n);
            if ((Boolean) v.get("noComment")) noComment.add(n);
        }
        LocalDate md = meetingDate(w);
        List<Map<String, Object>> open = carried(md.plusDays(1));
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("week", w.toString());
        h.put("weekLabel", weekLabel(w));
        h.put("deadline", deadline(w));
        h.put("deadlinePassed", deadlinePassed(w));
        h.put("meetDate", md.toString());
        h.put("members", wk.size());
        h.put("missing", missing);
        h.put("noComment", noComment);
        h.put("openDecisions", open);
        h.put("lateDecisions", open.stream().filter(d -> (Boolean) d.get("late")).count());
        h.put("followDue", followDue());
        h.put("oneGaps", oneGaps());
        YearMonth ym = YearMonth.from(Kst.today());
        h.put("ym", ym.toString());
        h.put("month", monthSummary(ym));
        h.put("lastRate", pct(partRate(w.minusWeeks(1))));
        return h;
    }

    int[] partRate(LocalDate w) {
        int d = 0, t = 0;
        for (Map<String, Object> m : members()) { int[] r = rate(entry(w, Txt.str(m.get("Id")))); if (r != null) { d += r[0]; t += r[1]; } }
        return new int[] { d, t };
    }

    public List<Map<String, Object>> memberRates(LocalDate w) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : members()) {
            int[] r = rate(entry(w, Txt.str(m.get("Id"))));
            out.add(Map.of("name", m.get("Name"), "rate", pct(r), "count", r == null ? "약속 없음" : r[0] + "/" + r[1], "pct", r == null || r[1] == 0 ? -1 : (int) Math.round(r[0] * 100.0 / r[1])));
        }
        return out;
    }

    /** 막힌 것 목록: 논의 필요 건이 위로. */
    public List<Map<String, Object>> blockers(LocalDate w) {
        Map<String, String> names = memberNameById();
        List<Map<String, Object>> r = db.rows("SELECT e.* FROM MtEntries e JOIN MtMembers m ON m.Id=e.MemberId WHERE e.WeekStart=? AND e.Blocker<>'' ORDER BY e.Need DESC, m.Ord", w.toString());
        for (Map<String, Object> e : r) e.put("Name", names.get(Txt.str(e.get("MemberId"))));
        return r;
    }

    // ───────── 초기 업무계획('27년 32개) ─────────

    static final String[][] SEED = {
        { "1", "고객 관점 진단", "고객 접점", "보상 고객 여정 진단", "연 1회", "2Q", "신규", "" },
        { "2", "고객 관점 진단", "고객 접점", "장기 미결·지급 지연 점검", "분기", "1~4Q", "신규", "Y" },
        { "3", "고객 관점 진단", "고객 접점", "보상 수신율·콜백 점검", "매월", "1~4Q", "기존", "" },
        { "4", "고객 관점 진단", "고객 접점", "민원·분쟁 원인 분석", "매월", "1~4Q", "통합", "" },
        { "5", "고객 관점 진단", "고객 접점", "고객 응대 미스터리쇼핑", "반기", "2Q, 4Q", "신규", "" },
        { "6", "고객 관점 진단", "고객 접점", "평가지표 고객 관점 점검", "연 1회", "1Q", "신규", "" },
        { "7", "고객 관점 진단", "고객 접점", "지급 적정성 양방향 점검", "연 1회", "3Q", "확장", "" },
        { "8", "고객 관점 진단", "변화 대응", "고객사업부 허브센터 전환 진단", "연 1회", "2Q", "확장", "" },
        { "9", "고객 관점 진단", "변화 대응", "거점별 보상 재편 안착 진단", "연 1회", "3Q", "신규", "" },
        { "10", "고객 관점 진단", "변화 대응", "고객응대 직원 보호 체계 점검", "연 1회", "하반기(보류)", "신규", "" },
        { "11", "기본 통제", "청렴·부정", "법인카드 점검", "매월", "1~4Q", "기존", "" },
        { "12", "기본 통제", "청렴·부정", "임직원 보험금 청구 점검", "매월", "1~4Q", "기존", "" },
        { "13", "기본 통제", "청렴·부정", "협력사 관리 진단", "연 1회", "3Q", "통합", "" },
        { "14", "기본 통제", "청렴·부정", "자원 관리 점검", "연 1회", "4Q", "통합", "" },
        { "15", "기본 통제", "청렴·부정", "부정·부실 테마 점검", "반기", "2Q, 4Q", "기존", "" },
        { "16", "기본 통제", "고객정보 보호", "퇴직·전보자 계정 회수 점검", "분기", "1~4Q", "신규", "Y" },
        { "17", "기본 통제", "고객정보 보호", "고객정보 조회 적정성 점검", "분기", "1~4Q", "신규", "Y" },
        { "18", "기본 통제", "고객정보 보호", "현장 기기·사무보안 점검", "반기", "2Q, 4Q", "통합", "" },
        { "19", "기본 통제", "고객정보 보호", "협력사 개인정보 점검", "연 1회", "3Q", "확장", "" },
        { "20", "기본 통제", "고객정보 보호", "유출 사고 대응 도상훈련", "연 1회", "2Q", "신규", "" },
        { "21", "기본 통제", "내부통제", "근로시간 제도 운영 점검", "연 1회", "1Q", "기존", "" },
        { "22", "기본 통제", "내부통제", "AI 활용 통제 점검", "연 1회", "3Q", "신규", "" },
        { "23", "기본 통제", "내부통제", "내부통제 자율점검 검증", "분기", "1~4Q", "기존", "" },
        { "24", "기본 통제", "내부통제", "금융복합기업집단 내부거래 점검", "분기", "1~4Q", "기존", "" },
        { "25", "기본 통제", "내부통제", "금융사고예방 창구점검", "연 1회", "3Q", "기존", "" },
        { "26", "예방·기반", "예방·기반", "고객 영향 평가 기준 마련", "연 1회", "1Q", "신규", "" },
        { "27", "예방·기반", "예방·기반", "내부통제 점검Tool 개발", "연중", "1~4Q", "기존", "" },
        { "28", "예방·기반", "예방·기반", "제보채널 신설", "연 1회", "1Q", "확장", "" },
        { "29", "예방·기반", "예방·기반", "정보수집 체계화", "매월", "1~4Q", "기존", "" },
        { "30", "예방·기반", "예방·기반", "의무 교육", "반기", "1Q, 3Q", "기존", "" },
        { "31", "예방·기반", "예방·기반", "부정·부실 캠페인", "분기", "1~4Q", "기존", "" },
        { "32", "예방·기반", "예방·기반", "'26년 조치사항 이행 점검", "연 1회", "2Q", "기존", "" },
    };

    static void seedPlan(Connection conn) throws SQLException {
        for (String[] s : SEED)
            Db.update(conn, "INSERT INTO MtPlan(Id, No, Area, Category, Name, Cycle, Quarters, Type, OpAudit, NeedsParent, Owner, Note, Active) VALUES (?,?,?,?,?,?,?,?,'',?,'','',1)",
                Txt.newId(), Integer.parseInt(s[0]), s[1], s[2], s[3], s[4], s[5], s[6], "Y".equals(s[7]) ? 1 : 0);
    }

    Db db() { return db; }
}
