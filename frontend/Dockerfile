FROM node:24-bookworm-slim AS source
ARG APP
WORKDIR /app
COPY ${APP}/package.json ${APP}/package-lock.json ./
RUN npm ci
COPY ${APP}/ ./

FROM source AS test
CMD ["npm", "test"]

FROM source AS build
RUN npm run build

FROM nginx:stable-alpine AS runtime
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080

# Cloud only (F-10 contract, Decision 3): the cloud nginx configuration, with no /docs route.
FROM nginx:stable-alpine AS cloud-runtime
COPY cloud-nginx.conf /etc/nginx/conf.d/default.conf
COPY cloud-proxy-headers.inc /etc/nginx/conf.d/cloud-proxy-headers.inc
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
