---
id: deployment
title: Deployment Guide
sidebar_label: Deployment
sidebar_position: 5
---

# Deployment Guide

This guide covers deploying Brix applications to production environments.

## Build for Production

### Backend Build

```bash
# Build all modules
mvn clean package -Pprod -DskipTests

# Build produces:
# enterprise-host/target/enterprise-host-3.0.0.jar
```

### Frontend Build

```bash
# Install dependencies
pnpm install

# Build all packages
pnpm build

# Build produces optimized bundles in dist/ folders
```

### Combined Build

```bash
# Full build script
./scripts/build-production.sh

# Or manually:
mvn clean package -Pprod
pnpm build
```

## Docker Deployment

### Dockerfile

```dockerfile
# Dockerfile
FROM eclipse-temurin:17-jre-alpine

LABEL maintainer="Brix Team <team@brix.dev>"
LABEL description="Brix Enterprise Application"

# Create non-root user
RUN addgroup -S brix && adduser -S brix -G brix
USER brix

WORKDIR /app

# Copy application JAR
COPY --chown=brix:brix enterprise-host/target/enterprise-host-*.jar app.jar

# Copy frontend assets (served by Spring Boot)
COPY --chown=brix:brix packages/@brix/enterprise-host/web/dist static/

# Health check
HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
    CMD wget --quiet --tries=1 --spider http://localhost:8080/actuator/health || exit 1

# Expose port
EXPOSE 8080

# JVM options
ENV JAVA_OPTS="-Xms256m -Xmx512m -XX:+UseG1GC -XX:+UseStringDeduplication"

# Run application
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
```

### Docker Compose

```yaml
# docker-compose.yml
version: "3.9"

services:
  app:
    build: .
    ports:
      - "127.0.0.1:8080:8080" # for a proxy on this machine, see "Behind a Proxy"
    environment:
      - SPRING_PROFILES_ACTIVE=prod
      - DATABASE_URL=jdbc:postgresql://db:5432/brix
      - DATABASE_USERNAME=${DB_USERNAME}
      - DATABASE_PASSWORD=${DB_PASSWORD}
      - REDIS_HOST=redis
      - KAFKA_BOOTSTRAP_SERVERS=kafka:9092
    depends_on:
      db:
        condition: service_healthy
      redis:
        condition: service_started
      kafka:
        condition: service_started
    healthcheck:
      test: ["CMD", "wget", "--quiet", "--spider", "http://localhost:8080/actuator/health"]
      interval: 30s
      timeout: 10s
      retries: 3

  db:
    image: postgres:15-alpine
    environment:
      - POSTGRES_DB=brix
      - POSTGRES_USER=${DB_USERNAME}
      - POSTGRES_PASSWORD=${DB_PASSWORD}
    volumes:
      - postgres_data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${DB_USERNAME}"]
      interval: 10s
      timeout: 5s
      retries: 5

  redis:
    image: redis:7-alpine
    command: redis-server --appendonly yes
    volumes:
      - redis_data:/data

  kafka:
    image: confluentinc/cp-kafka:7.5.0
    environment:
      - KAFKA_BROKER_ID=1
      - KAFKA_ZOOKEEPER_CONNECT=zookeeper:2181
      - KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://kafka:9092
      - KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1
    depends_on:
      - zookeeper

  zookeeper:
    image: confluentinc/cp-zookeeper:7.5.0
    environment:
      - ZOOKEEPER_CLIENT_PORT=2181

volumes:
  postgres_data:
  redis_data:
```

### Build and Run

```bash
# Build image
docker build -t brix-app:latest .

# Run with compose
docker-compose up -d

# View logs
docker-compose logs -f app

# Scale
docker-compose up -d --scale app=3
```

## Kubernetes Deployment

### Deployment Manifest

```yaml
# k8s/deployment.yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: brix-app
  labels:
    app: brix
spec:
  replicas: 3
  selector:
    matchLabels:
      app: brix
  template:
    metadata:
      labels:
        app: brix
    spec:
      containers:
        - name: brix
          image: brix-app:latest
          ports:
            - containerPort: 8080
          env:
            - name: SPRING_PROFILES_ACTIVE
              value: "prod"
            - name: DATABASE_URL
              valueFrom:
                secretKeyRef:
                  name: brix-secrets
                  key: database-url
            - name: DATABASE_USERNAME
              valueFrom:
                secretKeyRef:
                  name: brix-secrets
                  key: database-username
            - name: DATABASE_PASSWORD
              valueFrom:
                secretKeyRef:
                  name: brix-secrets
                  key: database-password
          resources:
            requests:
              memory: "512Mi"
              cpu: "250m"
            limits:
              memory: "1Gi"
              cpu: "1000m"
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: 8080
            initialDelaySeconds: 30
            periodSeconds: 10
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: 8080
            initialDelaySeconds: 10
            periodSeconds: 5
```

