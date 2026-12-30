# ClimateWallah Java foundation

Sections 06–07 use an isolated Java 21 Maven reactor. The existing FastAPI process remains the only production backend. No database, broker, live credentials, UI switch or Nginx change is needed.

* `platform-web` provides explicit Spring MVC configuration, safe request IDs, logging context cleanup and a shared error envelope. IDs are for correlation only.
* `certification-service` is the first executable Spring Boot module. It has no business or persistence endpoints yet. Health reports process state only.
* `gateway` is a separate Spring Cloud Gateway WebFlux application. It does not import the shared servlet module.

## Verify from the repository root

Use a full JDK 21, Maven 3.9.x, Bash and curl.

```sh
mvn -B -ntp -f backend-java/pom.xml clean verify
bash backend-java/smoke.sh
```

The smoke test runs both packaged JARs on random loopback ports, checks the routed health response and the stopped-upstream case, then shuts down the processes. The Java integration suite also uses a random port and a test-only request handler.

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

## Gateway (Section 07)

Leave the certification process running. Start the second application in another terminal:

```sh
java -jar backend-java/gateway/target/gateway-0.1.0-SNAPSHOT.jar
```

```sh
curl -i -H 'X-Request-Id: cw-demo' http://127.0.0.1:18080/api/health
curl -i http://127.0.0.1:18080/actuator/health/readiness
```

| GET path | Destination |
| --- | --- |
| /api/health | Certification service (`CW_CERTIFICATION_URL`, default http://127.0.0.1:18083) |
| /api/public/about and /api/public/services | Existing FastAPI public reads, enabled only with `CW_LEGACY_URL` |
| /actuator/health, /actuator/health/liveness, /actuator/health/readiness | Local gateway process only |

Configure origins as trusted HTTP(S) scheme, host and optional port. Point them at internal listeners, never back at the edge. To try a local FastAPI instance on port 8000, set `CW_LEGACY_URL=http://127.0.0.1:8000` when launching only the gateway. Do not point production traffic at this preview.

Only exact registered GET paths are proxied. Other business routes, protected requests and writes stay outside the gateway for now. The edge sends a JSON accept header and a validated request ID, drops incoming credentials and user assertions, and strips response cookies. Normal upstream HTTP statuses pass through. An unreachable local service returns 502 and a response timeout returns 504. The fixed connection pool uses a 1 s acquisition limit, 1 s connect limit and 3 s response timeout. The gateway never redirects a failed certification request to FastAPI.

Integration tests run against independent local HTTP fixtures. The packaged smoke test runs with the optional legacy routes disabled. Authentication, message delivery and production cutover are separate migration steps.
