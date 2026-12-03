package local.audit.web;

import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import local.audit.meet.MeetFiles;
import local.audit.meet.MeetService;

/** 파트 회의 자료: 주간 입력, 주간회의, 이행률, 업무계획, 월간 진척, 월간회의, 1:1 면담, 설정·엑셀. */
@Controller
public class MeetController {
    private final MeetService meet;
    private final MeetFiles files;

    public MeetController(MeetService meet, MeetFiles files) { this.meet = meet; this.files = files; }

    void base(Model model) {
        model.addAttribute("members", meet.members());
        model.addAttribute("memberNames", meet.memberNames());
        model.addAttribute("noMembers", meet.members().isEmpty());
    }

    @GetMapping("/meet")
    public String home(Model model) {
        base(model);
        model.addAttribute("h", meet.home());
        return "meet";
    }

    // ───────── 주간 ─────────

    @GetMapping("/meet/week")
    public String week(@RequestParam(required = false) String w, Model model) {
        base(model);
        LocalDate wk = MeetService.week(w);
        weekNav(model, wk);
        model.addAttribute("rows", meet.weekView(wk));
        return "meet-week";
    }

    void weekNav(Model model, LocalDate wk) {
        model.addAttribute("w", wk.toString());
        model.addAttribute("wLabel", MeetService.weekLabel(wk));
        model.addAttribute("prevW", wk.minusWeeks(1).toString());
        model.addAttribute("nextW", wk.plusWeeks(1).toString());
        model.addAttribute("thisW", MeetService.monday(Kst.today()).toString());
        model.addAttribute("deadline", meet.deadline(wk));
        model.addAttribute("deadlinePassed", meet.deadlinePassed(wk));
        model.addAttribute("meetDate", meet.meetingDate(wk).toString());
        model.addAttribute("meetDay", MeetService.DAYS[meet.meetDay()]);
    }

    @PostMapping("/meet/week/{w}/{member}")
    public Object saveWeek(@PathVariable String w, @PathVariable String member, @RequestParam Map<String, String> p, HttpServletRequest req) {
        LocalDate wk = MeetService.week(w);
        return Web.reply(req, meet.saveEntry(wk, member, p), "/meet/week?w=" + wk + "#m-" + member);
    }

    @PostMapping("/meet/comment/{w}/{member}")
    public Object comment(@PathVariable String w, @PathVariable String member, @RequestParam(required = false) String comment, HttpServletRequest req) {
        return Web.reply(req, meet.saveComment(MeetService.week(w), member, comment), null);
    }

    @GetMapping("/meet/weekly-meeting")
    public String weeklyMeeting(@RequestParam(required = false) String w, Model model) {
        base(model);
        LocalDate wk = MeetService.week(w);
        weekNav(model, wk);
        LocalDate md = meet.meetingDate(wk);
        model.addAttribute("rates", meet.memberRates(wk.minusWeeks(1)));
        model.addAttribute("partRate", MeetService.pct(meetPart(wk.minusWeeks(1))));
        model.addAttribute("blockers", meet.blockers(wk));
        model.addAttribute("carried", meet.carried(md));
        model.addAttribute("todayDecisions", meet.decisionsOn(md));
        model.addAttribute("DSTATUS", MeetService.DSTATUS);
        return "meet-weekly-meeting";
    }

    int[] meetPart(LocalDate w) {
        int d = 0, t = 0;
        for (Map<String, Object> m : meet.members()) { int[] r = MeetService.rate(meet.entry(w, Txt.str(m.get("Id")))); if (r != null) { d += r[0]; t += r[1]; } }
        return new int[] { d, t };
    }

    @GetMapping("/meet/decisions")
    public String decisions(@RequestParam(required = false) String status, Model model) {
        base(model);
        model.addAttribute("list", meet.decisions(status));
        model.addAttribute("status", Txt.str(status));
        model.addAttribute("DSTATUS", MeetService.DSTATUS);
        return "meet-decisions";
    }

