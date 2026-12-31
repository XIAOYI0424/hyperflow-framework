package io.github.xiaoyi0424.hyperflow.adapters.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 14 · 安全事件追踪：登记安全事件（越权、密钥泄露、注入尝试等），
 * 按严重级别分级、状态流转（OPEN→INVESTIGATING→MITIGATED→CLOSED）并可检索归档。
 */
public final class SecurityIncidentTracker {
    public enum Severity {
        LOW, MEDIUM, HIGH, CRITICAL
    }

    public enum Status {
        OPEN, INVESTIGATING, MITIGATED, CLOSED
    }

    public record Incident(String id, String title, Severity severity, Status status, Instant reportedAt) {
    }

    private final Map<String, Incident> incidents = new LinkedHashMap<>();
    private int sequence = 0;

    public Incident report(String title, Severity severity) {
        String id = "SEC-" + (++sequence);
        Incident incident = new Incident(id, title, severity, Status.OPEN, Instant.now());
        incidents.put(id, incident);
        return incident;
    }

    public boolean transition(String id, Status target) {
        Incident current = incidents.get(id);
        if (current == null || current.status() == Status.CLOSED) {
            return false;
        }
        incidents.put(id, new Incident(current.id(), current.title(), current.severity(), target,
                current.reportedAt()));
        return true;
    }

    public List<Incident> bySeverity(Severity severity) {
        List<Incident> out = new ArrayList<>();
        for (Incident i : incidents.values()) {
            if (i.severity() == severity) {
                out.add(i);
            }
        }
        return List.copyOf(out);
    }

    public List<Incident> openIncidents() {
        List<Incident> out = new ArrayList<>();
        for (Incident i : incidents.values()) {
            if (i.status() != Status.CLOSED) {
                out.add(i);
            }
        }
        return List.copyOf(out);
    }

    public Incident get(String id) {
        return incidents.get(id);
    }

    public int size() {
        return incidents.size();
    }
}
