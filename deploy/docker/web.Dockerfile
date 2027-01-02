# The web container and the three React applications. They find the API at their own address, so that one build serves the
# test server and later the live site.
#   target "web"    Nginx with the routing of all requests. It holds no pages
#   target "apps"   files only: one release each of the site, the portal and the administration, for deploy/frontends.sh
FROM node:22-slim AS build
WORKDIR /src
COPY frontend/package.json frontend/package-lock.json deploy/docker/trim.mjs ./
# An editor plugin of the former hosting platform is loaded from that platform. The website never uses it.
RUN --mount=type=cache,target=/root/.npm --mount=type=secret,id=ca,target=/run/ca.crt \
    if [ -s /run/ca.crt ]; then export NODE_EXTRA_CA_CERTS=/run/ca.crt; fi; \
    node trim.mjs && npm ci --legacy-peer-deps --ignore-scripts --no-audit --no-fund
COPY frontend .
RUN node /src/trim.mjs && npm run typecheck
ARG REACT_APP_FILE_EDITING=true
ARG REACT_APP_PROFESSIONAL_KYC=true
ARG CW_COMMIT
ENV REACT_APP_FILE_EDITING=$REACT_APP_FILE_EDITING REACT_APP_PROFESSIONAL_KYC=$REACT_APP_PROFESSIONAL_KYC CW_COMMIT=$CW_COMMIT CI=true
RUN node scripts/build-apps.cjs

FROM scratch AS apps
COPY --from=build /src/build-apps /

FROM nginx:1.28-alpine AS web
COPY deploy/docker/nginx.conf deploy/docker/routes.conf deploy/nginx-frontends.conf /etc/nginx/
RUN rm -rf /usr/share/nginx/html/* /etc/nginx/conf.d
USER 101
ARG CW_COMMIT=unknown
LABEL org.opencontainers.image.revision=$CW_COMMIT
