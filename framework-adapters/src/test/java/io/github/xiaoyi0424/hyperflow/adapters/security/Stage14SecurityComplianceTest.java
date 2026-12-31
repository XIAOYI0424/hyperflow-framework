package io.github.xiaoyi0424.hyperflow.adapters.security;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Stage14SecurityComplianceTest {

    @Test
    void secretScannerFindsAndMasksWithoutLeakingRaw() {
        SecretScanner scanner = new SecretScanner();
        String text = "api_key=sk_live_abcdef123456 password=hunter2 token=abc12345678 id=110101199001011234";
        var findings = scanner.scan(text);
        assertTrue(findings.stream().anyMatch(f -> f.type().equals("API_KEY")));
        assertTrue(findings.stream().anyMatch(f -> f.type().equals("PASSWORD")));
        assertTrue(findings.stream().anyMatch(f -> f.type().equals("TOKEN")));
        assertTrue(findings.stream().anyMatch(f -> f.type().equals("ID_CARD")));
        assertTrue(findings.stream().allMatch(f -> f.maskedSnippet().contains("****")), "命中项须脱敏");
        assertFalse(scanner.scan("hello world").stream().findAny().isPresent());
        assertEquals(true, scanner.report("hello world").get("clean"));
        assertEquals(false, scanner.report(text).get("clean"));
    }

    @Test
    void accessDecisionDefaultsDenyAndDenyOverridesAllow() {
        AccessDecisionEngine engine = new AccessDecisionEngine();
        AccessDecisionEngine.Request buyer = new AccessDecisionEngine.Request(
                "alice", Set.of("buyer"), "order", "create", "prod");
        assertFalse(engine.decide(buyer), "无策略默认拒绝（fail-closed）");

        engine.allow("buyer", "order", "create", "prod");
        assertTrue(engine.decide(buyer));
        assertFalse(engine.decide(new AccessDecisionEngine.Request(
                "alice", Set.of("buyer"), "order", "create", "staging")), "环境不匹配拒绝");

        engine.deny("buyer", "order", "create", "prod");
        assertFalse(engine.decide(buyer), "显式拒绝优先于允许");
        engine.allow("*", "order", "read", "*");
        assertTrue(engine.decide(new AccessDecisionEngine.Request(
                "bob", Set.of(), "order", "read", "staging")), "通配允许");
    }

    @Test
    void keyRotationSchedulerDetectsDueKeysAndRotates() {
        KeyRotationScheduler scheduler = new KeyRotationScheduler();
        Instant now = Instant.now();
        scheduler.register("k1", now.minus(40, ChronoUnit.DAYS), 30);
        scheduler.register("k2", now.minus(5, ChronoUnit.DAYS), 30);
        assertEquals(java.util.List.of("k1"), scheduler.dueForRotation(now));
        assertEquals("ACTIVE", scheduler.status("k1"));
        assertTrue(scheduler.rotate("k1", now));
        assertEquals("RETIRED", scheduler.status("k1"));
        assertFalse(scheduler.rotate("k1", now), "已轮换不可重复");
        assertTrue(scheduler.dueForRotation(now).isEmpty());
        assertEquals(1, scheduler.rotationLog().size());
        assertEquals("UNKNOWN", scheduler.status("missing"));
        assertThrows(IllegalArgumentException.class, () -> scheduler.register("k3", now, 0));
    }

    @Test
    void complianceChecklistAggregatesSignals() {
        ComplianceAuditChecklist checklist = new ComplianceAuditChecklist();
        Map<String, Boolean> allOk = Map.of(
                "licenseOk", true, "archOk", true, "auditOk", true, "maskingOk", true,
                "signatureOk", true, "drillOk", true, "budgetOk", true);
        ComplianceAuditChecklist.Report ok = checklist.evaluate(allOk);
        assertTrue(ok.compliant());
        assertEquals(7, ok.items().size());
        assertEquals(7L, checklist.toMap(ok).get("passed"));

        Map<String, Boolean> missing = Map.of("licenseOk", true, "budgetOk", false);
        ComplianceAuditChecklist.Report bad = checklist.evaluate(missing);
        assertFalse(bad.compliant());
        assertTrue(((java.util.List<?>) checklist.toMap(bad).get("failedItems")).contains("ERROR_BUDGET"));
    }

    @Test
    void securityIncidentTrackerTransitionsAndFilters() {
        SecurityIncidentTracker tracker = new SecurityIncidentTracker();
        var i1 = tracker.report("越权访问尝试", SecurityIncidentTracker.Severity.HIGH);
        var i2 = tracker.report("日志含明文口令", SecurityIncidentTracker.Severity.CRITICAL);
        assertEquals("SEC-1", i1.id());
        assertTrue(tracker.transition(i1.id(), SecurityIncidentTracker.Status.INVESTIGATING));
        assertTrue(tracker.transition(i1.id(), SecurityIncidentTracker.Status.CLOSED));
        assertFalse(tracker.transition(i1.id(), SecurityIncidentTracker.Status.OPEN), "终态不可再流转");
        assertEquals(1, tracker.bySeverity(SecurityIncidentTracker.Severity.CRITICAL).size());
        assertEquals(1, tracker.openIncidents().size(), "仅剩余未关闭事件");
        assertEquals("OPEN", tracker.get(i2.id()).status().name());
        assertNull(tracker.get("missing"));
    }
}