### Service

```yaml
# k8s/service.yaml
apiVersion: v1
kind: Service
metadata:
  name: brix-service
spec:
  selector:
    app: brix
  ports:
    - protocol: TCP
      port: 80
      targetPort: 8080
  type: ClusterIP
```

### Ingress

```yaml
# k8s/ingress.yaml
apiVersion: networking.k8s.io/v1
kind: Ingress
metadata:
  name: brix-ingress
  annotations:
    nginx.ingress.kubernetes.io/rewrite-target: /
    cert-manager.io/cluster-issuer: letsencrypt-prod
spec:
  tls:
    - hosts:
        - app.brix.dev
      secretName: brix-tls
  rules:
    - host: app.brix.dev
      http:
        paths:
          - path: /
            pathType: Prefix
            backend:
              service:
                name: brix-service
                port:
                  number: 80
```

### Deploy

```bash
# Create namespace
kubectl create namespace brix

# Apply secrets
kubectl apply -f k8s/secrets.yaml -n brix

# Deploy
kubectl apply -f k8s/ -n brix

# Check status
kubectl get pods -n brix
kubectl logs -f deployment/brix-app -n brix
```

## Environment Configuration

### Application Properties

```yaml
# application-prod.yml
spring:
  profiles:
    active: prod
  
  datasource:
    url: ${DATABASE_URL}
    username: ${DATABASE_USERNAME}
    password: ${DATABASE_PASSWORD}
    hikari:
      maximum-pool-size: 20
      minimum-idle: 5
      idle-timeout: 300000

  jpa:
    open-in-view: false   # with the persistence adapter the host does not start without it

brix:
  adapters:
    cache:
      type: redis
      redis:
        host: ${REDIS_HOST:localhost}
        port: ${REDIS_PORT:6379}
        password: ${REDIS_PASSWORD:}
        database: 0
        timeout: 2000
    
    event-bus:
      type: kafka
      kafka:
        bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS}
        consumer:
          group-id: ${KAFKA_GROUP_ID:brix-app}
          auto-offset-reset: earliest
        producer:
          acks: all
          retries: 3
    
    file-storage:
      type: s3
      s3:
        region: ${AWS_REGION:us-east-1}
        bucket: ${S3_BUCKET}
        access-key: ${AWS_ACCESS_KEY_ID}
        secret-key: ${AWS_SECRET_ACCESS_KEY}

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  endpoint:
    health:
      show-details: when_authorized
      probes:
        enabled: true
  metrics:
    export:
      prometheus:
        enabled: true
```

### A Host That Is Lost

A host that loses its network or its power closes nothing, and PostgreSQL cannot tell it from a quiet one. It would keep
the host's transactions open, with every row they have locked, until TCP gives the connections up: more than two hours
with the defaults of Linux. The other hosts could not change those rows in the meantime.

Each new connection of the host's pool therefore asks PostgreSQL (12 or later) to check on it:

```sql
SET tcp_keepalives_idle = 10; SET tcp_keepalives_interval = 5; SET tcp_keepalives_count = 3; SET tcp_user_timeout = 25000
```

A lost host's rows are then free after about half a minute. A long statement, transaction or migration ends nothing,
because the host's kernel answers the checks while the host is busy. A host that is there loses a connection only when it
stops reading an answer for 25 seconds, as when the JVM stands still that long in the middle of a large result. There is
nothing to set. Your own `spring.datasource.hikari.connection-init-sql` runs after these settings, so it can change them.
Where a pooler such as PgBouncer stands between the host and the database, set the same there: PostgreSQL then sees the
pooler, not the host.

### A Slow Caller

