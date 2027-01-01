package io.github.xiaoyi0424.hyperflow.control.chaos;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 补齐阶段 T · framework-control 模块内近距单测：
 * 覆盖 PitrRestoreSimulator 与 DrillEvidenceReport 的全部分支，
 * 保证本模块 JaCoCo 70% 行覆盖率门禁达标。
 */
class StageTPitrAndEvidenceTest {

    @Test
    void pitrRestoreReplaysFullBackupAndIncrementalWalBeforeFault() {
        PitrRestoreSimulator pitr = new PitrRestoreSimulator();
        pitr.fullBackup(Map.of("order1", "v1", "order2", "v2"));
        pitr.appendWal("INSERT", "order3", "v3");
        pitr.appendWal("UPDATE", "order1", "v1-updated");
        pitr.appendWal("DELETE", "order2", "");
        long faultSec = pitr.nowSec();
        pitr.appendWal("DELETE", "order1", ""); // 故障点误删
        pitr.appendWal("UNKNOWN", "order4", "ignored"); // 未知操作，应忽略

        var report = pitr.restoreTo(faultSec);
        Map<String, String> restored = pitr.restoredSnapshot(faultSec);

        assertTrue(report.success());
        assertEquals("v1-updated", restored.get("order1"));
        assertFalse(restored.containsKey("order2")); // 故障点前的有效 DELETE 已重放
        assertEquals("v3", restored.get("order3"));
        assertFalse(restored.containsKey("order4"));
        assertEquals(2, report.restoredRecords());
        assertTrue(report.rpoSeconds() >= 1);
        assertTrue(report.rtoMs() >= 0);
        assertTrue(report.note().contains("restored to before T=" + faultSec));
    }

    @Test
    void evidenceReportAggregatesCategoriesAndCompliance() {
        DrillEvidenceReport evidence = new DrillEvidenceReport();
        evidence.recordFault("redis-down", true, 1, "ok");
        evidence.recordGrayRollback(true, 2, "rolled-back");
        evidence.recordPitr(true, 1, 3, 2);

        Map<String, Object> map = evidence.toMap();
        assertEquals(3, map.get("total"));
        assertEquals(3L, map.get("passed"));
        assertEquals(0L, map.get("failed"));
        assertEquals(true, map.get("compliant"));
        String json = evidence.toJson();
        assertTrue(json.contains("\"compliant\":true"));
        assertTrue(json.contains("fault-injection"));
        assertTrue(json.contains("gray-rollback"));
        assertTrue(json.contains("pitr-restore"));

        evidence.record("custom", "failed-case", false, 0, "nope");
        assertEquals(false, evidence.toMap().get("compliant"));
        assertEquals(1L, evidence.toMap().get("failed"));
    }
}
