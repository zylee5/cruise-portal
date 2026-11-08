FROM node:24-bookworm-slim AS assets
WORKDIR /docs
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts

FROM nginx:stable-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui-bundle.js /usr/share/nginx/html/docs/
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui.css /usr/share/nginx/html/docs/
COPY index.html initializer.js /usr/share/nginx/html/docs/
# The passenger portal proxies its /docs/ path to /passenger-docs/. The page text and API differ; the assets are the same.
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui-bundle.js /usr/share/nginx/html/passenger-docs/
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui.css /usr/share/nginx/html/passenger-docs/
COPY passenger/index.html initializer.js /usr/share/nginx/html/passenger-docs/
EXPOSE 8080
