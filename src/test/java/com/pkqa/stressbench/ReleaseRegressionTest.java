package com.pkqa.stressbench;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ReleaseRegressionTest {
    @TempDir Path home;
    FakeServerHarness server;
    FakeServerHarness.FakeCaller c;
    StressBenchEngine e;
    @BeforeEach void init() throws Exception {
        server=new FakeServerHarness(home);
        c=server.consoleCaller();
        e=new StressBenchEngine();
        e.setSyncIoForTesting(true);
    }
    @Test void lastOnNewServerGivesReply() {
        e.lastReportCommand(c);
        assertFalse(c.allMessages().isBlank());
    }
    @Test void historyOnEmptyFolderGivesReply() throws Exception {
        Files.createDirectories(home.resolve("reports"));
        e.historyCommand(c,10);
        assertFalse(c.allMessages().isBlank());
    }
    @Test void slotsConsumedWhileWaitingForConfirmation() throws Exception {
        server.maxPlayers=2;
        Files.writeString(server.dirtyMarkerPath(),"previous world");
        e.setMode(c,"explore");
        e.startCustomTest(c,2,1,2,5,3);
        assertTrue(e.hasPendingStart());
        server.addPlayer("NewArrival",false);
        e.confirmCommand(c,e.getPendingStartToken(),Set.of());
        server.runTicks(e,6,3,20);
        assertEquals(0,server.trackedBotCount());
        assertEquals(0,server.ticketsRequestedTotal);
        assertEquals(StressBenchEngine.State.IDLE,e.getState());
    }
    @Test void slotsConsumedBetweenBotPlacements(){
        server.maxPlayers=2;
        e.setMode(c,"cluster");
        e.startCustomTest(c,2,1,2,5,3);
        server.runTicks(e,1,3,20);
        assertEquals(1,server.trackedBotCount());
        server.addPlayer("NewArrival",false);
        server.runTicks(e,5,3,20);
        assertEquals(0,server.trackedBotCount());
        assertEquals(0,server.activeTickets);
        assertEquals(StressBenchEngine.State.IDLE,e.getState());
        var ids=ReportHistory.listRunIds(home.resolve("reports"));
        assertEquals(1,ids.size());
        assertEquals("SLOT_LIMIT_PROTECTED",ReportHistory.loadRun(home.resolve("reports"),ids.getFirst()).stopKind());
    }
    @Test void previewButtonBoundToDisplayedPlan() throws Exception {
        var owner=server.addPlayer("Owner",true);
        var caller=server.playerCaller(owner);
        e.setMode(caller,"cluster");
        Files.writeString(server.configPath(),"default_start_bots=1\ndefault_max_bots=1\n");
        e.previewDefault(caller,false);
        var button=caller.richSuccesses.stream().flatMap(line->line.parts().stream())
            .filter(p->p.clickAction()==ServerAccess.ClickAction.RUN_COMMAND && p.clickValue().contains("start")).findFirst().orElseThrow();
        Files.writeString(server.configPath(),"default_start_bots=6\ndefault_max_bots=6\n");
        assertTrue(button.clickValue().startsWith("/stresstest start preview "));
        assertEquals(0,e.startPreview(caller,button.clickValue().split(" ")[3]));
        server.runTicks(e,8,3,20);
        assertEquals(0,server.trackedBotCount());
        assertEquals(0,server.ticketsRequestedTotal);
    }
    private String previewId() {
        var m = java.util.regex.Pattern.compile("stresstest start preview ([\\w-]+)").matcher(c.allMessages());
        assertTrue(m.find(), c.allMessages());
        c.clearMessages();
        return m.group(1);
    }
    @Test void previewIsSingleUseAndBoundToOwner() {
        var other = server.playerCaller(server.addPlayer("SecondAdmin",true));
        e.setMode(c,"cluster");
        e.previewCustom(c,1,1,1,5,3);
        String id = previewId();
        assertEquals(0,e.startPreview(other,id));
        assertEquals(1,e.startPreview(c,id));
        server.runTicks(e,175,4,20);
        assertEquals(StressBenchEngine.State.IDLE,e.getState());
        assertEquals(0,e.startPreview(c,id));
    }
    @Test void expiredOrSupersededOrStalePreviewCannotStart() {
        e.setMode(c,"cluster");
        e.previewCustom(c,1,1,1,5,3);
        String first = previewId();
        e.previewCustom(c,2,1,2,5,3);
        String second = previewId();
        assertEquals(0,e.startPreview(c,first));
        server.wallMs+=61000;
        assertEquals(0,e.startPreview(c,second));
        e.previewCustom(c,1,1,1,5,3);
        String third = previewId();
        server.externalFakes++;
        assertEquals(0,e.startPreview(c,third));
        e.previewCustom(c,1,1,1,5,3);
        String fourth = previewId();
        e.setMode(c,"idle");
        assertEquals(0,e.startPreview(c,fourth));
        assertEquals(0,server.ticketsRequestedTotal);
    }
    @Test void previewDoesNotBypassHeavyConsent() {
        server.maxPlayers=150;
        e.setMode(c,"cluster");
        e.previewPreset(c,StressBenchEngine.Preset.HEAVY);
        assertEquals(1,e.startPreview(c,previewId()));
        assertTrue(e.hasPendingStart());
        assertEquals(0,e.confirmCommand(c,e.getPendingStartToken(),Set.of()));
        assertEquals(0,server.ticketsRequestedTotal);
    }
    @Test void slotsConsumedDuringChunkWaitReleaseTickets() {
        server.maxPlayers=2;
        server.instantChunks=false;
        e.setMode(c,"cluster");
        e.startCustomTest(c,2,1,2,5,3);
        server.runTicks(e,3,3,20);
        assertTrue(server.activeTickets>0);
        server.externalFakes++;
        server.runTicks(e,1,3,20);
        assertEquals(0,server.activeTickets);
        assertEquals(0,server.trackedBotCount());
        assertEquals(StressBenchEngine.State.IDLE,e.getState());
    }
    @Test void incompleteMultiRoundTierNotCompared() throws Exception {
        e.setMode(c,"cluster");
        Files.writeString(server.configPath(),"samples_per_tier=3\n");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,182,4,20);
        e.stopTest(c,"stop");
        Path dir=home.resolve("reports");
        var left=ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        assertEquals(1,left.rounds().size()); assertEquals(3,left.samplesPerTier());
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,510,4,20);
        var right=ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        assertEquals(3,right.rounds().size());
        var cmp=ReportHistory.compare(left,right,StressBenchI18n.Lang.ZH_CN);
        assertTrue(cmp.matchedTiers().isEmpty(),"Matched incomplete 1/3 tier with 3/3 tier: "+cmp.matchedTiers().size());
    }
    @Test void sameMapDifferentLanguageMustNotCountAsMapChange() throws Exception {
        Path dir=home.resolve("reports");
        e.setMode(c,"cluster");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,175,4,20);
        var left=ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        e.setLanguageCommand(c,"en_us");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,175,4,20);
        var right=ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        assertNotEquals(left.runId(),right.runId());
        var cmp=ReportHistory.compare(left,right,StressBenchI18n.Lang.EN_US);
        assertFalse(String.join(" ",cmp.qualityCaveats()).contains("Map states differ"),left.mapStatus()+" vs "+right.mapStatus());
    }
    @Test void englishCompareTranslatesCsvGrades() throws Exception {
        e.setMode(c,"cluster");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,180,3,20);
        var dir = home.resolve("reports");
        var record = ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        var lang = StressBenchI18n.Lang.EN_US;
        var cmp = ReportHistory.compare(record, record, lang);
        assertEquals(1,cmp.matchedTiers().size());
        String lines = String.join("\n",ReportHistory.formatComparisonLines(cmp,lang));
        assertTrue(lines.contains("Grade: Optimal"),lines);
        assertFalse(lines.contains("流畅"));
    }
    @Test void invalidRoundSequenceAndStationaryWalkersAreExcluded() throws Exception {
        Files.writeString(server.configPath(),"samples_per_tier=2\n");
        e.setMode(c,"cluster");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,355,3,20);
        Path dir = home.resolve("reports");
        String id = ReportHistory.listRunIds(dir).getFirst();
        var original = ReportHistory.loadRun(dir,id);
        var lang = StressBenchI18n.Lang.ZH_CN;
        assertEquals(1,ReportHistory.compare(original,original,lang).matchedTiers().size());
        Path csv = dir.resolve("stress_results_"+id+".csv");
        var lines = Files.readAllLines(csv);
        var cols = Arrays.asList(lines.getFirst().split(","));
        for (var field : List.of("轮次","位移达标人数","实际假人数","计划轮数")) {
            var values = lines.getLast().split(",", -1);
            values[cols.indexOf(field)] = Set.of("位移达标人数","实际假人数").contains(field) ? "0" : "1";
            Files.write(csv,List.of(lines.getFirst(),lines.get(1),String.join(",",values)));
            var invalid = ReportHistory.loadRun(dir,id);
            assertTrue(ReportHistory.compare(original,invalid,lang).matchedTiers().isEmpty(),field);
        }
    }
    @Test void expiredConfirmationDoesNotStart() throws Exception {
        Files.writeString(server.dirtyMarkerPath(),"previous world");
        e.startCustomTest(c,1,1,1,5,3);
        assertTrue(e.hasPendingStart());
        String tok=e.getPendingStartToken();
        server.wallMs+=61000;
        assertEquals(0,e.confirmCommand(c,tok,Set.of()));
        assertFalse(e.hasPendingStart());
        assertEquals(0,server.ticketsRequestedTotal);
    }
    @Test void thirdRoundLongStableQualified() throws Exception {
        Files.writeString(server.configPath(),"samples_per_tier=3\n");
        e.setMode(c,"cluster");
        e.startCustomTest(c,1,1,1,30,3);
        server.runTicks(e,2040,4,20);
        Path dir=home.resolve("reports");
        var r=ReportHistory.loadRun(dir,ReportHistory.listRunIds(dir).getFirst());
        assertEquals(3,r.rounds().size());
        assertTrue(Files.readString(dir.resolve("stress_meta_"+r.runId()+".json")).contains("\"verifiedOptimalBots\": 1,"));
        assertEquals(0,server.activeTickets);
        assertEquals(0,server.trackedBotCount());
    }
    @Test void cleanupOnStoppingWhileChunksPending() {
        server.instantChunks=false;
        e.setMode(c,"cluster");
        e.startCustomTest(c,2,1,2,5,3);
        server.runTicks(e,3,4,20);assertTrue(server.activeTickets>0);
        e.onServerStopping(server);
        assertEquals(0,server.activeTickets);assertEquals(0,server.trackedBotCount());
        assertEquals(1,ReportHistory.listRunIds(home.resolve("reports")).size());
    }
    @Test void englishLastUsesEnglishGradeAndRoundLabel() {
        e.setLanguageCommand(c,"en_us");
        e.setMode(c,"cluster");
        e.startCustomTest(c,1,1,1,5,3);
        server.runTicks(e,180,3,20);
        c.clearMessages();
        e.lastReportCommand(c);
        assertTrue(c.allMessages().contains("Optimal"));
        assertTrue(c.allMessages().contains("round 1/1"));
        assertFalse(c.allMessages().contains("流畅"));
    }
}
