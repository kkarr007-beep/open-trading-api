package local.audit.work;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import local.audit.Kst;
import local.audit.Txt;

/**
 * 주간 계획: 한 주(월~일)의 업무를 등록하고 요일별로 본다.
 * 등록한 줄은 보통 업무(태그 '주간계획')가 되어 달력(기한 날짜)·오늘 할 일·진행 상태판·월간 계획 주차 칸·주간 회의 자료에 함께 나온다.
 */
@Service
public class WeeklyPlan {
    private final WorkService work;

    public WeeklyPlan(WorkService work) { this.work = work; }

    /** 주를 나타내는 월요일. 글자가 날짜가 아니면 이번 주. */
    public static LocalDate monday(String w) {
        LocalDate d = Work.date(Txt.str(w).strip());
        return Work.weekStart(d == null ? Kst.today() : d);
    }

    /** '12월 2주 (12/7~12/13)'. 몇째 주는 월간 계획 화면과 같은 방식(그 달 1일이 든 주가 1주, 월요일 시작). */
    public static String label(LocalDate mon) {
        YearMonth ym = YearMonth.from(mon);
        int no = 1;
        for (MonthlyService.Week w : MonthlyService.weeks(ym, mon)) if (w.now()) no = w.no();
        LocalDate sun = mon.plusDays(6);
        return ym.getYear() + "년 " + ym.getMonthValue() + "월 " + no + "주 (" + mon.getMonthValue() + "/" + mon.getDayOfMonth() + "~"
            + sun.getMonthValue() + "/" + sun.getDayOfMonth() + ")";
    }

    public record Day(LocalDate date, String name, boolean today, boolean off, String holiday) {
        public String ymd() { return date.toString(); }
        public String head() { return name + " " + date.getMonthValue() + "/" + date.getDayOfMonth(); }
    }

    /** 구분 한 줄: 요일 칸 7개 + '주중 계속'(기한이 이 주 밖인 기간 업무). */
    public record Row(String cat, List<List<WorkItem>> days, List<WorkItem> ongoing, int total, int done) { }

    static final String[] NAMES = { "월", "화", "수", "목", "금", "토", "일" };

    public Map<String, Object> view(LocalDate mon) {
        String a = mon.toString(), b = mon.plusDays(6).toString(), T = Kst.today().toString();
        List<Day> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = mon.plusDays(i);
            days.add(new Day(d, NAMES[i], d.toString().equals(T), Work.isOff(d), Work.holiday(d.toString())));
        }
        List<WorkItem> items = new ArrayList<>(work.inRange(a, b));
        items.sort(Comparator.comparing((WorkItem x) -> "event".equals(x.kind) ? Txt.str(x.date) + Txt.str(x.t1) : x.hasDue() ? x.due : "9999")
            .thenComparing(x -> x.title));
        // 구분 순서: 주간계획 업무의 구분 → 다른 업무의 구분 → 기타 → 일정
        LinkedHashSet<String> order = new LinkedHashSet<>();
        for (WorkItem x : items) if (WorkService.fromWeekly(x) && !WorkService.catOf(x).isEmpty()) order.add(WorkService.catOf(x));
        for (WorkItem x : items) if (!"event".equals(x.kind) && !WorkService.catOf(x).isEmpty()) order.add(WorkService.catOf(x));
        order.add("기타");
        order.add("일정");
        Map<String, Row> rows = new LinkedHashMap<>();
        for (String c : order) rows.put(c, new Row(c, empty(), new ArrayList<>(), 0, 0));
        int total = 0, done = 0, late = 0, events = 0;
        for (WorkItem x : items) {
            String c = "event".equals(x.kind) ? "일정" : WorkService.catOf(x).isEmpty() ? "기타" : WorkService.catOf(x);
            Row r = rows.get(c);
            String when = "event".equals(x.kind) ? x.date : x.due;
            int idx = Txt.blank(when) || when.compareTo(a) < 0 || when.compareTo(b) > 0 ? -1 : (int) Work.diff(a, when);
            if (idx >= 0 && idx < 7) r.days().get(idx).add(x); else r.ongoing().add(x);
            if ("event".equals(x.kind)) { events++; continue; }
            boolean d0 = x.isDone();
            rows.put(c, new Row(c, r.days(), r.ongoing(), r.total() + 1, r.done() + (d0 ? 1 : 0)));
            total++;
            if (d0) done++;
            else if (WorkService.lateDays(x) > 0) late++;
        }
        List<Row> grid = new ArrayList<>();
        for (Row r : rows.values()) {
            boolean any = !r.ongoing().isEmpty() || r.days().stream().anyMatch(l -> !l.isEmpty());
            if (any) grid.add(r);
        }
        // 실적 정리 대상: 이 주의 업무·지시(일정 제외)
        List<WorkItem> results = items.stream().filter(x -> !"event".equals(x.kind)).toList();
        // 이어받을 일: 이 주 월요일 전에 기한이 지났는데 끝나지 않은 업무·지시
        List<WorkItem> carry = work.all().stream()
            .filter(x -> (WorkService.isOpen(x) || ("dir".equals(x.kind) && !x.isDone())) && x.hasDue() && x.due.compareTo(a) < 0)
            .sorted(Comparator.comparing((WorkItem x) -> x.due).reversed()).toList();
        // 구분 고르기 목록
        LinkedHashSet<String> cats = new LinkedHashSet<>();
        for (WorkItem x : work.all()) if (x.isWork() && (WorkService.fromWeekly(x) || WorkService.fromMonthly(x))) { String c = WorkService.catOf(x); if (!c.isEmpty()) cats.add(c); }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("days", days);
        v.put("grid", grid);
        v.put("results", results);
        v.put("carry", carry);
        v.put("cats", new ArrayList<>(cats));
        v.put("total", total);
        v.put("done", done);
        v.put("late", late);
        v.put("events", events);
        v.put("friday", mon.plusDays(4).toString());
        return v;
    }

    static List<List<WorkItem>> empty() { List<List<WorkItem>> l = new ArrayList<>(); for (int i = 0; i < 7; i++) l.add(new ArrayList<>()); return l; }
}
