# The React application and the routing of its requests. The pages find the API at their own address, so that the same image
# serves the test server and later the live site.
FROM node:22-slim AS build
WORKDIR /src
COPY frontend/package.json frontend/package-lock.json deploy/docker/trim.mjs ./
# An editor plugin of the former hosting platform is loaded from that platform. The website never uses it.
RUN --mount=type=cache,target=/root/.npm --mount=type=secret,id=ca,target=/run/ca.crt \
    if [ -s /run/ca.crt ]; then export NODE_EXTRA_CA_CERTS=/run/ca.crt; fi; \
    node trim.mjs && npm ci --legacy-peer-deps --ignore-scripts --no-audit --no-fund
COPY frontend .
RUN node /src/trim.mjs
ARG REACT_APP_FILE_EDITING=true
ARG REACT_APP_PROFESSIONAL_KYC=true
ENV REACT_APP_FILE_EDITING=$REACT_APP_FILE_EDITING REACT_APP_PROFESSIONAL_KYC=$REACT_APP_PROFESSIONAL_KYC CI=true GENERATE_SOURCEMAP=false
RUN npm run build
ARG CW_COMMIT=unknown
RUN printf '{"commit":"%s"}\n' "$CW_COMMIT" > build/release.json

FROM nginx:1.28-alpine
COPY deploy/docker/nginx.conf deploy/docker/routes.conf /etc/nginx/
RUN rm -rf /usr/share/nginx/html/* /etc/nginx/conf.d
COPY --from=build /src/build /usr/share/nginx/html
USER 101
ARG CW_COMMIT=unknown
LABEL org.opencontainers.image.revision=$CW_COMMIT
