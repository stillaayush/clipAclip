FROM maven:3.9-eclipse-temurin-17 AS api-build
WORKDIR /workspace
COPY api ./api
RUN mvn -f api/pom.xml --batch-mode package -DskipTests

FROM python:3.11-slim
ENV HOME=/home/clipaclip \
    PYTHONUNBUFFERED=1
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg openjdk-17-jre-headless fonts-liberation libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --home-dir /home/clipaclip --shell /usr/sbin/nologin clipaclip
COPY worker ./worker
RUN python -m venv .venv \
    && .venv/bin/pip install --no-cache-dir -r worker/requirements.txt \
    && mkdir -p /app/uploads \
    && chown -R clipaclip:clipaclip /app /home/clipaclip
COPY --from=api-build /workspace/api/target/clipaclip-api-*.jar /app/app.jar
EXPOSE 8080
USER clipaclip
CMD ["java", "-jar", "/app/app.jar"]
