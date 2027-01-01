# HyperFlow Framework 可运行镜像（纯 JDK 21，零第三方运行时依赖）
# 构建：docker build -t hyperflow:0.1.0 .
# 运行：docker run -p 8080:8080 -e HYPERFLOW_API_TOKEN=<令牌> hyperflow:0.1.0
# 访问测试页：http://<host>:8080/demo/   健康探针：/health/live、/health/ready

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN mvn -B -q -DskipTests package -Pprod-adapters && bash scripts/build-runnable-jar.sh

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/dist/hyperflow-demo.jar /app/hyperflow-demo.jar
COPY --from=build /src/web-demo /app/web-demo
EXPOSE 8080
# 生产环境请设置 HYPERFLOW_API_TOKEN 启用令牌认证（未设置时测试环境免认证）
ENV HYPERFLOW_API_TOKEN=""
ENTRYPOINT ["sh", "-c", "exec java -Xmx${JAVA_HEAP:-256m} -jar hyperflow-demo.jar ${PORT:-8080} data/hyperflow web-demo"]
