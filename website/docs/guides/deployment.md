---
id: deployment
title: Deployment Guide
sidebar_label: Deployment
sidebar_position: 5
---

# Deployment Guide

This guide covers running a host in production. [Host Assembly](../concepts/host-assembly.md) says what a host is made
of and which settings every host needs; the examples here go on from its `application.yml`.

## Build

```bash
# In the host's project: one runnable JAR with the runtime, the adapters and the plugins
mvn clean package
```

Spring Boot's Maven plugin makes the JAR (`spring-boot-maven-plugin`, goal `repackage`). A new version of a plugin is a
new build of the host; nothing is installed into a host that runs.

The web pages are a build of their own: `pnpm build` makes static files of them. Serve those under the host's address,
from the proxy in front of it for example, because the login's session cookies belong to one address:

- `/api`, `/auth`, `/bff`, `/oauth2` and `/.well-known` go to the host.
- Any other address that names no file gets `index.html`, and the pages find their way from there. Without it nobody can
  open a page by its address, or load it again.
- A browser may keep a file that has a hash in its name. It must ask for any other each time, `index.html` before all
  (`Cache-Control: no-cache`); otherwise it goes on with the pages of the version before.

## Container Image

```dockerfile
# Dockerfile
FROM eclipse-temurin:17-jre-alpine

# Not root
RUN addgroup -S brix && adduser -S brix -G brix
USER brix

WORKDIR /app
COPY --chown=brix:brix target/my-host-*.jar app.jar

EXPOSE 8080

# On the management port, which is for the container's own network and is not published
HEALTHCHECK --interval=30s --timeout=10s --start-period=180s --retries=3 \
    CMD wget --no-verbose --tries=1 --spider http://localhost:9081/actuator/health || exit 1

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

# exec: the JVM gets the signal to stop, and the host finishes what it has begun
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
```

`MaxRAMPercentage=75.0` gives the heap three quarters of the container's memory. Beside it the JVM needs up to half a
GiB for classes, compiled code and threads. So **give the container 2 GiB of memory or more**. In a smaller one the two
do not fit together: once a load has filled the heap, the kernel ends the host, which shows as exit code 137.

## Docker Compose

A host with everything it needs on one machine, to try it out:

```yaml
# docker-compose.yml
services:
  app:
    build: .
    restart: on-failure # a host that cannot start ends its process
    ports:
      - "127.0.0.1:8080:8080" # for a proxy on this machine, see "Behind a Proxy"
    environment:
      DB_HOST: db
      DB_NAME: brix
      DB_USERNAME: ${DB_USERNAME}
      DB_PASSWORD: ${DB_PASSWORD}
      REDIS_HOST: redis
      KAFKA_BOOTSTRAP_SERVERS: kafka:9092
      MANAGEMENT_SERVER_PORT: 9081
    depends_on:
      db:
        condition: service_healthy
      redis:
        condition: service_started
      kafka:
        condition: service_started

  db:
    image: postgres:15-alpine
    environment:
      POSTGRES_DB: brix
      POSTGRES_USER: ${DB_USERNAME}
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes:
      - postgres_data:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${DB_USERNAME} -d brix"]
      interval: 10s
      timeout: 5s
      retries: 5

  redis:
    image: redis:7-alpine
    command: redis-server --appendonly yes
    volumes:
      - redis_data:/data

  kafka:
    image: confluentinc/cp-kafka:7.7.0
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_LISTENERS: PLAINTEXT://0.0.0.0:9092,CONTROLLER://0.0.0.0:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_INTER_BROKER_LISTENER_NAME: PLAINTEXT
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      CLUSTER_ID: MkU3OEVBNTcwNTJENDM2Qk # any id of this form, always the same
      KAFKA_LOG_DIRS: /var/lib/kafka/data
    volumes:
      - kafka_data:/var/lib/kafka/data

volumes:
  postgres_data:
  redis_data:
  kafka_data:
```

```bash
docker compose up -d --build
docker compose logs -f app
```

