FROM node:24-bookworm-slim@sha256:f3690d9da7fcdea20facb2f14f08cbd0f6e442164d8b4bae44f11e850597b48f AS source
ARG APP
WORKDIR /app
COPY ${APP}/package.json ${APP}/package-lock.json ./
RUN npm ci
COPY ${APP}/ ./

FROM source AS test
CMD ["npm", "test"]

FROM source AS build
RUN npm run build

FROM nginx:stable-alpine@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3 AS runtime
RUN apk upgrade --no-cache
COPY nginx/runtime.conf /etc/nginx/conf.d/default.conf
COPY nginx/security-headers.inc /etc/nginx/conf.d/security-headers.inc
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080

# Demo server only (F-10 contract Decision 3, SEC-10): portal-specific demo nginx configuration, with no /docs route.
FROM nginx:stable-alpine@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3 AS demo-runtime
ARG APP
RUN apk upgrade --no-cache
COPY nginx/demo/${APP}.conf /etc/nginx/conf.d/default.conf
COPY nginx/demo/proxy-headers.inc /etc/nginx/conf.d/demo-proxy-headers.inc
COPY nginx/security-headers.inc /etc/nginx/conf.d/security-headers.inc
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
