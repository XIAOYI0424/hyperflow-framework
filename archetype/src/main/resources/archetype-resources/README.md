# ${artifactId}

由 HyperFlow Maven archetype 生成的业务应用：只需维护 `models.json`（模型声明）与 `src/main/java/${package}/App.java`（业务动作）。

## 前置

先将 HyperFlow 框架安装到本地仓库：

```bash
cd <hyperflow-framework-root>
mvn -B install -DskipTests
mvn -f archetype/pom.xml install
```

## 运行

```bash
mvn -B compile
mvn -B exec:java -Dexec.mainClass=${package}.App
# 或打包后：java -cp "target/classes:$(mvn dependency:build-classpath -Dmdep.outputFile=/dev/stdout -q)" ${package}.App 8080
```

- CRUD：`POST/GET /api/t_product`（模型 `models.json` 自动提供校验、唯一约束、权限、脱敏）
- 动作：`POST /actions/app.ping`
- 管理界面：`/admin/`，探针：`/health/live`、`/health/ready`，指标：`/metrics`
