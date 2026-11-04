FROM node:24-bookworm-slim AS assets
WORKDIR /docs
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts

FROM nginx:stable-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui-bundle.js /usr/share/nginx/html/docs/
COPY --from=assets /docs/node_modules/swagger-ui-dist/swagger-ui.css /usr/share/nginx/html/docs/
COPY index.html initializer.js /usr/share/nginx/html/docs/
EXPOSE 8080
