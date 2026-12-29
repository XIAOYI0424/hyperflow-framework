package io.github.xiaoyi0424.hyperflow.metadata.model;

/** 元数据字段类型：映射到 DDL 与参数校验。 */
public enum FieldType {
    LONG("BIGINT"),
    STRING("VARCHAR(255)"),
    DECIMAL("DECIMAL(18,2)"),
    BOOLEAN("BOOLEAN"),
    DATETIME("TIMESTAMP");

    private final String sqlType;

    FieldType(String sqlType) {
        this.sqlType = sqlType;
    }

    public String sqlType() {
        return sqlType;
    }
}
