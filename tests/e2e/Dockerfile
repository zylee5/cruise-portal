FROM mcr.microsoft.com/playwright:v1.64.1-noble
WORKDIR /tests
COPY package.json package-lock.json ./
RUN npm ci
COPY playwright.config.ts smoke.spec.ts ./
CMD ["npm", "test"]
