package local.audit.meet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import local.audit.Db;
import local.audit.Kst;
import local.audit.Op;
import local.audit.Paths2;
import local.audit.Settings;
import local.audit.Txt;

class MeetTest {
    @TempDir Path dir;
    MeetService meet;
    MeetFiles files;

    @BeforeEach
    void setUp() throws Exception {
        Kst.clock = Clock.fixed(Instant.parse("2027-01-13T03:00:00Z"), ZoneOffset.UTC);   // 2027-01-13(수)
        Db db = new Db(new Paths2(dir.toString()));
        meet = new MeetService(db, new Settings(db));
        files = new MeetFiles(meet);
        assertTrue(meet.saveSettings("김하나\n이두리\n박세나", "1", "09:00", "17").ok);
    }

    String id(String name) { return meet.members().stream().filter(m -> name.equals(m.get("Name"))).findFirst().map(m -> Txt.str(m.get("Id"))).orElseThrow(); }

    @Test
    void seedsThirtyTwoPlanItemsOnce() {
        assertEquals(32, meet.plan(null, null, null, null).size());
        Db db = meet.db();
        new MeetService(db, new Settings(db));
        assertEquals(32, meet.plan(null, null, null, null).size());
    }

    @Test
    void rateCountsCheckedPromisesAndImportedCounts() {
        LocalDate w1 = LocalDate.of(2027, 1, 4), w2 = w1.plusWeeks(1);
        String kim = id("김하나");
        meet.saveEntry(w1, kim, Map.of("p1", "A", "p2", "B", "p3", "C", "blocker", "", "comment", ""));
        assertNull(MeetService.rate(meet.entry(w1, kim)));                       // 아직 확인 전
        Map<String, String> p = new HashMap<>(Map.of("p1", "D", "d1", "1", "d2", "0", "d3", "1"));
        meet.saveEntry(w2, kim, p);
        assertArrayEquals(new int[] { 2, 3 }, MeetService.rate(meet.entry(w1, kim)));
        assertEquals("67%", MeetService.pct(MeetService.rate(meet.entry(w1, kim))));
        // 미확인 약속은 세지 않는다
        meet.saveEntry(w2, kim, new HashMap<>(Map.of("p1", "D", "d1", "1", "d2", "", "d3", "")));
        assertArrayEquals(new int[] { 1, 1 }, MeetService.rate(meet.entry(w1, kim)));
        // 엑셀에서 가져온 개수
        Map<String, Object> e = new HashMap<>(Map.of("P1", "", "ImpDone", 2, "ImpCount", 4));
        assertArrayEquals(new int[] { 2, 4 }, MeetService.rate(e));
        Map<String, Object> t = meet.rateTable(w1, 2);
        assertEquals("100%", t.get("avg"));
    }

    @Test
    void openDecisionsCarryToNextMeetingUntilDone() {
        Op a = meet.addDecision(Map.of("meetDate", "2027-01-04", "agenda", "자료 지연", "decision", "팀장에게 요청", "owner", "파트장", "due", "2027-01-08"));
        meet.addDecision(Map.of("meetDate", "2027-01-04", "decision", "초안 공유"));
        assertEquals(0, meet.carried(LocalDate.of(2027, 1, 4)).size());           // 같은 회의에서는 이월 아님
        List<Map<String, Object>> c = meet.carried(LocalDate.of(2027, 1, 11));
        assertEquals(2, c.size());
        assertTrue((Boolean) c.stream().filter(d -> a.id.equals(d.get("Id"))).findFirst().orElseThrow().get("late"));   // 기한 1/8 지남(오늘 1/13)
        meet.updateDecision(a.id, Map.of("status", "완료"));
        assertEquals(1, meet.carried(LocalDate.of(2027, 1, 11)).size());
        meet.updateDecision(c.get(1).get("Id").toString(), Map.of("status", "보류"));
        assertEquals(1, meet.carried(LocalDate.of(2027, 1, 18)).size(), "보류도 계속 이월해 보여 준다");
        assertFalse(meet.updateDecision(a.id, Map.of("status", "없는상태")).ok);
    }

    @Test
    void monthlyTargetsFollowQuartersAndCycle() {
        assertEquals(Set.of(1, 2, 3, 4), MeetService.quarters("1~4Q", "분기"));
        assertEquals(Set.of(2, 4), MeetService.quarters("2Q, 4Q", "반기"));
        assertEquals(Set.of(), MeetService.quarters("하반기(보류)", "연 1회"));
        assertEquals(Set.of(3, 4), MeetService.quarters("하반기", "연 1회"));
        assertEquals(Set.of(1, 2, 3, 4), MeetService.quarters("", "매월"));
        List<Map<String, Object>> jan = meet.targets(YearMonth.of(2027, 1)), apr = meet.targets(YearMonth.of(2027, 4));
        assertTrue(jan.stream().anyMatch(x -> "평가지표 고객 관점 점검".equals(x.get("Name"))));
        assertFalse(jan.stream().anyMatch(x -> "보상 고객 여정 진단".equals(x.get("Name"))));
        assertTrue(apr.stream().anyMatch(x -> "보상 고객 여정 진단".equals(x.get("Name"))));
        assertFalse(apr.stream().anyMatch(x -> "고객응대 직원 보호 체계 점검".equals(x.get("Name"))));   // 보류
        assertTrue(jan.stream().anyMatch(x -> "법인카드 점검".equals(x.get("Name"))));
        // 상태 저장과 요약
        String card = jan.stream().filter(x -> "법인카드 점검".equals(x.get("Name"))).findFirst().orElseThrow().get("Id").toString();
        meet.saveMonth(YearMonth.of(2027, 1), Map.of("st_" + card, "지연", "memo_" + card, "카드사 자료 지연", "findTotal", "8", "findClosed", "6"));
        Map<String, Object> s = meet.monthSummary(YearMonth.of(2027, 1));
        assertEquals(1, ((Map<?, ?>) s.get("counts")).get("지연"));
        assertEquals("75%", s.get("findRate"));
        assertEquals(1, ((List<?>) s.get("late")).size());
    }

