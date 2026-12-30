FROM node:20-alpine
RUN apk add --no-cache sqlite

WORKDIR /app
COPY server /app/server
COPY lx-src /app/lx-src
COPY web /app/web

ENV NODE_ENV=production
ENV PORT=19020
EXPOSE 19020

CMD ["node", "server/index.mjs"]
