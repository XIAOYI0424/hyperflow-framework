package io.github.xiaoyi0424.hyperflow.adapters.security;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 阶段 14 · 敏感信息扫描：扫描配置/日志/文本中的密钥、口令、token 与证件号，
 * 输出命中类型与脱敏后的片段（不回显原文），供出口拦截与合规审计使用。
 */
public final class SecretScanner {
    public record Finding(String type, String maskedSnippet, int start) {
    }

    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put("API_KEY", Pattern.compile("(?i)(api[_-]?key\\s*[:=]\\s*)[A-Za-z0-9_\\-]{8,}"));
        PATTERNS.put("PASSWORD", Pattern.compile("(?i)(password\\s*[:=]\\s*)\\S{4,}"));
        PATTERNS.put("TOKEN", Pattern.compile("(?i)(token\\s*[:=]\\s*)\\S{8,}"));
        PATTERNS.put("ID_CARD", Pattern.compile("\\b[1-9]\\d{5}(19|20)\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx]\\b"));
        PATTERNS.put("BANK_CARD", Pattern.compile("\\b\\d{16,19}\\b"));
    }

    public List<Finding> scan(String text) {
        List<Finding> findings = new ArrayList<>();
        if (text == null) {
            return findings;
        }
        for (Map.Entry<String, Pattern> e : PATTERNS.entrySet()) {
            java.util.regex.Matcher m = e.getValue().matcher(text);
            while (m.find()) {
                String matched = m.group().trim();
                findings.add(new Finding(e.getKey(), mask(matched), m.start()));
            }
        }
        return List.copyOf(findings);
    }

    public Map<String, Object> report(String text) {
        List<Finding> findings = scan(text);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", findings.isEmpty());
        out.put("findingCount", findings.size());
        out.put("findings", findings);
        return out;
    }

    /** 脱敏：仅保留前 2 位与后 2 位，中间以 **** 代替，避免审计回显原文。 */
    public static String mask(String value) {
        if (value == null || value.length() <= 4) {
            return "****";
        }
        return value.substring(0, 2) + "****" + value.substring(value.length() - 2);
    }
}
