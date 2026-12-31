FROM maven:3.10.3-eclipse-temurin-21 AS client
WORKDIR /src/server
COPY api /src/api
COPY server/pom.xml .
RUN mvn -B openapi-generator:generate@web

FROM node:22.22.2-alpine AS build
WORKDIR /src
COPY web-staff/package*.json .
RUN npm ci
COPY web-staff .
COPY --from=client /src/web-staff/src/generated src/generated
RUN npm --ignore-scripts run build

FROM nginx:1.30.2-alpine
COPY web-staff/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