This is not production: one broker without TLS is what a host under the `prod` profile
[refuses](#in-production).

## Kubernetes Deployment

A `StatefulSet` numbers its pods, and each host needs a number of its own ([More Than One Host](#more-than-one-host)):

```yaml
# k8s/host.yaml
apiVersion: apps/v1
kind: StatefulSet
metadata:
  name: brix-app
  labels:
    app: brix
spec:
  replicas: 3
  serviceName: brix-service
  podManagementPolicy: Parallel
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
            - containerPort: 9081
              name: management
          env:
            - name: SPRING_PROFILES_ACTIVE
              value: "prod"
            - name: BRIX_IDGEN_SNOWFLAKE_WORKER_ID
              valueFrom:
                fieldRef:
                  fieldPath: metadata.labels['apps.kubernetes.io/pod-index'] # Kubernetes 1.28 or later
          envFrom:
            - secretRef:
                name: brix-secrets # DB_HOST, DB_PASSWORD and the other variables of application.yml
          volumeMounts:
            - name: kafka-stores
              mountPath: /etc/brix/kafka
              readOnly: true
          resources:
            requests:
              memory: "2Gi" # as much as the limit: a host gives little of its heap back
              cpu: "250m"
            limits:
              memory: "2Gi"
              cpu: "1000m"
          startupProbe: # a host takes a minute or two to start; one that is not ready after 5 is started again
            httpGet:
              path: /actuator/health/readiness
              port: management
            periodSeconds: 10
            failureThreshold: 30
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: management
            periodSeconds: 10
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: management
            periodSeconds: 5
      volumes:
        - name: kafka-stores
          secret:
            secretName: brix-kafka-stores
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
    cert-manager.io/cluster-issuer: letsencrypt-prod
spec:
  tls:
    - hosts:
        - app.example.com
      secretName: brix-tls
  rules:
    - host: app.example.com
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
kubectl create namespace brix
kubectl apply -f k8s/ -n brix

kubectl get pods -n brix
kubectl logs -f statefulset/brix-app -n brix
```

## Settings

### In Production

```yaml
# application-prod.yml, on top of the settings every host needs
brix:
  infra:
    kafka:
      events:
        partitions: 12
        replication-factor: 3
        min-insync-replicas: 2
      client:
        security.protocol: SSL
        ssl.keystore.location: /etc/brix/kafka/host.p12       # the host's own certificate
        ssl.keystore.password: ${KAFKA_KEYSTORE_PASSWORD}
        ssl.truststore.location: /etc/brix/kafka/brokers.p12
        ssl.truststore.password: ${KAFKA_TRUSTSTORE_PASSWORD}

management:
  server:
    port: 9081                 # apart from the port callers reach
  endpoints:
    web:
      exposure:
        include: health,metrics,prometheus,outbox,events,platformsetup
  endpoint:
    outbox:
      access: unrestricted     # operators may replay and discard; by default the endpoint only lists what is parked
    events:
      access: unrestricted
    platformsetup:
      access: unrestricted     # operators may have a setup link sent to a platform administrator
    health:
      probes:
        enabled: true
      group:
        readiness:
          include: readinessState,runtimeShellReadiness   # ready once the plugins take calls and messages
```

Under the `prod` or `production` profile a host does not start with less than this for Kafka:
[Operating](./events-and-commands.md#operating) has each requirement and what happens to a topic that exists already.
A host whose profile has another name is held to none of it. The log says at the start which it is:
`event=kafka.clients_made production_requirements=true`. Passwords come from the environment or from a secret, never from
the repository.

Whoever reaches the management port can read what it shows, such as the ids of parked messages. Keep it off the network
that callers reach, and let only your monitoring and your operators in.

### Rights at the Brokers

Only the hosts read and write the platform's topics, and the brokers see to that. Every broker and every controller
needs an authorizer for it. With one, whoever has no right may do nothing, the brokers themselves included. So name
those, and an administrator, as the ones that need no rights:

```properties
# server.properties of every broker and controller; allow.everyone.if.no.acl.found stays off, as it is by default
authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
super.users=User:CN=kafka-1;User:CN=kafka-2;User:CN=kafka-3;User:CN=admin
```

Then give the hosts' certificate these rights, and nobody else any to `brix.*`:

```bash
# admin.properties holds the administrator's certificate
allow() {
  kafka-acls --bootstrap-server kafka-1:9093 --command-config admin.properties \
    --add --allow-principal "User:CN=brix-host" --resource-pattern-type prefixed "$@"
}
allow --operation Read --group brix.
allow --operation Create --operation Read --operation Write --topic brix.
```

- `User:` takes the subject of the certificate as the brokers see it: all of it, such as
  `User:CN=brix-host,O=Example,C=DE`, unless the brokers' `ssl.principal.mapping.rules` shorten it.
- Keep the order. A host that may send to the topics while its groups are still refused cannot say from where a new
  subscription begins ([Operating](events-and-commands.md#operating) has the way to set that).
- With `brix.infra.kafka.topic-prefix` the names of the groups and of the topics begin with the prefix, such as
  `dev-brix.`.

Under the `prod` or `production` profile a host asks a broker whether it has an authorizer. Without one the host sends
and consumes nothing: its health is DOWN, the messages wait in their outboxes and spend no attempt, and the log says
`event=kafka.access_control_missing`. The hosts go on by themselves once the brokers have one. Hosts that are DOWN for
this are still ready, so a rolling upgrade does not stop at them. Look before you upgrade, at every broker:

```bash
kafka-configs --bootstrap-server kafka-1:9093 --command-config admin.properties \
  --describe --all --entity-type brokers | grep -E '^All configs|authorizer.class.name'
```

### Who May Change Something

A change through the management port, such as replaying or discarding a parked message, needs the key of an operator.
Reading needs none, so health checks and Prometheus come without one. The default names nobody, and nobody can change
anything. The audit names the operator who replayed or discarded a message or sent it again, or who had a setup link
sent to a platform administrator. It keeps the name for good, so give no operator a mail address as a name. It has no
record of other changes, such as one of a log level.

Give each operator a key of their own, made at random:

```bash
key=$(openssl rand -base64 32)
echo "$key"                            # for the operator, to keep in a password manager
printf %s "$key" | sha256sum           # for the settings of the host
```

```yaml
brix:
  runtime-shell:
    operators:                         # or BRIX_RUNTIME_SHELL_OPERATORS=alice:...,bob:...
      - "alice:<what sha256sum printed for alice, 64 digits>"   # with the quotes
      - "bob:<what it printed for bob>"
```

- The settings hold only the SHA-256 of a key. That protects a key made at random as above, not a password somebody
  thought of, which whoever reads the settings can guess.
- A host logs its operators' names when it starts, `event=management.operators names=[alice, bob]`, and
  `event=management.key_refused` for each call with a wrong key.
- To take somebody's right away, or to give them a new key, change the entry and start the hosts again. With Docker
  Compose that is `docker compose up -d`: after `docker compose restart` a host still has its old settings. Then try the
  old key once. The answer has to be `401`.
- `curl -u alice` asks for the key and sends it by HTTP Basic, as it is. So call the port from the host's own machine, or
  give the port TLS with `management.server.ssl`. On Kubernetes, `kubectl port-forward statefulset/brix-app 9081 -n brix`
  brings it to your machine. With the Compose file above, use the `curl` of the Kafka container, since the host's image
  has none:

  ```bash
  docker compose exec kafka curl -u alice -X DELETE "http://app:9081/actuator/outbox/{eventId}?reason=..."
  ```

- This is for a management port of its own, on Tomcat. A host that serves its management endpoints on the port that its
  callers reach takes no change at `/actuator/outbox`, `/actuator/events` and `/actuator/platformsetup`, but does at
  others, such as `/actuator/loggers`: do not expose those there. If a filter chain of Spring Security of your own covers
  `/actuator/**`, these three answer `401` whatever the key: they see whom that chain knows, not the operator.

### More Than One Host

Hosts share nothing but the database, Redis and Kafka, and any of them takes any call but those of a login. Three
things to set:

- **A number for each host.** `IdGeneratorCapability` makes ids from the time and the host's number,
  `brix.idgen.snowflake.worker-id`, from 0 to 31 and 1 by default. Two hosts with the same number give out the same id
  sooner or later. A host with the platform's identity and tenant modules needs the same for their own ids, under
  `brix.identity.worker-id` and `brix.tenant.worker-id`.
- **Enough partitions.** A subscription reads each partition of its topic on one host at a time, so with 12 partitions
  up to 12 hosts share the work.
- **One host for a browser's login.** A login or a setup that is under way is in the memory of the host where it began.
  Let the load balancer send each browser to the same host (session affinity), at least for `/auth/**`, `/oauth2/**`
  and `/bff/**`. When that host restarts, whoever was signing in begins again; the consoles' sessions are in Redis and
  stay. The calls that a page sends at the same time must reach one host for another reason, too: only there do they
  renew the tokens of their session together. Two hosts would use one refresh token twice, and that ends the login.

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

### A Database That Does Not Answer

A database that stands still, or a network that swallows what is sent, closes nothing either. Whoever waits for an answer
would wait for ever, and keep their connection. So the host gives such a connection up:

- **After about 25 seconds when the database's machine is gone, or the way to it.** The host's kernel checks a connection
  that has been quiet for 10 seconds, as the database checks on the host. With a pooler such as PgBouncer in between, it is
  the pooler's machine that the host sees.
- **After 60 seconds without an answer when the machine is there and the database does not answer.**

What waited fails with `persistence.unavailable`, and the pool opens new connections, at most about a minute after the
database is back. Nothing has to be restarted. The relay, deliveries and clean-ups try again by themselves. Whoever called
an endpoint sees the failure, and a task whose trigger fell into that time runs at its next one. A commit that got no
answer may have been done all the same, so send a request again with the same `Idempotency-Key`.

A statement that works may stay without an answer for 60 seconds too. The limit must therefore be at least twice
`brix.persistence.transaction-timeout`, 30 s by default, and a host for which it is not does not start. The statements of
the relay, of clean-ups and of tasks' claims, which have no transaction timeout, are cancelled after 30 seconds. To change
the 60 seconds, set the driver's `socketTimeout`, in seconds:

```yaml
spring:
  datasource:
    hikari:
      data-source-properties:
        socketTimeout: 90
```

The host also gives each idle connection of the pool one second to show that it still works before it is used, and a new
one a second for each step after its login. Where one round trip to the database can take longer, set
`spring.datasource.hikari.validation-timeout`, in milliseconds. A request to cancel a statement waits two seconds for its
connection and two for its answer (`cancelSignalTimeout`, set like `socketTimeout`).

**Migrations** do not have the 60 seconds, because an index on a large table can take minutes without a word. A host that
migrates while its database stands still waits until it goes on. A long migration has two other limits. A second host that
starts meanwhile waits about 50 seconds for its turn, and then fails. And a startup probe like the one
[above](#kubernetes-deployment) ends a host that is not up within five minutes, and its migration with it; the next start
begins that again. So start one host first, with a probe that leaves it the time.

### A Session Store That Does Not Answer

Redis keeps the consoles' sessions. While it does not answer, nobody can work in a console or sign in, and nobody is
signed out either: the consoles say to try again later, calls of the browser are answered `503` with `Retry-After`, and
the log says `event=identity.bff.session_unavailable` or `event=identity.request_failed` (logger `brix.identity.audit`)
with the reason. When Redis is back with its data, everybody goes on where they were. Without its data everybody signs
in again.

### A Handler That Does Not Return

At a call's deadline the host interrupts its thread, and two seconds later it takes the call's database connections back,
so a handler that hangs keeps no row locked and no connection for long
([Deadlines and limits](endpoints.md#deadlines-and-limits)). Its thread comes back only when what it runs returns: Java
has no way to end a thread. While it has not, the host counts it in `brix.call.threads.stuck`, and logs
`event=call.thread_stuck` at ERROR once, with the module, the entry and where the thread is. Alert when the meter has been
above 0 for a minute. Such a thread of an endpoint is one fewer for requests. Subscriptions and tasks go on with another
one, but a subscription that has lost four leaves its consumer group on this host
([A handler that does not come back](events-and-commands.md#a-handler-that-does-not-come-back)). The way out is to repair
the plugin and restart the host; a restart alone helps until it happens again.

`brix.call.taken_back` counts every call whose connections were taken back. When it grows and no thread is stuck,
statements run longer than their calls may: look at the database first. `event=call.taken_back` names the calls, and says
with `database_silent=true` that the database did not react any more. The host breaks such a connection off without a
goodbye, so PostgreSQL logs `unexpected EOF on client connection with an open transaction`. The pool may warn once for it,
`Attempt to remove an object from the bag that was not borrowed or reserved`. That is harmless: the connection had left
the pool already.

### A Slow Caller

Every request keeps one of the host's request threads, 200 by default, while the host reads its body. The host waits for
a body 30 s in all, forms sent with `POST` and multipart bodies, which the servlet container reads itself, included,
and drops what a call left of one only while that time lasts (see
[Host settings](endpoints.md#host-settings-and-meters)); a body sent in chunks can keep a thread longer. A large upload
over a slow link has to come within that time too, unless the proxy in front of the host receives it whole first, as
below, or the host sets `brix.runtime-shell.request-body-timeout` longer.
These limits keep one slow caller from keeping a thread for long, not many slow callers from keeping all of them.

So have the proxy in front of the host receive the whole body of a request before it passes the request on, with a
limit on its size and on the time it takes to come, and let nobody reach the host past the proxy. A proxy that handles
many connections on a few threads holds a slow caller at little cost, and the host gets the body at once:

- nginx does so by default (`proxy_request_buffering on`); `client_max_body_size`, 1 MiB by default, limits the size,
  and `client_body_timeout` each wait for the next bytes. A body longer than `client_body_buffer_size` waits on disk.
- Caddy does so with `request_buffers`. Set it higher than `max_size`: Caddy passes a body on as soon as the buffer is
  full, so with two equal values one that stops right there reaches the host unfinished. Leave the calls over HTTP/1
  that have no body out, as `@noBody` does here: with the buffer Caddy ends them after `read_body`, also while the host
  still works on the answer. The bodies wait in memory, each in up to twice its size: give Caddy room for as many as
  may come at once. Use 2.11.6 or later: old versions let every chunked body through `@noBody`, or wait for ever for one
  that comes over HTTP/3.

  ```caddyfile
  {
      servers {
          timeouts {
              read_header 10s
              read_body 30s
          }
      }
  }

  app.example.com {
      request_body {
          max_size 1MiB
      }
      @noBody {
          not protocol http/2+
          not header_regexp Content-Length [1-9]
          not header Transfer-Encoding *
      }
      reverse_proxy @noBody 127.0.0.1:8080
      reverse_proxy 127.0.0.1:8080 {
          request_buffers 2MiB
      }
  }
  ```

- HAProxy waits for a body with `option http-buffer-request` and `timeout http-request`, but only until its buffer,
  which holds the head of the request too, is full (`tune.bufsize`, 16 KiB by default), and passes a longer one on
  unfinished. So it keeps slow callers from the host only when every request it lets through fits in there.

A caller that does not read its answer keeps a thread too, for up to a minute, once the answer is longer than what its
connection takes in, some tens of KiB. What the platform itself answers a caller who has not signed in is shorter. For
longer answers have the proxy take them whole as well: nginx does so by default (`proxy_buffering on`), Caddy with
`response_buffers`, set to the length of your longest answer.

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

On the platform administrators' login one caller can have 20 refused answers in the same time, whoever they were for.
Then the host logs `event=identity.platform_login.refusals_exhausted` with that caller's `source=` and refuses it until
the time is over, even with the right passkey. Nobody's account is locked: an administrator signs in from elsewhere.
One caller opens at most 20 of their setup links, and all callers together open one link at most 20 times; the log then
says `event=identity.platform_setup.starts_exhausted`. For recovery codes one caller has 20 refused answers of their own
(`event=identity.platform_recovery.refusals_exhausted`), and one link takes 20 wrong codes
(`event=identity.platform_setup.codes_exhausted`).

### Passkeys Belong to a Domain

Platform administrators sign in with a passkey, and a browser offers a passkey only to the site it was made for: the
host name of `brix.identity-provider.issuer`.

- Decide on the name before the first administrator registers a passkey. Under another name every passkey is useless,
  and each administrator needs a new setup link.
- To be free to move the console to another name below your domain, name the domain before that first passkey:
  `brix.identity-provider.platform-console.rp-id: example.com` for `https://console.example.com`. Every site below that
  domain can then ask for these passkeys, although the host takes no answer from another site than its own. A host whose
  `rp-id` is neither the issuer's host name nor a domain above it does not start. Browsers refuse a domain under which
  anybody can have a name, such as `com`.
- An IP address has no passkeys, and neither has an address without HTTPS, except `localhost`. The host logs a warning
  at its start when the issuer is one of these.

### The First Administrator

A new installation has no administrator. Whoever has its setup code creates the first one at `/platform/bootstrap`, and
a mail brings that person the link to register a passkey. For that the host needs

- a mail server,
- `brix.identity-provider.enabled: true`, because the setup page is part of the identity provider,
- `brix.identity.platform-admin-setup.setup-base-url`, the address of that page: the issuer and `/auth/platform/setup`.
  With none, or with one of another form, the host logs a warning at its start. It does not notice a wrong name;
- `brix.platform.bootstrap.super-admin.enabled: true`, and as `brix.platform.bootstrap.super-admin.setup-code` a long
  random secret, made for this installation (`openssl rand -base64 24`). Whoever has it decides who the first
  administrator is. So the host does not start with one that is easy to guess, and takes it only in the first 15 minutes
  after its start (`setup-code-ttl-seconds`). Afterwards set
  `brix.platform.bootstrap.super-admin.enabled` to `false` and take the secret out of the configuration.

The runbook `docs/ops/super-admin-bootstrap.md` has the steps, and what to do when the mail does not come, the address
was wrong, or somebody else was faster.

### Another Administrator

Have two administrators at least: when one of them cannot sign in, the other still can. An administrator adds another
one by name and mail address, in the console on the page **Platform administrators** (`/platform/admins`). It lists who
can sign in, who has not finished their setup, whom an operator keeps out and who has been revoked.

- The new one always gets an account of their own. Somebody who has one already, for example as an employee of a tenant,
  needs another mail address: `409` `platform-identity.email_registered`.
- A mail brings them the link to register a passkey, and nothing else shows it: not the answer, the log or the audit. It
  works for 24 hours. When it has expired, another administrator resets them, or an operator has another link sent, see
  [below](#administrators-who-have-lost-their-passkeys).
- When the mail server takes no mail, nobody has been added. A mail that arrives all the same has a link that does not
  work.
- After `503` `platform-admin.audit_write_failed`, `504` or no answer at all, the new one may be there already. Press the
  button of the same form again: nobody is added twice, no second mail goes out, and the audit gets the record that it
  lacks. In a new form you would only hear that the address has an account.
- Whoever reads that mailbox becomes an administrator of the whole platform. If the address was wrong, revoke that
  account at once, as [below](#an-administrator-who-leaves), and add the person again with the right one.
- Every administrator whose account is open is told by mail who has been added and by whom. Whoever added them gets this
  mail as well, for somebody else may have used their session. If nobody knows the new one, revoke them, reset whoever
  added them, and call the operators: the runbook `docs/ops/platform-administrators.md` says what these do.

### Administrators Look After Their Own Passkeys

At `/auth/platform/account` administrators add and remove their passkeys and generate new recovery codes; the page asks
for the passkey first. Each of them should have two passkeys in different places, for example a laptop and a security
key: then a lost device is no emergency. Whoever has only one is reminded after every login.

A session that was opened with a passkey goes on for up to 15 minutes after that passkey was removed. If somebody else may
have used it, removing it is not enough: another administrator [resets](#administrators-who-have-lost-their-passkeys)
them, and everything is over at once.

### The Passkey Again, Before Something Dangerous

An administrator who used their passkey more than 5 minutes ago uses it once more before the console adds, resets or
revokes an administrator, creates a tenant, invites its first owner, sends that invitation again or revokes it, or shows
what a message says. The console asks, and opens a small window for it at `/auth/platform/verify`; a browser that blocks
windows of this site has to be told to let them open. `brix.runtime-shell.endpoints.platform-step-up` sets another
time, such as `10m`, and not less than `1m`.

While their session lasts, this is no login: the platform audit has `SUPER_ADMIN_REVERIFIED` for it, and no mail is sent.
It is the whole proof of a login all the same, so the 12 hours after which an administrator signs in again start anew.

Keep the clocks of all hosts in step, as NTP does. A host whose clock is ahead by the time above refuses administrators
who have just used their passkey, and the console asks them in vain. The log names each refusal, with the endpoint and the
administrator: `event=endpoint.step_up_required`. Many for one administrator who knows nothing of them mean that somebody
else has their session. After a setup on a host whose clock is ahead, each session of that administrator is over with its
first request, until the other hosts have caught up; the log has `event=identity.bff.login_over`.

The staff of a tenant confirm who they are in the same way, with their password and a code from their authenticator app,
before they invite somebody, send an invitation again or take it back more than 15 minutes after their last code.
`brix.runtime-shell.endpoints.staff-step-up` sets another time, and what is said above of blocked windows and clocks
goes for them as well. Their window is at `/auth/verify`, and the audit of their tenant has `MEMBER_REVERIFIED` for it.
Wrong entries count towards [the limits of the login](#behind-a-proxy).

### Administrators Who Have Lost Their Passkeys

An administrator who has none of their passkeys left helps themselves with a recovery code: the login page leads to a
form for the registered mail address and one code, and a mail brings the link to a new setup. For that the host needs
the same mail server and address of the setup page as for [the first one](#the-first-administrator). Without them the
form answers that the service is not available, the log says what is missing, and no code is used up. Nobody gets back in
with the mailbox alone, nor with a code alone.

A mail whose acceptance takes longer than `brix.infra.email.smtp.read-timeout` (10 seconds) counts as not sent, but may
arrive all the same, with a link that does not work. For a mail server that is as slow as that, set a longer time.

One who has no recovery code either is reset by another administrator, on the page **Platform administrators**. Their
passkeys, recovery codes and sessions at the platform console are over at once, so this is also the way when somebody else
has got hold of them. A mail brings them the link to a new setup, which works for 12 hours. Whoever resets somebody says
why, and how they made sure of the person by another way than the mailbox; the platform audit keeps both for good.

When there is no other administrator who can sign in, an operator has a setup link sent, with their own key on the
[management port](#who-may-change-something). The runbook `docs/ops/platform-administrators.md` has the call, how to
make sure of the person first, and what to do when the mailbox is lost as well. With this, whoever holds an operator's
key and can read an administrator's mailbox can become that administrator. So keep the two apart: the mailbox of an
administrator is no place for an operator's key, and an operator does not read an administrator's mail.

### An Administrator Who Leaves

Another administrator revokes them on the page **Platform administrators** and says why. They are out at once, the link of
a setup that they have not finished is void, and a mail tells them.
If they also work for a tenant, nothing changes there. Nobody revokes themselves, so one administrator always stays. Only
an operator can give somebody the platform back, as the runbook `docs/ops/platform-administrators.md` says.

### Environment Variables

The variables the examples name; a host's `application.yml` decides what they are called:

| Variable | Holds |
|----------|-------|
| `DB_HOST`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` | The PostgreSQL database |
| `REDIS_HOST` | Redis |
| `KAFKA_BOOTSTRAP_SERVERS` | The Kafka brokers, separated by commas |
| `KAFKA_KEYSTORE_PASSWORD`, `KAFKA_TRUSTSTORE_PASSWORD` | The passwords of the two key stores, in production |
| `SPRING_PROFILES_ACTIVE` | `prod` in production |

Spring Boot also takes any setting from a variable of its name, as `BRIX_IDGEN_SNOWFLAKE_WORKER_ID` above.

## Monitoring

### Prometheus Metrics

```yaml
# prometheus.yml
scrape_configs:
  - job_name: 'brix-app'
    metrics_path: '/actuator/prometheus'
    static_configs:
      - targets: ['brix-app:9081'] # the management port
```

### Where a Message Is

The platform console has a page for this, **Messages** (`/platform/messages`): how many messages wait or have stopped,
what each plugin has before it, the latest messages, and the way of one of them from its publisher to each plugin that
takes it. The latest messages are those of the outboxes: what waits or has stopped there, and 14 days of what was sent.
A BEST_EFFORT event is in no outbox, so it is not among them.

- The page changes nothing. Replay and discard at the management port, with the key of an operator
  ([Operating](./events-and-commands.md#operating)).
- Seeing it takes the permission `platform:message:read`, and what a message says `platform:message:read-payload` as
  well. `PLATFORM_SUPER_ADMIN` has both. After an upgrade the menu shows the entry once the host has issued a new token:
  at the next sign-in, or by itself when the token of before has run out, 15 minutes at most.
- What a message says comes without personal data, health data and secrets, but with what its publisher has masked
  itself. A member whose schema gives it no class is left out, too.
- Each look is a record of the platform audit, with the tenants whose messages it showed. While the audit cannot be
  written, the page shows nothing.
- While Kafka does not answer, the page opens all the same and says which numbers it does not know.

### A Plugin the Host Leaves Out

A host that names a plugin under `brix.runtime-shell.required-plugins` does not start without it. Any other plugin that
cannot start is left out: it does not support the host's runtime, it declares
[events or commands](../concepts/event-model.md#transports) on a host without a relay, a command it requires has no
provider, or its own start fails, for example because its jar lacks a class. (Some failures stop the host, whichever
plugin they belong to: a [migration](./backend-development.md#migrations) that fails, a plugin class that cannot be
loaded or created at all, a manifest that is missing or not valid, an internal contract provider that fails or does not
match the manifest, and two plugins of one id.) The host then runs as if the plugin were not installed:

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

An optional platform operational module whose own start fails is left out in the same way, but these stop the host: one
that does not support the host's runtime, whose class cannot be loaded or created, whose descriptor is missing or not
valid, or whose internal contract provider fails or does not match it, two modules in one jar, and two of one id. An
operational module that requires an internal contract of a plugin that was left out fails too.
The contracts of a plugin that fails only in its own start stay bound, though: name every plugin that provides internal
contracts under `required-plugins`.

### A Host That Does Not Start

When a plugin that the host requires fails, or two plugins claim one path, the host writes one ERROR line with the
reason, `event=host.start_failed reason=...`, stops what had started, and ends its process with the exit code
`brix.runtime-shell.fatal-exit-code` (70 by default). What fails before the plugins start, such as the connection to the
database, a migration, a manifest that is not valid or a setting, is Spring Boot's to log, and the exit code is 1. Its
ERROR line is `Application run failed`. For what it can explain, such as a setting it cannot bind or a port in use, the
ERROR line itself is empty, and `APPLICATION FAILED TO START` stands three lines below it.

The host does not try again by itself. Let whatever runs the process start it again, as `restart: on-failure` does in the
Compose file above, and alert on these ERROR lines or on a host that Prometheus cannot reach.

A plugin that does not come back from its start makes no such line, nor does one whose start fails and that does not come
back when the host then stops it; another that does not come back from its stop keeps the process alive. Each time the
host stays up and is never ready. The startup probe under
[Kubernetes](#kubernetes-deployment) has such a host started again after 5 minutes.
Elsewhere, alert when `up{job="brix-app"} == 1 unless on (instance) brix_module_loaded` holds for 10 minutes: a host has
that gauge once it has started.

An embedded host (`brix.runtime-shell.host-mode: EMBEDDED`) does not end its process: `RuntimeShellBootstrap.start`
throws the failure. Give it no `RuntimeShellFatalAction` that ends one.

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

Spring Boot writes each log line as JSON, with the ids of its trace:

```yaml
# application-prod.yml
logging:
  structured:
    format:
      console: ecs
```

Keep the loggers `io.runtime`, `io.infra`, `io.brix` and `brix` at `INFO`, Spring Boot's default. The runtime says there
what it started, refused, parked and left out, and `brix.identity.audit` and `brix.tenant.isolation.audit` are the
security audit.

The host logs no line for each call: the meter `brix.endpoint.calls` counts them, with their outcome and time, and the
OpenTelemetry adapter has a span for each ([Endpoints](endpoints.md#traces)). For a line per call have Tomcat write its
access log with `server.tomcat.accesslog.enabled: true`. Behind a proxy also set
`server.tomcat.accesslog.request-attributes-enabled: true`; without it the log has the proxy's address for every
caller.

## Security Checklist

- [ ] **HTTPS only** - Configure TLS termination
- [ ] **Whole requests** - The proxy receives a body before it passes the request on, and nobody reaches the host past it
      ([A Slow Caller](#a-slow-caller))
- [ ] **Callers' addresses** - The host names its proxies, and only they reach its port ([Behind a Proxy](#behind-a-proxy))
- [ ] **Operators' keys** - Each operator has a key of their own ([Who May Change Something](#who-may-change-something))
- [ ] **Rights at the brokers** - Only the hosts' certificate reads and writes `brix.*`
      ([Rights at the Brokers](#rights-at-the-brokers))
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
    kind: StatefulSet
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
```

Memory is no measure of the load here: a host gives little of what its heap once took back.

## Troubleshooting

### Check Application Health

```bash
# Kubernetes
kubectl exec statefulset/brix-app -n brix -- wget -qO- http://localhost:9081/actuator/health

# Docker Compose
docker compose exec app wget -qO- http://localhost:9081/actuator/health
```

### View Logs

```bash
# Kubernetes
kubectl logs -f statefulset/brix-app -n brix --tail=100

# Docker Compose
docker compose logs -f --tail=100 app
```

### Debug Container

```bash
# Kubernetes
kubectl exec -it statefulset/brix-app -n brix -- /bin/sh

# Docker Compose
docker compose exec app /bin/sh
```

## Next Steps

- [Architecture Guard](./architecture-guard) - Enforce architecture
- [Testing Guide](./testing) - Ensure quality
- [FAQ](../faq) - Common questions