Every request keeps one of the host's request threads, 200 by default, while the host reads its body. The host waits for
a body 30 s in all, forms sent with `POST` and multipart bodies, which the servlet container reads itself, included,
and drops what a call left of one only while that time lasts (see
[Host settings](endpoints.md#host-settings-and-meters)); a body sent in chunks can keep a thread longer. The management
port has no such limits. A large upload over a slow link has to come within that time too, unless the proxy in front
of the host receives it whole first, as below, or the host sets `brix.runtime-shell.request-body-timeout` longer.
These limits keep one slow caller from keeping a thread for long, not many slow callers from keeping all of them.

So have the proxy in front of the host receive the whole body of a request before it passes the request on, with a
limit on its size and on the time it takes to come. A proxy that handles many connections on a few threads, as nginx,
Caddy and HAProxy do, holds a slow caller at little cost, and the host gets the body at once:

- nginx does so by default (`proxy_request_buffering on`); `client_max_body_size`, 1 MiB by default, limits the size,
  and `client_body_timeout` each wait for the next bytes.
- Caddy: `request_buffers` in `reverse_proxy`, at least as large as the host's limit, and `read_body` in the server's
  `timeouts`.
- HAProxy: `option http-buffer-request` with `timeout http-request`; it waits for a body only until its buffer,
  `tune.bufsize`, is full.

Keep the management port off the network that callers reach.

### Behind a Proxy

The host limits requests and failed logins per caller, and login records and audits name the caller. It goes by the
address that connected. Behind a proxy that is the proxy's for everybody: then one caller can use up the limit of all,
and five wrong passwords keep everybody out of that account at the hosted login. So name your proxies, which have the
host read the caller's address from the header they send:

```yaml
brix:
  runtime-shell:
    trusted-proxies: 10.1.2.10, 10.1.3.0/24   # IP addresses, or ranges of them
```

- The default is empty: the host takes nobody's word. When a call that came through no named proxy has an
  `X-Forwarded-For`, the host logs `event=request.forwarded_for_ignored` once, with the address it came from. If that is
  your proxy, add it.
- Name the proxies, never the network your callers are on: whoever the host trusts can be any caller it likes. With
  several proxies in a row, name each of them; the caller is the last address in `X-Forwarded-For` that is none of them.
- Caddy and the nginx ingress controller drop what a proxy in front of them wrote, so that all its callers count as one,
  until you name that proxy to them. For Caddy that is `trusted_proxies`. The ingress controller needs two settings,
  `use-forwarded-headers: "true"` and the proxy's address in `proxy-real-ip-cidr`: without the second it trusts
  everybody, and every caller chooses its address.
- Each proxy writes `X-Forwarded-For` itself, with the address it got the call from at the end. A proxy that passes
  the header on as it came lets every caller choose its address. The proxy your callers connect to writes
  `X-Forwarded-Proto` too, and the others pass that on: the host takes the scheme the caller used from it. nginx:
  `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;` and `proxy_set_header X-Forwarded-Proto $scheme;`.
  Caddy does both by default. HAProxy: `option forwardfor` and
  `http-request set-header X-Forwarded-Proto https if { ssl_fc }`.
- A proxy that writes a port behind the address makes its callers count as one; the host logs
  `event=request.forwarded_for_unreadable` once.
- With `https` as the scheme, the login pages send `Strict-Transport-Security`: for a year browsers then use nothing but
  HTTPS for the host's name and every name below it.
- For a host in a container, a proxy on the same machine has the address of the container network's gateway. So has
  every other program there and, where Docker publishes the port on IPv6 too, everybody who comes in that way. Publish
  the port as `127.0.0.1:8080:8080`, so that only that machine reaches it; with a Docker older than 28.0.0 machines on
  the same network segment can, too.
- On Kubernetes name the addresses of the ingress controller's pods. Where other pods share that range, keep them from
  the host with a network policy.
- A host that sets Spring Boot's own settings for this, `server.forward-headers-strategy` other than `none` or
  `server.tomcat.remoteip.*-header`, does not start: they trust every private address, or everybody.

The limits per caller count everybody who shares one address, and over IPv6 everybody in one /64 network, which a single
line has to itself. Where all staff of a site reach the host that way, raise the limit of 300 requests a minute on the
login pages and the identity protocol (`brix.identity-provider.login.max-requests-per-source-per-minute`): one login
takes about 10.

The hosted login also limits failures. They count for 15 minutes from the first attempt; to change that, set
`brix.identity-provider.login.throttle-window` with its unit, such as `30m`. A host with less than a minute does not
start.

| Setting under `brix.identity-provider.login` | Default | What it limits |
|---|---|---|
| `max-failures-per-account-and-source` | 5 | Wrong passwords and codes of one caller for one account. Other callers can still sign in to it. Also the wrong codes for one account setup link. |
| `max-code-failures-per-identity` | 10 | Wrong codes for one account from all callers together. Then nobody signs in to that account on the hosted login until the time is over. |

Only who knows the password is asked for a code. So when the host logs `event=identity.login.codes_exhausted` (logger
`brix.identity.audit`), either the person's phone shows the wrong time, or somebody else knows the password. `source=`
is the address the last code came from; when it is not the person's, keep it out at your proxy. Brix has no page yet
that changes a password.

In the same time one caller opens at most 20 account setup links and 20 invitations, all callers together open one link
at most 20 times, and one person chooses a tenant at most 10 times. All callers together begin at most 20 logins with
the right password of one account. When they have, the host logs `event=identity.login.logins_exhausted`: a program signs
in with that account, or, again, somebody else knows the password. Each host counts for itself, in memory.

### Environment Variables

| Variable | Description | Required |
|----------|-------------|----------|
| `DATABASE_URL` | JDBC connection URL | Yes |
| `DATABASE_USERNAME` | Database user | Yes |
| `DATABASE_PASSWORD` | Database password | Yes |
| `REDIS_HOST` | Redis hostname | Yes |
| `REDIS_PASSWORD` | Redis password | No |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers | Yes |
| `AWS_ACCESS_KEY_ID` | AWS access key | If using S3 |
| `AWS_SECRET_ACCESS_KEY` | AWS secret key | If using S3 |

## CI/CD Pipeline

### GitHub Actions

```yaml
# .github/workflows/deploy.yml
name: Deploy

on:
  push:
    branches: [main]
    tags: ['v*']

env:
  REGISTRY: ghcr.io
  IMAGE_NAME: ${{ github.repository }}

jobs:
  build:
    runs-on: ubuntu-latest
    outputs:
      version: ${{ steps.version.outputs.version }}
    
    steps:
      - uses: actions/checkout@v4
      
      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'
          cache: 'maven'
      
      - name: Set up pnpm
        uses: pnpm/action-setup@v2
        with:
          version: 8
      
      - name: Set up Node.js
        uses: actions/setup-node@v4
        with:
          node-version: '20'
          cache: 'pnpm'
      
      - name: Get version
        id: version
        run: |
          if [[ "${{ github.ref }}" == refs/tags/v* ]]; then
            echo "version=${GITHUB_REF#refs/tags/v}" >> $GITHUB_OUTPUT
          else
            echo "version=latest" >> $GITHUB_OUTPUT
          fi
      
      - name: Build backend
        run: mvn clean package -Pprod -DskipTests
      
      - name: Build frontend
        run: |
          pnpm install
          pnpm build
      
      - name: Log in to registry
        uses: docker/login-action@v3
        with:
          registry: ${{ env.REGISTRY }}
          username: ${{ github.actor }}
          password: ${{ secrets.GITHUB_TOKEN }}
      
      - name: Build and push image
        uses: docker/build-push-action@v5
        with:
          context: .
          push: true
          tags: |
            ${{ env.REGISTRY }}/${{ env.IMAGE_NAME }}:${{ steps.version.outputs.version }}
            ${{ env.REGISTRY }}/${{ env.IMAGE_NAME }}:latest
  
  deploy:
    needs: build
    runs-on: ubuntu-latest
    environment: production
    
    steps:
      - uses: actions/checkout@v4
      
      - name: Set up kubectl
        uses: azure/setup-kubectl@v3
      
      - name: Configure kubeconfig
        run: |
          echo "${{ secrets.KUBE_CONFIG }}" | base64 -d > kubeconfig
          export KUBECONFIG=kubeconfig
      
      - name: Deploy to Kubernetes
        run: |
          kubectl set image deployment/brix-app \
            brix=${{ env.REGISTRY }}/${{ env.IMAGE_NAME }}:${{ needs.build.outputs.version }} \
            -n brix
          kubectl rollout status deployment/brix-app -n brix
```

## Monitoring

### Prometheus Metrics

```yaml
# prometheus.yml
scrape_configs:
  - job_name: 'brix-app'
    metrics_path: '/actuator/prometheus'
    static_configs:
      - targets: ['brix-app:8080']
```

### A Plugin the Host Leaves Out

A host that names a plugin under `brix.runtime-shell.required-plugins` does not start without it. Any other plugin that
cannot start is left out: it does not support the host's runtime, it declares
[events or commands](../concepts/event-model.md#transports) on a host without a relay, a command it requires has no
provider, or its own start fails. (A [migration](./backend-development.md#migrations) that fails stops the host,
whichever plugin it belongs to.) The host then runs as if the plugin were not installed:

- It serves none of the plugin's endpoints, queries, commands and tasks. A plugin that requires one of its queries or
  commands is left out too, or stops the host when the host requires it.
- It takes no messages for the plugin. They wait in Kafka for a host that runs it, at most as long as the topics keep
  them (7 days by default); one that is gone there can be [republished](./events-and-commands.md#operating) from its
  publisher's outbox for 14 days, except a BEST_EFFORT event, which no outbox holds. A subscription that has run on no
  host yet is a new one: it starts with what is published from its first start on.
- Other plugins on this host cannot send it a command: they get `command.provider_missing`.
- What the plugin published before is still sent and delivered, unless the host has no relay, and senders still read
  what became of the commands it took. If a plugin that runs declares the same event or command type, that one counts
  as its publisher or owner.
- What is parked for the plugin is not listed on this host: a parked command reads as `QUEUED` here. Look, replay and
  discard on a host that runs the plugin, or once this one does.

Nothing else tells you, and the plugin does not come back by itself: the host has to be restarted once the cause is
gone. So alert on the gauge `brix_module_loaded{module}`, which is 0 for a plugin that was left out and 1 for every
module the host runs. That host's log gives the reason in `event=module.not_loaded`. A plugin you do not want on a host
does not belong on its class path.

An optional platform operational module that fails is left out in the same way, but one that does not support the host's
runtime stops the host. An operational module that requires an internal contract of a plugin that was left out fails too.
The contracts of a plugin that fails only in its own start stay bound, though: name every plugin that provides internal
contracts under `required-plugins`.

### Grafana Dashboard

Import dashboard ID `17175` for Spring Boot metrics or create custom:

```json
{
  "dashboard": {
    "title": "Brix Application",
    "panels": [
      {
        "title": "Request Rate",
        "type": "graph",
        "targets": [{
          "expr": "rate(http_server_requests_seconds_count[5m])"
        }]
      },
      {
        "title": "Error Rate",
        "type": "graph",
        "targets": [{
          "expr": "rate(http_server_requests_seconds_count{status=~\"5..\"}[5m])"
        }]
      },
      {
        "title": "Response Time P99",
        "type": "graph",
        "targets": [{
          "expr": "histogram_quantile(0.99, rate(http_server_requests_seconds_bucket[5m]))"
        }]
      }
    ]
  }
}
```

### Logging

Configure structured logging:

```yaml
# application-prod.yml
logging:
  pattern:
    console: '{"timestamp":"%d","level":"%p","service":"brix","trace":"%X{traceId}","span":"%X{spanId}","message":"%m"}%n'
  level:
    root: WARN
    io.brix: INFO
    com.example: INFO
```

The host logs no line for each call: the meter `brix.endpoint.calls` counts them, with their outcome and time, and the
OpenTelemetry adapter has a span for each ([Endpoints](endpoints.md#traces)). For a line per call have Tomcat write its
access log with `server.tomcat.accesslog.enabled: true`. Behind a proxy also set
`server.tomcat.accesslog.request-attributes-enabled: true`; without it the log has the proxy's address for every
caller.

## Security Checklist

- [ ] **HTTPS only** - Configure TLS termination
- [ ] **Whole requests** - The proxy receives a body before it passes the request on ([A Slow Caller](#a-slow-caller))
- [ ] **Callers' addresses** - The host names its proxies, and only they reach its port ([Behind a Proxy](#behind-a-proxy))
- [ ] **Secrets management** - Use Kubernetes Secrets or Vault
- [ ] **Network policies** - Restrict pod-to-pod communication
- [ ] **Image scanning** - Scan for vulnerabilities
- [ ] **Non-root user** - Run containers as non-root
- [ ] **Resource limits** - Set CPU/memory limits
- [ ] **Pod security** - Enable pod security standards
- [ ] **Audit logging** - Enable Kubernetes audit logs

## Scaling

### Horizontal Pod Autoscaler

```yaml
# k8s/hpa.yaml
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: brix-hpa
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: brix-app
  minReplicas: 2
  maxReplicas: 10
  metrics:
    - type: Resource
      resource:
        name: cpu
        target:
          type: Utilization
          averageUtilization: 70
    - type: Resource
      resource:
        name: memory
        target:
          type: Utilization
          averageUtilization: 80
```

## Troubleshooting

### Check Application Health

```bash
# Kubernetes
kubectl exec -it deployment/brix-app -n brix -- wget -qO- http://localhost:8080/actuator/health

# Docker
docker exec brix-app wget -qO- http://localhost:8080/actuator/health
```

### View Logs

```bash
# Kubernetes
kubectl logs -f deployment/brix-app -n brix --tail=100

# Docker
docker logs -f brix-app --tail=100
```

### Debug Container

```bash
# Kubernetes
kubectl exec -it deployment/brix-app -n brix -- /bin/sh

# Docker
docker exec -it brix-app /bin/sh
```

## Next Steps

- [Architecture Guard](./architecture-guard) - Enforce architecture
- [Testing Guide](./testing) - Ensure quality
- [FAQ](../faq) - Common questions