    @PostMapping("/meet/decision")
    public Object addDecision(@RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.addDecision(p), null);
    }

    @PostMapping("/meet/decision/{id}")
    public Object updateDecision(@PathVariable String id, @RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.updateDecision(id, p), null);
    }

    @PostMapping("/meet/decision/{id}/delete")
    public Object deleteDecision(@PathVariable String id, HttpServletRequest req) {
        return Web.reply(req, meet.deleteDecision(id), null);
    }

    @GetMapping("/meet/rate")
    public String rate(@RequestParam(required = false) String to, @RequestParam(required = false) Integer n, Model model) {
        base(model);
        LocalDate last = to == null ? MeetService.monday(Kst.today()).minusWeeks(1) : MeetService.week(to);
        int count = n == null ? 12 : Math.max(4, Math.min(52, n));
        model.addAttribute("t", meet.rateTable(last, count));
        model.addAttribute("n", count);
        model.addAttribute("to", last.toString());
        model.addAttribute("prevTo", last.minusWeeks(count).toString());
        model.addAttribute("nextTo", last.plusWeeks(count).toString());
        return "meet-rate";
    }

    // ───────── 업무계획 ─────────

    @GetMapping("/meet/plan")
    public String plan(@RequestParam(required = false) String area, @RequestParam(required = false) String quarter,
                       @RequestParam(required = false) String owner, @RequestParam(required = false) String q, Model model) {
        base(model);
        model.addAttribute("list", meet.plan(area, quarter, owner, q));
        model.addAttribute("areas", meet.areas());
        model.addAttribute("area", Txt.str(area));
        model.addAttribute("quarter", Txt.str(quarter));
        model.addAttribute("owner", Txt.str(owner));
        model.addAttribute("q", Txt.str(q));
        model.addAttribute("hist", meet.planHistory(null, null).stream().limit(20).toList());
        model.addAttribute("CYCLES", MeetService.CYCLES);
        model.addAttribute("TYPES", MeetService.TYPES);
        return "meet-plan";
    }

    @GetMapping("/meet/plan/{id}")
    public String planItem(@PathVariable String id, Model model) {
        Map<String, Object> x = meet.planItem(id);
        if (x == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        base(model);
        model.addAttribute("x", x);
        model.addAttribute("hist", meet.planHistory(id, null));
        model.addAttribute("areas", meet.areas());
        model.addAttribute("CYCLES", MeetService.CYCLES);
        model.addAttribute("TYPES", MeetService.TYPES);
        return "meet-plan-item";
    }

    @PostMapping("/meet/plan/new")
    public Object planNew(@RequestParam Map<String, String> p, HttpServletRequest req) {
        Op op = meet.savePlan(null, p);
        return Web.reply(req, op, op.ok ? "/meet/plan/" + op.id : null);
    }

    @PostMapping("/meet/plan/{id}")
    public Object planSave(@PathVariable String id, @RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.savePlan(id, p), "/meet/plan/" + id);
    }

    @PostMapping("/meet/plan/{id}/delete")
    public Object planDelete(@PathVariable String id, @RequestParam(required = false) String reason, HttpServletRequest req) {
        return Web.reply(req, meet.deletePlan(id, reason), "/meet/plan");
    }

    // ───────── 월간 ─────────

    void monthNav(Model model, YearMonth ym) {
        model.addAttribute("ym", ym.toString());
        model.addAttribute("ymLabel", ym.getYear() + "년 " + ym.getMonthValue() + "월");
        model.addAttribute("mon", ym.getMonthValue());
        model.addAttribute("prevYm", ym.minusMonths(1).toString());
        model.addAttribute("nextYm", ym.plusMonths(1).toString());
        model.addAttribute("nextMon", ym.plusMonths(1).getMonthValue());
    }

    @GetMapping("/meet/month")
    public String month(@RequestParam(required = false) String ym, Model model) {
        base(model);
        YearMonth y = MeetService.ym(ym);
        monthNav(model, y);
        model.addAttribute("s", meet.monthSummary(y));
        model.addAttribute("mm", meet.monthMeet(y));
        model.addAttribute("hold", meet.onHold());
        model.addAttribute("STATUS", MeetService.STATUS);
        return "meet-month";
    }

    @PostMapping("/meet/month/{ym}")
    public Object saveMonth(@PathVariable String ym, @RequestParam Map<String, String> p, HttpServletRequest req) {
        YearMonth y = MeetService.ym(ym);
        return Web.reply(req, meet.saveMonth(y, p), "/meet/month?ym=" + y);
    }

    @GetMapping("/meet/monthly-meeting")
    public String monthlyMeeting(@RequestParam(required = false) String ym, Model model) {
        base(model);
        YearMonth y = MeetService.ym(ym);
        monthNav(model, y);
        Map<String, Object> mm = meet.monthMeet(y);
        model.addAttribute("s", meet.monthSummary(y));
        model.addAttribute("mm", mm);
        model.addAttribute("presenter", Txt.blank(mm.get("Presenter")) ? meet.nextPresenter(y) : Txt.str(mm.get("Presenter")));
        model.addAttribute("retros", meet.retros(y));
        model.addAttribute("hist", meet.planHistory(null, y.toString()));
        model.addAttribute("nextTargets", meet.targets(y.plusMonths(1)));
        return "meet-monthly-meeting";
    }

    @PostMapping("/meet/monthly-meeting/{ym}/{section}")
    public Object saveMonthly(@PathVariable String ym, @PathVariable String section, @RequestParam Map<String, String> p, HttpServletRequest req) {
        YearMonth y = MeetService.ym(ym);
        return Web.reply(req, meet.saveMonthMeet(y, section, p), "/meet/monthly-meeting?ym=" + y + "#" + section);
    }

    @GetMapping("/meet/monthly-meeting/{ym}/report.docx")
    public ResponseEntity<byte[]> report(@PathVariable String ym) throws IOException {
        YearMonth y = MeetService.ym(ym);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, Web.disposition(false, y.getMonthValue() + "월 업무 진척 및 " + y.plusMonths(1).getMonthValue() + "월 계획(초안).docx"))
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")).body(files.reportDocx(y));
    }

    // ───────── 1:1 면담 ─────────

    @GetMapping("/meet/one")
    public String one(@RequestParam(required = false) String m, @RequestParam(required = false) String edit, Model model) {
        base(model);
        model.addAttribute("list", meet.ones(m));
        model.addAttribute("m", Txt.str(m));
        model.addAttribute("gaps", meet.oneGaps());
        model.addAttribute("due", meet.followDue());
        model.addAttribute("edit", Txt.str(edit));
        model.addAttribute("today", Kst.today().toString());
        model.addAttribute("follow", Kst.today().plusWeeks(2).toString());
        return "meet-one";
    }

    @PostMapping("/meet/one")
    public Object oneAdd(@RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.saveOne(null, p), "/meet/one");
    }

    @PostMapping("/meet/one/{id}")
    public Object oneSave(@PathVariable String id, @RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.saveOne(id, p), "/meet/one#o-" + id);
    }

    @PostMapping("/meet/one/{id}/delete")
    public Object oneDelete(@PathVariable String id, HttpServletRequest req) {
        return Web.reply(req, meet.deleteOne(id), "/meet/one");
    }

    // ───────── 설정·엑셀 ─────────

    @GetMapping("/meet/settings")
    public String settings(Model model) {
        base(model);
        model.addAttribute("roster", String.join("\n", meet.memberNames()));
        model.addAttribute("day", meet.meetDay());
        model.addAttribute("time", meet.meetTime());
        model.addAttribute("deadlineHour", meet.deadlineHour());
        model.addAttribute("T_DAYS", MeetService.DAYS);
        model.addAttribute("rested", meet.allMembers().stream().filter(x -> Integer.valueOf(0).equals(x.get("Active"))).map(x -> Txt.str(x.get("Name"))).toList());
        return "meet-settings";
    }

    @PostMapping("/meet/settings")
    public Object saveSettings(@RequestParam Map<String, String> p, HttpServletRequest req) {
        return Web.reply(req, meet.saveSettings(p.get("roster"), p.get("day"), p.get("time"), p.get("deadline")), "/meet/settings");
    }

    @PostMapping("/meet/import")
    public Object importExcel(@RequestParam(required = false) MultipartFile upload, HttpServletRequest req) throws IOException {
        if (upload == null || upload.isEmpty()) return Web.reply(req, Op.bad("엑셀 파일을 고르세요."), null);
        return Web.reply(req, files.importExcel(upload.getOriginalFilename(), upload.getBytes()), "/meet");
    }

    @GetMapping("/meet/export.xls")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String what) throws IOException {
        Set<String> set = new LinkedHashSet<>();
        if (Txt.blank(what) || "all".equals(what)) set.addAll(MeetFiles.SHEETS);
        else for (String s : what.split(",")) if (MeetFiles.SHEETS.contains(s.strip())) set.add(s.strip());
        String name = set.size() > 1 ? "파트회의자료" : switch (set.isEmpty() ? "" : set.iterator().next()) {
            case "weekly" -> "주간입력"; case "minutes" -> "회의록"; case "one" -> "1대1면담"; case "rate" -> "이행률";
            case "plan" -> "업무계획"; case "month" -> "월간진척"; case "retro" -> "회고"; case "history" -> "계획변경이력"; default -> "파트회의자료";
        };
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, Web.disposition(false, name + "-" + Kst.today() + ".xls"))
            .contentType(MediaType.parseMediaType("application/vnd.ms-excel")).body(files.exportXls(set));
    }

    static List<String> list(String... s) { return List.of(s); }
}
