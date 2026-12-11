# Build the static bundle with Node 24, then serve it with nginx.
# Build context is the repository root (see deploy/fin/docker-compose.yml).
FROM node:24-alpine AS build

WORKDIR /app

COPY apps/fin-web/package.json apps/fin-web/package-lock.json ./
RUN npm ci

COPY apps/fin-web/ ./
RUN npm run build

FROM nginx:alpine

COPY apps/fin-web/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
