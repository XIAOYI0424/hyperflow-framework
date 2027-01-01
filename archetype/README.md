# HyperFlow 应用 Maven Archetype

一键生成「只写业务模型 + 业务动作」的 HyperFlow 业务应用骨架。

## 安装

```bash
# 1. 安装框架到 ~/.m2
mvn -B install -DskipTests

# 2. 安装 archetype
mvn -f archetype/pom.xml install
```

## 生成新项目

```bash
mvn archetype:generate \
  -DarchetypeGroupId=io.github.xiaoyi0424.hyperflow \
  -DarchetypeArtifactId=hyperflow-app-archetype \
  -DarchetypeVersion=0.1.0-SNAPSHOT \
  -DgroupId=com.example \
  -DartifactId=my-order-app \
  -Dversion=1.0-SNAPSHOT \
  -Dpackage=com.example.order \
  -DinteractiveMode=false
```

生成内容：`pom.xml`（依赖 framework-adapters/control）、`models.json`（示例模型 + 校验 + 唯一约束）、`src/main/java/<package>/App.java`（业务动作示例）、`README.md`。

业务开发者只需编辑 `models.json` 与 `App.java` 即可运行与部署，无需接触稳定性管道、权限、脱敏、指标、探针等底座代码。

## 结构

```
archetype/
├── pom.xml                                   # maven-archetype 打包
└── src/main/resources/
    ├── META-INF/maven/archetype-metadata.xml # 文件集与过滤规则
    └── archetype-resources/                  # 生成模板
        ├── pom.xml
        ├── models.json
        ├── README.md
        └── src/main/java/App.java
```
