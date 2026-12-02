FROM node:24-bookworm-slim@sha256:f3690d9da7fcdea20facb2f14f08cbd0f6e442164d8b4bae44f11e850597b48f AS assets
WORKDIR /docs
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts

FROM nginx:stable-alpine@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui-bundle.js /usr/share/nginx/html/docs/
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui.css /usr/share/nginx/html/docs/
COPY index.html initializer.js /usr/share/nginx/html/docs/
# The passenger portal proxies its /docs/ path to /passenger-docs/. The page text and API differ; the assets are the same.
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui-bundle.js /usr/share/nginx/html/passenger-docs/
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui.css /usr/share/nginx/html/passenger-docs/
COPY passenger/index.html initializer.js /usr/share/nginx/html/passenger-docs/
EXPOSE 8080
