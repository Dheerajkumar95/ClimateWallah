# One image for all Java services and the migration tool, so that every part of a release comes from the same commit.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/java/pom.xml backend/java/pom.xml
COPY backend/java backend/java
# The energy service packs the workbook template of the Python engine. Maven does not complain when it is missing.
COPY backend/python/app/energy/template.xlsx backend/python/app/energy/template.xlsx
# -U asks again for a file that an earlier attempt could not get. The two secrets are for a network with its own proxy and certificate. Normal builds do not need them.
RUN --mount=type=cache,target=/root/.m2 --mount=type=secret,id=maven,target=/run/maven.xml --mount=type=secret,id=trust,target=/run/trust.jks \
    if [ -s /run/trust.jks ]; then export MAVEN_OPTS="-Djavax.net.ssl.trustStore=/run/trust.jks"; fi; \
    if [ -s /run/maven.xml ]; then set -- -s /run/maven.xml; fi; \
    mvn -B -ntp -q -U "$@" -f backend/java/pom.xml package -DskipTests \
 && mkdir /app && for name in identity-service public-service certification-service energy-service payments-service insights-service mongo-migration; do \
      cp backend/java/$name/target/$name-*-SNAPSHOT.jar /app/$name.jar || exit 1; done \
 && jar tf /app/energy-service.jar | grep -q template.xlsx

FROM eclipse-temurin:21-jre-noble
# The PDF writer needs freetype and fontconfig. They are part of this base image, and the check keeps it so.
RUN dpkg -s libfreetype6 fontconfig > /dev/null && useradd --system --uid 10001 --no-create-home climatewallah
COPY --from=build /app /app
USER 10001
ENV JAVA_TOOL_OPTIONS="-XX:+ExitOnOutOfMemoryError -Djava.io.tmpdir=/tmp"
ENTRYPOINT ["sh", "-c", "name=$1; shift; exec java ${CW_JAVA_OPTIONS:-} -jar /app/$name.jar \"$@\"", "service"]
ARG CW_COMMIT=unknown
LABEL org.opencontainers.image.revision=$CW_COMMIT
