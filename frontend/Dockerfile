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
# 뜰 때 ${TRUSTED_PROXY}를 채워 conf.d/default.conf로 만든다. 앞단 프록시가 없으면 아무 주소도 믿지 않는다.
ENV TRUSTED_PROXY=127.0.0.1
COPY nginx.conf /etc/nginx/templates/default.conf.template
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