    @Test
    void planChangesKeepHistory() {
        Map<String, Object> x = meet.plan(null, null, null, "법인카드").get(0);
        Map<String, String> p = new HashMap<>();
        p.put("no", Txt.str(x.get("No"))); p.put("area", Txt.str(x.get("Area"))); p.put("category", Txt.str(x.get("Category")));
        p.put("name", "법인카드 점검"); p.put("cycle", "매월"); p.put("quarters", "2~4Q"); p.put("type", "기존"); p.put("owner", "이두리"); p.put("reason", "1분기 시스템 교체");
        Op op = meet.savePlan(x.get("Id").toString(), p);
        assertTrue(op.ok, op.message);
        List<Map<String, Object>> h = meet.planHistory(x.get("Id").toString(), null);
        assertEquals(2, h.size());
        assertTrue(h.stream().anyMatch(r -> "수행 분기".equals(r.get("Field")) && "1~4Q".equals(r.get("Old")) && "2~4Q".equals(r.get("New")) && "1분기 시스템 교체".equals(r.get("Reason"))));
        assertFalse(meet.targets(YearMonth.of(2027, 1)).stream().anyMatch(r -> "법인카드 점검".equals(r.get("Name"))));
        assertTrue(meet.deletePlan(x.get("Id").toString(), "통합").ok);
        assertEquals(31, meet.plan(null, null, null, null).size());
        assertEquals(1, meet.planHistory(null, "2027-01").stream().filter(r -> "삭제".equals(r.get("Field"))).count());
    }

    @Test
    void presenterRotatesByRosterOrder() {
        assertEquals("김하나", meet.nextPresenter(YearMonth.of(2027, 1)));
        meet.saveMonthMeet(YearMonth.of(2027, 1), "present", Map.of("presenter", "김하나", "title", "여정 진단"));
        assertEquals("이두리", meet.nextPresenter(YearMonth.of(2027, 2)));
        assertEquals("박세나", meet.nextPresenter(YearMonth.of(2027, 3)));   // 2월 기록이 없어도 차례대로
    }

    @Test
    void oneOnOneFollowUpAndGaps() {
        String kim = id("김하나");
        Op o = meet.saveOne(null, Map.of("date", "2026-12-20", "memberId", kim, "concern", "업무 편중", "support", "분담", "followDate", "2027-01-10"));
        assertTrue(o.ok, o.message);
        assertEquals(1, meet.followDue().size());
        assertEquals(3, meet.oneGaps().size());                                     // 김하나 24일 전, 나머지 기록 없음
        meet.saveOne(o.id, Map.of("date", "2026-12-20", "memberId", kim, "concern", "업무 편중", "support", "분담", "followDate", "2027-01-10", "followResult", "분담 완료"));
        assertEquals(0, meet.followDue().size());
        meet.saveOne(null, Map.of("date", "2027-01-12", "memberId", kim));
        assertEquals(2, meet.oneGaps().size());
    }

    @Test
    void importsExcelFormAndExportsAndReports() throws Exception {
        byte[] x = getClass().getResourceAsStream("/meet-sample.xlsx").readAllBytes();
        Op op = files.importExcel("양식.xlsx", x);
        assertTrue(op.ok, op.message);
        assertTrue(op.message.contains("주간 입력 3건") && op.message.contains("결정 사항 2건") && op.message.contains("1:1 면담 1건"), op.message);
        assertTrue(meet.memberNames().contains("최새람"), "명단에 없는 이름은 더함");
        String kim = id("김하나");
        Map<String, Object> e = meet.entry(LocalDate.of(2027, 1, 4), kim);
        assertEquals("A센터 자료 요청", e.get("P1"));
        assertEquals(1, e.get("Need"));
        assertArrayEquals(new int[] { 2, 3 }, MeetService.rate(e), "1/11 줄의 지난주 완료·약속 수는 1/4 주 약속의 이행");
        assertEquals(1, meet.carried(LocalDate.of(2027, 1, 11)).size());
        // 다시 가져와도 늘지 않음
        files.importExcel("양식.xlsx", x);
        assertEquals(2, meet.decisions(null).size());
        assertEquals(1, meet.ones(null).size());
        byte[] xls = files.exportXls(Set.copyOf(MeetFiles.SHEETS));
        assertTrue(xls.length > 1000);
        byte[] doc = files.reportDocx(YearMonth.of(2027, 1));
        try (var z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(doc))) {
            String body = null;
            for (var ze = z.getNextEntry(); ze != null; ze = z.getNextEntry()) if (ze.getName().equals("word/document.xml")) body = new String(z.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(body != null && body.contains("▶ (보고) 1월 업무 진척 및 2월 계획") && body.contains("□ ") && body.contains("w:top=\"1418\""), "보고서 형식");
        }
    }
}
