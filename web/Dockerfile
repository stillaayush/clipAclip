FROM node:20-alpine
WORKDIR /app
ENV API_BASE_URL=http://api:8080
COPY package*.json ./
RUN npm ci
COPY . .
RUN npm run build \
    && chown -R node:node /app
ENV NODE_ENV=production
EXPOSE 3000
USER node
CMD ["npm", "run", "start"]
