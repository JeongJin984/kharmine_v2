# syntax=docker/dockerfile:1
FROM node:24.24.0-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:1.30.9-alpine AS web
# 공식 이미지가 다시 나오기 전에 배포판이 낸 보안 수정(busybox, zlib)을 받는다 (docs/dependencies.md).
RUN apk upgrade --no-cache
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
