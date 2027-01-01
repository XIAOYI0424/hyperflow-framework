# HyperFlow 管理界面（web-admin）

零外部依赖的单文件元数据驱动管理界面，由框架在 `/admin/` 自动托管（工作目录存在 `web-admin/index.html` 时）。

## 能力

- 从 `/openapi.json` 的 `x-table`、`x-primaryKey`、`x-unique`、`x-relations` 与字段元数据自动生成模型标签页、字段表单与校验提示。
- 模型记录 CRUD（新建/列表/删除/清空），自动按字段类型解析数值/布尔。
- 一对多关系钻取：点击行内「查看<关系名>」调用 `GET /api/{table}/{id}/{relation}` 展示子记录。
- 支持令牌认证（填写后自动附带 `Authorization: Bearer <token>`，与阶段 AA 身份绑定兼容）。
- 治理端点面板：metrics、compliance、tuning、query-plan、audit/architecture、adr、knowledge、openapi。

## 访问

```bash
java -jar dist/hyperflow-demo.jar 8080 data/hyperflow web-demo
# 测试页：http://127.0.0.1:8080/demo/
# 管理界面：http://127.0.0.1:8080/admin/
```

> 生产环境务必设置 `HYPERFLOW_API_TOKEN` 并在管理界面填写令牌；测试结束后关闭 `/admin/` 暴露或置于认证网关之后。
