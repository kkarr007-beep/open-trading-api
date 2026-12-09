package local.audit.web;

import java.io.IOException;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import local.audit.Kst;
import local.audit.Op;
import local.audit.Txt;
import local.audit.work.Work;
import local.audit.work.WorkItem;
import local.audit.work.WorkService;

/** 업무·일정 화면. */
@Controller
public class WorkController {
    private final WorkService work;
    private final local.audit.work.WorkReports reports;
    private final local.audit.extract.TextReader reader;
    private final local.audit.Paths2 paths;

    private final local.audit.LinkService links;
    private final local.audit.OriginalService originals;
    public WorkController(WorkService work, local.audit.work.WorkReports reports, local.audit.extract.TextReader reader, local.audit.Paths2 paths, local.audit.LinkService links,
                          local.audit.OriginalService originals, local.audit.work.MonthlyService monthly, local.audit.work.WeeklyPlan weeklyPlan) {
        this.monthly = monthly;
        this.weeklyPlan = weeklyPlan;
        this.originals = originals;
        this.links = links;
        this.work = work;
        this.reports = reports;
        this.reader = reader;
        this.paths = paths;
    }

    private final local.audit.work.MonthlyService monthly;
    private final local.audit.work.WeeklyPlan weeklyPlan;

    private void common(Model model) {
        model.addAttribute("cfg", work.config());
        model.addAttribute("W", work);
        model.addAttribute("STATUS", Work.STATUS);
        model.addAttribute("PRI", Work.PRI);
        model.addAttribute("CYCLE", Work.CYCLE);
        model.addAttribute("REPEAT", Work.REPEAT);
        model.addAttribute("EVENT", Work.EVENT);
        model.addAttribute("NOTE", Work.NOTE);
        model.addAttribute("today", Kst.today().toString());
        model.addAttribute("todayText", Kst.today().format(java.time.format.DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", java.util.Locale.KOREAN)));
    }

    @GetMapping("/work")
    public String today(Model model) {
        common(model);
        model.addAttribute("v", work.todayView(7));
        return "work-today";
    }

    @GetMapping("/work/list")
    public String list(@RequestParam Map<String, String> q, Model model) {
        common(model);
        WorkService.Filter f = filter(q);
        model.addAttribute("q", q);
        model.addAttribute("filtered", f.any());
        model.addAttribute("rows", work.list(f));
        return "work-list";
    }

    private static WorkService.Filter filter(Map<String, String> q) {
        return new WorkService.Filter(q.get("text"), q.get("status"), q.get("owner"), q.get("type"), q.get("project"), q.get("scope"), q.get("sort"));
    }

    /** 목록을 CSV로. 지금 거른 조건 그대로 내려받는다. */
    @GetMapping("/work/export")
    public ResponseEntity<byte[]> exportCsv(@RequestParam Map<String, String> q) {
        return Web.csv("업무목록-" + Kst.today() + ".csv", work.exportCsv(work.list(filter(q))));
    }

    /** 전체 데이터를 JSON으로. 예전 HTML 판에서도 그대로 읽힌다. */
    @GetMapping("/work/data/export")
    public ResponseEntity<byte[]> exportJson() {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, Web.disposition(false, "업무데이터-" + Kst.today() + ".json"))
            .contentType(MediaType.APPLICATION_JSON).body(work.exportJson().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @GetMapping("/work/board")
    public String board(@RequestParam(required = false) String owner, Model model) {
        common(model);
        model.addAttribute("owner", Txt.str(owner));
        model.addAttribute("cols", work.board(owner));
        return "work-board";
    }

    @GetMapping("/work/calendar")
    public String calendar(@RequestParam(required = false) String ym, @RequestParam(required = false) String owner, Model model) {
        common(model);
        YearMonth m;
        try { m = Txt.blank(ym) ? YearMonth.from(Kst.today()) : YearMonth.parse(ym); } catch (RuntimeException e) { m = YearMonth.from(Kst.today()); }
        model.addAttribute("ym", m.toString());
        model.addAttribute("ymLabel", m.getYear() + "년 " + m.getMonthValue() + "월");
        model.addAttribute("prev", m.minusMonths(1).toString());
        model.addAttribute("next", m.plusMonths(1).toString());
        model.addAttribute("owner", Txt.str(owner));
        model.addAttribute("weeks", work.calendar(m, owner));
        return "work-calendar";
    }

    @GetMapping("/work/annual")
    public String annual(@RequestParam(required = false) Integer y, @RequestParam(required = false) String owner, Model model) {
        common(model);
        int year = y == null || y < 2000 || y > 2100 ? Kst.today().getYear() : y;
        model.addAttribute("y", year);
        model.addAttribute("owner", Txt.str(owner));
        model.addAttribute("v", work.annual(year, owner));
        return "work-annual";
    }

    /**
     * 수집함: 정리 전 생각(inbox)과 나중에 할 일(plan)을 한 화면에. 업무 목록·부하 계산에는 들어가지 않는다.
     * 예전 '계획 대기함' 주소(/work/plans)도 이 화면을 연다.
     */
    @GetMapping({ "/work/inbox", "/work/plans" })
    public String inbox(Model model) {
        common(model);
        List<WorkItem> ideas = new java.util.ArrayList<>(work.ofKind("inbox"));
        ideas.sort(java.util.Comparator.comparing((WorkItem x) -> Txt.str(x.created)).reversed());
        List<WorkItem> plans = new java.util.ArrayList<>(work.ofKind("plan"));
        String t = Kst.today().toString();
        plans.sort(java.util.Comparator.comparing((WorkItem x) -> Txt.blank(x.tick) ? "9" : x.tick).thenComparing(x -> Txt.str(x.created), java.util.Comparator.reverseOrder()));
        model.addAttribute("inbox", ideas);
        model.addAttribute("plans", plans);
        model.addAttribute("duePlans", plans.stream().filter(x -> !Txt.blank(x.tick) && x.tick.compareTo(t) <= 0).toList());
        model.addAttribute("waitPlans", plans.stream().filter(x -> Txt.blank(x.tick) || x.tick.compareTo(t) > 0).toList());
        model.addAttribute("staleBefore", Kst.today().minusDays(7).toString());   // 7일 넘게 정리 안 된 생각 표시
        return "work-inbox";
    }

    // ───── 주간 계획: 한 주 업무 등록 · 요일별 보기 · 이어받기 · 실적 정리 ─────

    @GetMapping("/work/weekly")
    public String weeklyPage(@RequestParam(required = false) String w, Model model) {
        common(model);
        java.time.LocalDate mon = local.audit.work.WeeklyPlan.monday(w);
        model.addAttribute("w", mon.toString());
        model.addAttribute("wLabel", local.audit.work.WeeklyPlan.label(mon));
        model.addAttribute("prevW", mon.minusWeeks(1).toString());
        model.addAttribute("nextW", mon.plusWeeks(1).toString());
        model.addAttribute("ym", java.time.YearMonth.from(mon).toString());
        model.addAttribute("sun", mon.plusDays(6).toString());
        model.addAttribute("isThis", mon.equals(Work.weekStart(Kst.today())));
        model.addAttribute("v", weeklyPlan.view(mon));
        return "work-weekly-plan";
    }

    @PostMapping("/work/weekly/save")
    public Object weeklySave(@RequestParam Map<String, String> p, HttpServletRequest req) {
        java.time.LocalDate mon = local.audit.work.WeeklyPlan.monday(p.get("w"));
        String week = mon.toString(), fri = mon.plusDays(4).toString();
        Op op = work.change("주간 업무 등록", () -> {
            int made = 0, upd = 0;
            for (int i = 0; i < 100; i++) {
                if (!p.containsKey("item" + i)) continue;
                if (Txt.blank(p.get("item" + i))) continue;
                java.time.LocalDate s = Work.date(Txt.str(p.get("start" + i))), d = Work.date(Txt.str(p.get("due" + i)));
                String res = work.upsertWeekly(week, p.get("cat" + i), p.get("item" + i), p.get("detail" + i),
                    s == null ? "" : s.toString(), d == null ? fri : d.toString(), Txt.str(p.get("owner" + i)));
                if (res == null) continue;
                if (res.startsWith("new:")) made++; else upd++;
            }
            if (made + upd == 0) return Op.bad("등록할 업무를 한 줄 이상 적어 주세요.");
            return Op.ok("주간 업무 " + (made + upd) + "건을 등록했습니다(새 업무 " + made + "건, 이어 받은 업무 " + upd + "건). 달력·오늘 할 일·월간 계획에도 함께 나옵니다.", week);
        });
        return Web.reply(req, op, op.ok ? "/work/weekly?w=" + week : null);
    }

    @PostMapping("/work/weekly/carry")
    public Object weeklyCarry(@RequestParam Map<String, String> p, HttpServletRequest req) {
        java.time.LocalDate mon = local.audit.work.WeeklyPlan.monday(p.get("w"));
        java.time.LocalDate d = Work.date(Txt.str(p.get("due")));
        String due = (d == null || d.isBefore(mon) || d.isAfter(mon.plusDays(6)) ? mon.plusDays(4) : d).toString();
        List<String> ids = new java.util.ArrayList<>();
        for (var e : p.entrySet()) if (e.getKey().startsWith("c_") && "1".equals(e.getValue())) ids.add(e.getKey().substring(2));
        Op op = work.change("주간 이어받기", () -> {
            if (ids.isEmpty()) return Op.bad("이어받을 업무를 고르세요.");
            int n = work.carryToWeek(ids, mon.toString(), due);
            return Op.ok(n + "건을 이 주(기한 " + Work.md(due) + ")로 이어받았습니다.", mon.toString());
        });
        return Web.reply(req, op, op.ok ? "/work/weekly?w=" + mon : null);
    }

    @PostMapping("/work/weekly/result")
    public Object weeklyResultSave(@RequestParam Map<String, String> p, HttpServletRequest req) {
        java.time.LocalDate mon = local.audit.work.WeeklyPlan.monday(p.get("w"));
        Op op = work.change("주간 실적 정리", () -> {
            int n = 0;
            for (var e : p.entrySet()) {
                if (!e.getKey().startsWith("s_")) continue;
                String id = e.getKey().substring(2);
                if (work.weeklyResult(id, e.getValue(), p.get("n_" + id), mon.toString())) n++;
            }
            return n == 0 ? Op.ok("바뀐 것이 없습니다.", mon.toString()) : Op.ok("주간 실적 " + n + "건을 반영했습니다. 업무 진행 기록에 남았습니다.", mon.toString());
        });
        return Web.reply(req, op, op.ok ? "/work/weekly?w=" + mon : null);
    }

    // ───── 월간 계획: 월간 업무보고 올리기·미리보기·등록, 한 달 주차별 계획 ─────

    @GetMapping("/work/monthly")
    public String monthly(@RequestParam(required = false) String m, @RequestParam(required = false) String token, Model model) {
        common(model);
        java.time.YearMonth ym;
        try { ym = java.time.YearMonth.parse(Txt.str(m)); } catch (Exception e) { ym = java.time.YearMonth.from(Kst.today()); }
        local.audit.work.MonthlyService.Preview pv = token == null ? null : monthly.preview(token);
        if (pv != null && m == null) ym = java.time.YearMonth.of(pv.year(), pv.month());
        model.addAttribute("pv", pv);
        model.addAttribute("ym", ym.toString());
        model.addAttribute("ymLabel", ym.getYear() + "년 " + ym.getMonthValue() + "월");
        model.addAttribute("prevYm", ym.minusMonths(1).toString());
        model.addAttribute("nextYm", ym.plusMonths(1).toString());
        Map<String, Object> rec = monthly.record(ym), prevRec = monthly.record(ym.minusMonths(1));
        model.addAttribute("rec", rec);
        model.addAttribute("statusRec", rec);
        // 구분 순서: 보고서 일정·현황의 구분 → 이 달 월간 업무의 구분 → 일정
        java.util.LinkedHashSet<String> cats = new java.util.LinkedHashSet<>();
        for (Object o : (List<?>) rec.get("plan")) cats.add(((local.audit.work.MonthlyReport.Row) o).cat());
        for (Object o : (List<?>) rec.get("status")) cats.add(((local.audit.work.MonthlyReport.Row) o).cat());
        for (WorkItem x : work.inMonth(ym)) if (WorkService.fromMonthly(x) || WorkService.fromWeekly(x)) { String c = WorkService.catOf(x); if (!c.isEmpty()) cats.add(c); }
        cats.remove("");
        List<String> order = new java.util.ArrayList<>(cats);
        order.add("기타");
        order.add("일정");
        var weeks = local.audit.work.MonthlyService.weeks(ym, Kst.today());
        model.addAttribute("weeks", weeks);
        model.addAttribute("grid", monthly.grid(ym, weeks, order));
        model.addAttribute("statusRows", rec.get("status"));
        model.addAttribute("planRows", rec.get("plan"));
        return "work-monthly";
    }

    @PostMapping("/work/monthly/read")
    public Object monthlyRead(@RequestParam(required = false) MultipartFile upload, HttpServletRequest req) throws IOException {
        if (upload == null || upload.isEmpty()) return Web.reply(req, Op.bad("월간 업무보고 파일을 고르세요."), null);
        if (upload.getSize() > 100L * 1024 * 1024) return Web.reply(req, Op.bad("파일이 너무 큽니다."), null);
        Op op;
        try (java.io.InputStream in = upload.getInputStream()) { op = monthly.read(upload.getOriginalFilename(), in); }
        return Web.reply(req, op, op.ok ? "/work/monthly?token=" + op.id + "#preview" : null);
    }

    @PostMapping("/work/monthly/save")
    public Object monthlySave(@RequestParam Map<String, String> p, HttpServletRequest req) {
        Op op = work.change("월간 업무보고 등록", () -> monthly.save(Txt.str(p.get("token")), p));
        return Web.reply(req, op, op.ok ? "/work/monthly?m=" + op.id : null);
    }

    /** 월간 계획: 보고서 없이 직접 적거나 붙여 넣은 줄을 그 달 업무로. 비운 날짜는 그 달 1일~말일. */
    @PostMapping("/work/monthly/manual")
    public Object monthlyManual(@RequestParam Map<String, String> p, HttpServletRequest req) {
        java.time.YearMonth ym0;
        try { ym0 = java.time.YearMonth.parse(Txt.str(p.get("month"))); } catch (Exception e) { ym0 = java.time.YearMonth.from(Kst.today()); }
        final java.time.YearMonth ym = ym0;
        String month = ym.toString(), first = ym.atDay(1).toString(), last = ym.atEndOfMonth().toString();
        Op op = work.change("월간 업무 등록", () -> {
            int made = 0, upd = 0;
            for (int i = 0; i < 100; i++) {
                if (Txt.blank(p.get("item" + i))) continue;
                java.time.LocalDate s = Work.date(Txt.str(p.get("start" + i))), d = Work.date(Txt.str(p.get("due" + i)));
                String res = work.upsertMonthly(month, Txt.str(p.get("cat" + i)), p.get("item" + i), Txt.str(p.get("detail" + i)),
                    s == null ? (d == null ? first : "") : s.toString(), d == null ? last : d.toString());
                if (res == null) continue;
                if (res.startsWith("new:")) made++; else upd++;
            }
            if (made + upd == 0) return Op.bad("등록할 업무를 한 줄 이상 적어 주세요.");
            return Op.ok(ym.getMonthValue() + "월 업무 " + (made + upd) + "건을 등록했습니다(새 업무 " + made + "건, 이어 받은 업무 " + upd + "건). 달력·주간 계획에도 함께 나옵니다.", month);
        });
        return Web.reply(req, op, op.ok ? "/work/monthly?m=" + month : null);
    }

    /** 연간 정기 현황에서 바로 정기 업무를 만든다. 고른 달마다 이행 칸이 생긴다. */
    @PostMapping("/work/annual/new")
    public Object annualNew(@RequestParam Map<String, String> p, HttpServletRequest req) {
        Op op = work.change("정기 업무 추가", () -> {
            Op c = work.create("work", p);
            if (!c.ok) return c;
            Map<String, String> u = new java.util.HashMap<>();
            u.put("cycle", "months");
            u.put("monthsSent", "1");
            boolean any = false;
            for (int m = 1; m <= 12; m++) if ("1".equals(p.get("m" + m))) { u.put("m" + m, "1"); any = true; }
            if (!any) for (int m = 1; m <= 12; m++) u.put("m" + m, "1");
            Op up = work.update(c.id, u);
            return up.ok ? Op.ok("정기 업무 「" + Txt.str(p.get("title")).strip() + "」를 더했습니다.", c.id) : up;
        });
        return Web.reply(req, op, null);
    }

    @GetMapping("/work/team")
    public String team(Model model) {
        common(model);
        model.addAttribute("rows", work.team());
        return "work-team";
    }

    @GetMapping("/work/directives")
    public String directives(Model model) {
        common(model);
        List<WorkItem> all = work.ofKind("dir");
        model.addAttribute("open", all.stream().filter(x -> !x.isDone()).toList());
        model.addAttribute("done", all.stream().filter(WorkItem::isDone).toList());
        return "work-directives";
    }

    @GetMapping("/work/notes")
    public String notes(@RequestParam(required = false) String cat, @RequestParam(required = false) String q,
                        @RequestParam(required = false) Integer page, Model model) {
        common(model);
        String c = Txt.str(cat);
        model.addAttribute("cat", c);
        model.addAttribute("q", Txt.str(q));
        model.addAttribute("groups", work.noteGroups(q, 5));
        if (!c.isEmpty()) model.addAttribute("v", work.notePage(c, q, page == null ? 1 : page, 30));
        model.addAttribute("inbox", work.ofKind("inbox"));
        model.addAttribute("plans", work.ofKind("plan"));
        return "work-notes";
    }

    /** 올린 문서를 읽어 글자와 모양(표·그림·서식)을 돌려준다. */
    private String[] readDocument(MultipartFile upload) throws IOException {
        String name = Txt.str(upload.getOriginalFilename());
        java.nio.file.Path tmp = java.nio.file.Files.createTempFile(paths.tmp, "doc", Txt.ext(name).isEmpty() ? ".txt" : Txt.ext(name));
        try {
            upload.transferTo(tmp);
            local.audit.extract.TextReader.Result res = reader.read(tmp, name);
            if (!res.ok() || Txt.blank(res.text())) return new String[] { null, null, "파일에서 글을 읽지 못했습니다. " + Txt.str(res.note()) };
            String html = res.html() != null ? res.html() : local.audit.extract.Rich.fromText(res.text());
            String orig = local.audit.OriginalService.supports(name) ? originals.stash(tmp, name) : "";
            return new String[] { res.text(), html, Txt.stem(name), orig };
        } finally {
            java.nio.file.Files.deleteIfExists(tmp);
        }
    }

    @PostMapping("/work/notes/import")
    public Object noteImport(@RequestParam(required = false) MultipartFile upload, @RequestParam(required = false) String title,
                             @RequestParam(required = false) String ntype, HttpServletRequest req) throws IOException {
        if (upload == null || upload.isEmpty()) return Web.reply(req, Op.bad("가져올 문서를 고르세요."), null);
        if (upload.getSize() > 150L * 1024 * 1024) return Web.reply(req, Op.bad("파일이 너무 큽니다."), null);
        String[] d = readDocument(upload);
        if (d[0] == null) return Web.reply(req, Op.bad(d[2]), null);
        String t = Txt.blank(title) ? d[2] : title;
        Op op = work.change("문서로 노트 만들기", () -> work.noteFromDocument(t, ntype, d[0], d[1]));
        if (op.ok && !d[3].isEmpty()) originals.adopt(d[3], "work-" + op.id);
        return Web.reply(req, op, op.ok ? "/work/item/" + op.id : null);
    }

    @PostMapping("/work/item/{id}/import")
    public Object itemImport(@PathVariable String id, @RequestParam(required = false) MultipartFile upload,
                             @RequestParam(required = false) String mode, HttpServletRequest req) throws IOException {
        if (upload == null || upload.isEmpty()) return Web.reply(req, Op.bad("가져올 문서를 고르세요."), null);
        String[] d = readDocument(upload);
        if (d[0] == null) return Web.reply(req, Op.bad(d[2]), null);
        Op op = work.change("문서 가져오기", () -> work.importIntoItem(id, d[0], d[1], "replace".equals(mode)));
        if (op.ok && !d[3].isEmpty()) originals.adopt(d[3], "work-" + id);
        return Web.reply(req, op, op.ok ? "/work/item/" + id : null);
    }

    @GetMapping("/work/item/{id}")
    public String item(@PathVariable String id, Model model) {
        common(model);
        WorkItem x = work.get(id);
        model.addAttribute("x", x);
        if (x != null) {
            model.addAttribute("stages", work.config().type(x.typeId).stages);
            model.addAttribute("kids", work.kids(x.id));
            model.addAttribute("linkedCases", links.casesFor("work", x.id));
            model.addAttribute("caseChoices", links.caseChoices());
            model.addAttribute("parents", work.all().stream().filter(z -> z.isWork() && !z.id.equals(x.id) && WorkService.isOpen(z)).toList());
            List<Object[]> logs = new java.util.ArrayList<>();
            for (Map<String, Object> c : x.comments) logs.add(new Object[] { Txt.str(c.get("at")), "의견 · " + Txt.str(c.get("t")) });
            for (WorkItem.Entry e : x.log) logs.add(new Object[] { e.d, e.t });
            logs.sort((a, b) -> Txt.str(b[0]).compareTo(Txt.str(a[0])));
            model.addAttribute("logs", logs);
            WorkItem src = Txt.blank(x.srcId) ? null : work.get(x.srcId);
            model.addAttribute("src", src);
        }
        return "work-item";
    }

    @GetMapping("/work/timeline")
    public String timeline(@RequestParam(required = false) String start, @RequestParam(required = false) String scale,
                           @RequestParam(required = false) String owner, Model model) {
        common(model);
        model.addAttribute("owner", Txt.str(owner));
        model.addAttribute("v", reports.timeline(start, scale, owner));
        return "work-timeline";
    }

    @GetMapping("/work/insight")
    public String insight(Model model) {
        common(model);
        model.addAttribute("v", reports.insight());
        model.addAttribute("R", reports);
        return "work-insight";
    }

    @GetMapping("/work/report/weekly")
    public String weekly(Model model) {
        common(model);
        model.addAttribute("v", reports.weekly());
        return "work-weekly";
    }

    /** 다음 달 업무계획 초안을 글 파일로. */
    @GetMapping("/work/report/month/export")
    public ResponseEntity<byte[]> monthPlan() {
        java.time.YearMonth ym = java.time.YearMonth.from(Kst.today()).plusMonths(1);
        return Web.plain("월간업무계획-" + ym.toString().replace("-", "") + ".txt", reports.monthPlan(), true);
    }

    @GetMapping("/work/meetings")
    public String meetings(@RequestParam(required = false) String tab, @RequestParam(required = false) String id, Model model) {
        common(model);
        String t = "issue".equals(tab) || "new".equals(tab) ? tab : "meet";
        model.addAttribute("tab", t);
        List<WorkItem> ms = reports.meetings();
        model.addAttribute("meetings", ms);
        WorkItem cur = id == null ? (ms.isEmpty() ? null : ms.get(0)) : work.get(id);
        model.addAttribute("cur", cur);
        if (cur != null) {
            model.addAttribute("decisions", local.audit.work.WorkReports.decisions(cur.content));
            model.addAttribute("actions", local.audit.work.WorkReports.actions(cur.content));
            model.addAttribute("made", reports.fromMeeting(cur.id));
        }
        model.addAttribute("issues", reports.issues());
        model.addAttribute("R", reports);
        return "work-meetings";
    }

    @PostMapping("/work/meetings/new")
    public Object addMeeting(@RequestParam Map<String, String> p, @RequestParam(required = false) MultipartFile upload, HttpServletRequest req) throws IOException {
        String text = p.get("text");
        String orig = "";
        if (upload != null && !upload.isEmpty()) {
            String name = Txt.str(upload.getOriginalFilename());
            java.nio.file.Path tmp = java.nio.file.Files.createTempFile(paths.tmp, "meet", Txt.ext(name).isEmpty() ? ".txt" : Txt.ext(name));
            try {
                upload.transferTo(tmp);
                local.audit.extract.TextReader.Result res = reader.read(tmp, name);
                if (!res.ok() || Txt.blank(res.text())) return Web.reply(req, Op.bad("파일에서 글을 읽지 못했습니다. " + Txt.str(res.note())), null);
                text = (Txt.blank(text) ? "" : text + "\n\n") + res.text();
                if (Txt.blank(p.get("title"))) p.put("title", Txt.stem(name));
                if (local.audit.OriginalService.supports(name)) orig = originals.stash(tmp, name);
            } finally {
                java.nio.file.Files.deleteIfExists(tmp);
            }
        }
        String body = text;
        Op op = work.change("회의록 넣기", () -> reports.addMeeting(p, body));
        if (op.ok && !orig.isEmpty()) originals.adopt(orig, "work-" + op.id);
        return Web.reply(req, op, op.ok ? "/work/meetings?id=" + op.id : null);
    }

    @PostMapping("/work/meetings/{id}/actions")
    public Object meetingActions(@PathVariable String id, @RequestParam(required = false) List<String> line,
                                 @RequestParam(required = false) String ownerId, HttpServletRequest req) {
        return Web.reply(req, work.change("회의 조치 업무로", () -> reports.actionsToWork(id, line, ownerId)), null);
    }

    @PostMapping("/work/issues/new")
    public Object addIssue(@RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, work.change("쟁점 등록", () -> reports.addIssue(p)), null);
    }

    @PostMapping("/work/issues/scan")
    public Object scanIssues(HttpServletRequest req) {
        return Web.reply(req, work.change("쟁점 다시 훑기", reports::scanIssues), null);
    }

    @PostMapping("/work/issues/{id}/state")
    public Object issueState(@PathVariable String id, @RequestParam(required = false) String state, HttpServletRequest req) {
        return Web.reply(req, work.change("쟁점 상태", () -> reports.issueStatus(id, Txt.str(state))), null);
    }

    @GetMapping("/work/settings")
    public String settings(Model model) {
        common(model);
        model.addAttribute("count", work.all().size());
        return "work-settings";
    }

    // ───────────── 저장 ─────────────

    @PostMapping("/work/quick")
    public Object quick(@RequestParam(required = false) String text, @RequestParam(required = false) String owner, HttpServletRequest req) {
        String me = "mine".equals(owner) ? work.config().me : owner;
        return Web.reply(req, work.change("빠른 추가", () -> work.quickAdd(text, me)), null);
    }

    @PostMapping("/work/new/{kind}")
    public Object create(@PathVariable String kind, @RequestParam Map<String, String> p, HttpServletRequest req) {
        Op op = work.change(local.audit.work.Work.kindName(kind) + " 추가", () -> work.create(kind, p));
        boolean open = "1".equals(p.get("open"));
        return Web.reply(req, op, op.ok && open ? "/work/item/" + op.id : null);
    }

    @PostMapping("/work/item/{id}")
    public Object update(@PathVariable String id, @RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, work.change("내용 저장", () -> work.update(id, p)), null);
    }

    @PostMapping("/work/item/{id}/{what}")
    public Object action(@PathVariable String id, @PathVariable String what, @RequestParam Map<String, String> p, HttpServletRequest req) {
        Op op = work.change(ACTION_NAMES.getOrDefault(what, "작업"), () -> switch (what) {
            case "status" -> work.status(id, Txt.str(p.get("status")));
            case "stage" -> work.stage(id, Txt.intOrNull(p.get("stage")) == null ? -1 : Txt.intOrNull(p.get("stage")));
            case "todo" -> work.todo(id, Txt.str(p.get("op")), Txt.intOrNull(p.get("i")), p.get("text"));
            case "log" -> work.log(id, p.get("text"));
            case "check" -> work.check(id, Txt.intOrNull(p.get("y")) == null ? Kst.today().getYear() : Txt.intOrNull(p.get("y")),
                Txt.intOrNull(p.get("m")) == null ? 0 : Txt.intOrNull(p.get("m")));
            case "delete" -> work.delete(id);
            case "towork" -> work.toWork(id);
            case "toplan" -> work.toPlan(id, p.get("when"), p.get("tick"));
            default -> Op.fail(404, "없는 작업입니다.");
        });
        String go = null;
        if (op.ok && "delete".equals(what)) { go = Txt.blank(p.get("back")) ? "/work/list" : p.get("back"); originals.delete("work-" + id); }
        if (op.ok && "towork".equals(what)) go = "/work/item/" + op.id;
        return Web.reply(req, op, go);
    }

    private static final Map<String, String> ACTION_NAMES = Map.of("status", "상태 변경", "stage", "단계 변경", "todo", "체크리스트",
        "log", "진행 기록", "check", "정기 이행 표시", "delete", "지우기", "towork", "업무로 옮기기", "toplan", "나중에 할 일로");

    /** 되돌리기 (Ctrl+Z). */
    @PostMapping("/work/undo")
    public Object undo(HttpServletRequest req) {
        return Web.reply(req, work.undo(), null);
    }

    @PostMapping("/work/settings/basics")
    public Object basics(@RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, work.change("기본 설정", () -> work.saveBasics(p)), null);
    }

    @PostMapping("/work/settings/{what}")
    public Object entry(@PathVariable String what, @RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, work.change("설정", () -> work.saveEntry(what, p)), null);
    }

    @PostMapping("/work/import")
    public Object importJson(@RequestParam(required = false) MultipartFile upload, @RequestParam(required = false) String mode, HttpServletRequest req) throws IOException {
        if (upload == null || upload.isEmpty()) return Web.reply(req, Op.bad("예전 프로그램에서 내보낸 JSON 파일을 고르세요."), null);
        if (upload.getSize() > 100L * 1024 * 1024) return Web.reply(req, Op.bad("파일이 너무 큽니다."), null);
        byte[] bytes = upload.getBytes();
        return Web.reply(req, work.change("옮겨 오기", () -> work.importJson(bytes, "merge".equals(mode))), null);
    }
}
