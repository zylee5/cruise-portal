FROM node@sha256:c86ecead9e55a5210ac1727de38a4ca840bf03dcaf34dc9749addbf383b1920c
WORKDIR /tools
COPY package.json package-lock.json ./
RUN npm ci
COPY eslint.config.mjs ./
WORKDIR /repo
ENTRYPOINT ["node", "/tools/node_modules/eslint/bin/eslint.js", "--config", "/tools/eslint.config.mjs"]
