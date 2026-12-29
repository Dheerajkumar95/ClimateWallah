# ClimateWallah Java foundation

Section 06 adds an isolated Maven reactor. The existing FastAPI process remains the only production backend. No database, broker, live credentials, UI switch or Nginx change is needed.

* `platform-web` provides explicit Spring MVC configuration, safe request IDs, logging context cleanup and a shared error envelope. IDs are for correlation only.
* `certification-service` is the first executable Spring Boot module. It has no business or persistence endpoints yet. Health reports process state only.

## Verify from the repository root

Use a full JDK 21, Maven 3.9.x, Bash and curl.

```sh
mvn -B -ntp -f backend-java/pom.xml clean verify
bash backend-java/smoke.sh
```

The smoke test starts the packaged JAR on a random loopback port and stops it on exit. The Java integration suite also uses a random port and a test-only request handler.

## Run separately for local development

```sh
java -jar backend-java/certification-service/target/certification-service-0.1.0-SNAPSHOT.jar
```

In another terminal:

```sh
curl -i http://127.0.0.1:18083/api/health
curl -i http://127.0.0.1:18083/actuator/health/liveness
curl -i http://127.0.0.1:18083/actuator/health/readiness
```

The first endpoint keeps the existing status and UTC time contract. An optional X-Request-Id containing 1–64 letters, numbers, dots, underscores or hyphens is echoed. Invalid values receive a generated UUID. To change the local port, set SERVER_PORT. Keep the listener private. This is not the gateway or the authentication service.
