# Spring AI based MCP Hello World Server

Ein minimaler MCP-Server (Model Context Protocol) auf Basis von Spring Boot 4.2 und Spring AI 2.1.

Das **Model Context Protocol** ist ein offener Standard, mit dem KI-Modelle (z. B. Claude, GPT)
strukturiert auf externe Tools und Dienste zugreifen können.

Dieses Projekt zeigt einen kleinen, produktionsnahen Aufbau:

| Schicht | Technologie |
|---|---|
| HTTP-Transport | Spring WebMVC auf Jetty statt Tomcat, mit virtuellen Threads |
| MCP-Protokollstack | `spring-ai-starter-mcp-server-webmvc` (MCP Java SDK 2.2) |
| Tool-Definition | `@McpTool`, `@McpToolParam` und `@McpResource` auf einer Spring-Bean |
| Betrieb | Spring Boot Actuator mit Liveness- und Readiness-Probes, Graceful Shutdown |
| Build | Standard-Maven-Build (`spring-boot-maven-plugin`) |

Der Server bietet zwei Tools (`greet`, `serverTime`) und eine Ressource (`time://server`). Sie
zeigen das Grundprinzip und lassen sich als Vorlage für eigene Integrationen verwenden.

## Voraussetzungen

- Java 25
- Maven 3.9+ (oder der mitgelieferte Wrapper `./mvnw`)

## Projektaufbau

```text
src/main/java/com/example/helloworld/
  HelloworldApplication.java   Spring-Boot-Einstiegspunkt, sonst leer
  HelloWorldTools.java         Tools und Ressource als annotierte Methoden
src/main/resources/
  application.properties       MCP-, Jetty-, Shutdown- und Actuator-Konfiguration
src/test/java/com/example/helloworld/
  HelloWorldToolsTests.java    Unit-Tests der Tool-Methoden
  McpEndpointTests.java        HTTP-Tests gegen /mcp im Modus STATELESS
  McpModernEndpointTests.java  HTTP-Tests gegen /mcp im Modus MODERN
```

## Arbeitsschritte

### 1. Projektgerüst mit Spring Initializr erzeugen

```bash
curl -s -o spring-init.zip "https://start.spring.io/starter.zip?\
type=maven-project&language=java&bootVersion=4.2.0\
&groupId=com.example&artifactId=helloworld\
&packageName=com.example.helloworld&javaVersion=25\
&dependencies=spring-ai-mcp-server,actuator"
unzip spring-init.zip
```

Spring Initializr liefert ein fertiges Maven-Projekt mit `mvnw`, `.gitignore` und
einer leeren `HelloworldApplication.java`. Die leeren Metadaten-Elemente (`name`,
`licenses`, `scm` usw.) aus der generierten `pom.xml` kann man löschen. Die Spring-AI-Version steuert die BOM
`org.springframework.ai:spring-ai-bom` über die Property `spring-ai.version` (hier `2.1.0`).
Spring AI 2.1 ist für Spring Boot 4.2 gebaut, beide Versionen sollten gemeinsam
angehoben werden.

---

### 2. pom.xml anpassen

**MCP-Starter auf die WebMVC-Variante umstellen.** Der Initializr erzeugt
`spring-ai-starter-mcp-server`. Dieser Starter bedient nur STDIO. Für HTTP den
`artifactId` ändern:

```xml
<!-- generiert (ersetzen): -->
<artifactId>spring-ai-starter-mcp-server</artifactId>

<!-- ersetzen durch: -->
<artifactId>spring-ai-starter-mcp-server-webmvc</artifactId>
```

Für einen reaktiven Server gibt es alternativ `spring-ai-starter-mcp-server-webflux`
mit `spring.ai.mcp.server.type=ASYNC`. Dieses Projekt nutzt WebMVC mit virtuellen
Threads, damit die Tool-Methoden einfacher blockierender Code bleiben.

**Jetty statt Tomcat.** Der WebMVC-Starter bringt Tomcat mit. Das Projekt schließt
ihn aus und bindet Jetty ohne WebSocket-Module ein, weil MCP über HTTP kein
WebSocket nutzt:

```xml
<dependency>
    <groupId>org.springframework.ai</groupId>
    <artifactId>spring-ai-starter-mcp-server-webmvc</artifactId>
    <exclusions>
        <exclusion>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-tomcat</artifactId>
        </exclusion>
    </exclusions>
</dependency>

<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-jetty</artifactId>
    <exclusions>
        <exclusion>
            <groupId>jakarta.websocket</groupId>
            <artifactId>*</artifactId>
        </exclusion>
        <exclusion>
            <groupId>org.eclipse.jetty.ee11.websocket</groupId>
            <artifactId>*</artifactId>
        </exclusion>
    </exclusions>
</dependency>
```

---

### 3. Tools und Ressource definieren (`HelloWorldTools.java`)

Tools sind Methoden einer Spring-Bean mit `@McpTool`. Der Annotation-Scanner von
Spring AI (`spring.ai.mcp.server.annotation-scanner.enabled`, Default `true`)
findet sie beim Start und meldet sie beim MCP-Server an. Ein eigener
`ToolCallbackProvider`-Bean ist dafür nicht nötig.

```java
@Service
public class HelloWorldTools {

    static final int MAX_NAME_LENGTH = 100;

    @McpTool(
        name = "greet",
        title = "Greet",
        description = "Returns a greeting message for the given name",
        annotations = @McpTool.McpAnnotations(
            title = "Greet",
            readOnlyHint = true,
            destructiveHint = false,
            idempotentHint = true,
            openWorldHint = false
        )
    )
    public String greet(@McpToolParam(description = "Name of the person to greet (max. 100 characters)", required = true) String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("name must not be longer than %d characters".formatted(MAX_NAME_LENGTH));
        }
        return "Hello, %s! Welcome to the MCP Hello World Server.".formatted(name);
    }

    @McpTool(name = "serverTime", title = "Server Time",
        description = "Returns the current server time as ISO-8601 string",
        annotations = @McpTool.McpAnnotations(title = "Server Time", readOnlyHint = true,
            destructiveHint = false, openWorldHint = false))
    @McpResource(uri = "time://server", name = "server-time", title = "Server Time",
        description = "Current server time as ISO-8601 string")
    public String serverTime() {
        return Instant.now().toString();
    }
}
```

Was die Annotationen bewirken:

- `description` von `@McpTool` und `@McpToolParam` landet im Toolkatalog
  (`tools/list`). Das KI-Modell wählt anhand dieser Texte das passende Tool aus.
  Aus den Parametern erzeugt Spring AI das JSON-Schema (`inputSchema`).
- `@McpTool.McpAnnotations` setzt die MCP-Tool-Hinweise. `readOnlyHint = true`
  und `destructiveHint = false` sagen dem Client, dass das Tool nichts verändert.
  Der Server erzwingt diese Hinweise nicht, der Client wertet sie aus. Nicht
  gesetzte Hinweise haben die Defaults der MCP-Spezifikation (`readOnlyHint` und
  `idempotentHint` `false`, `destructiveHint` und `openWorldHint` `true`). `title`
  in `McpAnnotations` muss gesetzt bleiben, sonst schickt Spring AI
  `"title":""` an den Client.
- Eine Exception in der Methode geht als Tool-Fehler (`isError: true`) an den
  Client zurück. `greet` prüft so die Eingabe, bevor es antwortet.
- `@McpResource` stellt dieselbe Methode zusätzlich als lesbare Ressource unter
  `time://server` bereit (`resources/list`, `resources/read`).

Spring AI 2.1 ergänzt weitere Attribute:

- `icons` (`@McpIcon`) auf `@McpTool` und `@McpResource` für Icons im Client.
- `requiredCapabilities` (`McpClientCapability.SAMPLING`, `ROOTS`,
  `ELICITATION_FORM`, `ELICITATION_URL`) deklariert Client-Fähigkeiten, ohne die
  eine Methode nicht läuft. Nur der Modus `MODERN` wertet das Attribut aus.
- `ttlMs` und `cacheScope` auf `@McpResource` erlauben Clients, das Ergebnis zu
  cachen. Auch diese Attribute wertet nur `MODERN` aus, die übrigen Modi
  ignorieren sie mit einer Warnung.

Beim Start meldet der Server `No resource methods found` für den
`SyncStatelessMcpResourceProvider`. Diese Warnung betrifft nur URI-Templates
(`resources/templates/list`). Die Ressource `time://server` ist trotzdem
registriert, das prüft `McpEndpointTests`.

---

### 4. application.properties konfigurieren

```properties
spring.application.name=helloworld
spring.ai.mcp.server.name=hello-world-mcp
spring.ai.mcp.server.version=1.0.0
spring.ai.mcp.server.protocol=STATELESS

spring.threads.virtual.enabled=true

server.jetty.threads.max=20
server.jetty.max-connections=512
server.jetty.connection-idle-timeout=15s
server.forward-headers-strategy=framework

management.endpoints.web.exposure.include=health,info
```

- `name` und `version` meldet der Server an Clients (`serverInfo`).
- `protocol` wählt den Transport-Modus, siehe Abschnitt 4a.
- `spring.threads.virtual.enabled` muss in der Datei stehen und nicht als
  `-D`-Flag oder ConfigMap kommen, weil Spring AOT den Wert beim Build auswertet.
  Mit virtuellen Threads begrenzt `server.jetty.threads.max` nur noch die Zahl
  gleichzeitig laufender Requests.
- Die Jetty-Werte sind klein gewählt, weil der Server wenige gleichzeitige
  KI-Clients bedient. Ein kurzer Idle-Timeout sorgt dafür, dass offene
  Keep-Alive-Verbindungen den Graceful Shutdown nicht verzögern.
- `server.forward-headers-strategy=framework` wertet `X-Forwarded-*` hinter
  einem Reverse Proxy oder Ingress aus.
- Port 8080, `server.shutdown=graceful` und
  `spring.lifecycle.timeout-per-shutdown-phase=30s` sind in Spring Boot 4.2
  Defaults und stehen deshalb nicht in der Datei.
- Actuator stellt `/actuator/health/liveness` und `/actuator/health/readiness`
  für Kubernetes-Probes bereit. Seit Spring Boot 4 ist
  `management.endpoint.health.probes.enabled` per Default `true`, die
  Probe-Indikatoren braucht man nicht mehr einzeln einzuschalten.

---

### 4a. Protokoll-Variante wählen (`spring.ai.mcp.server.protocol`)

Sowohl der WebMVC- als auch der WebFlux-Starter registrieren je nach Wert
dieser Property eine von vier Transport-Implementierungen
(`McpServerSseWebMvcAutoConfiguration`, `McpServerStreamableHttpWebMvcAutoConfiguration`,
`McpServerStatelessWebMvcAutoConfiguration`, `McpServerModernWebMvcAutoConfiguration`
bzw. die WebFlux-Pendants). Die Property ist also kein einfaches Flag. Jeder Wert
wählt eine eigene Server-Implementierung mit eigenem Endpoint-Verhalten.

```properties
spring.ai.mcp.server.protocol=SSE | STREAMABLE | STATELESS | MODERN
```

#### `SSE` (deprecated, Legacy-Protokoll)

- Der Server hat zwei getrennte Endpoints. `GET /sse` öffnet eine dauerhafte
  SSE-Verbindung und liefert eine `sessionId`. Über `POST /mcp/message` schickt
  der Client seine JSON-RPC-Requests und verknüpft sie über diese `sessionId`.
- Die zugehörigen Properties `sse-endpoint` und `sse-message-endpoint` sind als
  deprecated markiert. Der Modus ist nur für ältere MCP-Clients gedacht, die
  Streamable HTTP noch nicht unterstützen.
- Folgen für den Betrieb:
  - Der Modus ist voll zustandsbehaftet. Die offene SSE-Verbindung lebt auf
    genau einer Server-Instanz, horizontale Skalierung braucht Sticky Sessions
    oder einen gemeinsamen Session-Speicher.
  - Fällt die Instanz aus, bricht die Verbindung ab und der Client muss neu
    verbinden.

#### `STREAMABLE` (Standardwert)

- Ein einzelner Endpoint (`spring.ai.mcp.server.streamable-http.mcp-endpoint`,
  Default `/mcp`) nimmt alle Requests an. Der Server gibt pro Response entweder
  direkt JSON zurück oder antwortet mit einem SSE-Stream. Den Stream braucht er
  für Server-Push wie Sampling-Requests oder Change-Notifications.
- Beim `initialize`-Call vergibt der Server eine Session. Der Client schickt die
  Session-ID im Header `Mcp-Session-Id` bei allen Folgerequests mit. Zusätzliche
  Optionen sind `keep-alive-interval` (Ping-Intervall für offene Streams) und
  `disallow-delete` (verbietet `DELETE /mcp`, mit dem der Client die Session
  beendet).
- Folgen für den Betrieb:
  - Der Modus ist zustandsbehaftet, aber flexibler als `SSE`. Er unterstützt
    die Wiederaufnahme unterbrochener Streams über `Last-Event-ID` und
    Kommunikation vom Server zum Client.
  - Horizontale Skalierung braucht trotzdem Sticky Routing (Session-ID zur
    gleichen Instanz) oder einen geteilten Session-Store.

#### `STATELESS` (in diesem Projekt aktiv)

- Der Server nutzt denselben `POST /mcp`-Endpoint wie bei `STREAMABLE`, aber
  ohne Session. Es gibt keinen `Mcp-Session-Id`-Header, keine offene
  SSE-Verbindung und kein `DELETE /mcp`. Der Server verarbeitet jeden Request
  (`initialize`, `tools/list`, `tools/call` usw.) für sich.
- `tools/list` funktioniert als einzelner `curl`-Aufruf ohne vorheriges
  `initialize` und ohne Session-Header. `McpEndpointTests` prüft genau das.
- Folgen für den Betrieb:
  - Der Server skaliert hinter einem einfachen Load Balancer ohne Sticky
    Sessions. Jede Instanz kann jeden Request beantworten. Das passt auch zu
    Serverless-Umgebungen mit kurzlebigen Instanzen.
  - Server-Push fällt weg. Sampling-Requests und `listChanged`-Notifications
    für Tools, Resources und Prompts erreichen den Client nicht, weil kein
    offener Stream existiert.
  - Unterbrochene Requests lassen sich nicht wieder aufnehmen. Der Client
    wiederholt sie komplett.
  - Der Modus eignet sich, wenn die Tools selbst zustandslos sind (wie `greet`
    und `serverTime`) und keine Push-Funktionen gebraucht werden.

#### `MODERN` (neu in Spring AI 2.1, MCP-Revision 2026-07-28)

- Implementiert die MCP-Revision 2026-07-28 auf Basis des MCP Java SDK 2.2.
  Das Protokoll selbst ist zustandslos und kennt weder `initialize`-Handshake
  noch Session. `server/discover` liefert unterstützte Versionen, Capabilities und
  Server-Info.
- Jeder Request schickt die Header `Mcp-Method` und `MCP-Protocol-Version`,
  bei `tools/call`, `resources/read` und `prompts/get` zusätzlich `Mcp-Name`.
  Protokollversion und Client-Capabilities stehen außerdem im `_meta`-Block
  der Params. Passen Header und Body nicht zusammen, antwortet der Server mit
  JSON-RPC-Fehler `-32020`.
- Die vorhandenen `@McpTool`- und `@McpResource`-Methoden laufen ohne
  Codeänderung (abgesichert durch `McpModernEndpointTests`).
- Rückfragen an den Client (Elicitation, Sampling) laufen als
  Multi-Round-Trip. Die Methode gibt ein `InputRequiredResult` zurück, und der
  Client wiederholt den Aufruf mit der Antwort. Benötigt eine Methode eine
  Client-Fähigkeit zwingend, wird das mit
  `@McpTool(requiredCapabilities = McpClientCapability.SAMPLING)` deklariert.
- Server-Push (Listen-Änderungen, Resource-Updates) läuft über
  `subscriptions/listen`, Fortschrittsmeldungen über einen
  `McpSyncNotifier`-Parameter.
- Neue Properties unter `spring.ai.mcp.server.modern.*`, unter anderem
  `mcp-endpoint` (Default `/mcp`), `discover-ttl` / `list-ttl` mit
  `discover-cache-scope` / `list-cache-scope` (Client-Caching, Default `0`
  bzw. `private`), `page-size`, `max-request-size` (Default `16MB`) und
  `request-state-secret`.
- Folgen für den Betrieb:
  - Der Server skaliert horizontal wie `STATELESS`. Zusätzlich gibt er
    Clients Caching-Hinweise und kann ohne Session Änderungen pushen.
  - Bei mehreren Instanzen muss `request-state-secret` (mindestens
    32 Bytes) auf allen Instanzen gleich sein. Sonst erzeugt jede Instanz
    einen eigenen Schlüssel, und die Folgeanfragen eines Multi-Round-Trip
    müssen dieselbe Instanz treffen.
  - Der Modus ist nicht abwärtskompatibel. Ein Client nach älterer Revision
    (z. B. `initialize` ohne `Mcp-Method`-Header) bekommt HTTP 400. Den
    Server erst umstellen, wenn alle genutzten Clients die Revision
    2026-07-28 sprechen.

Beispiel-Request im `MODERN`-Modus:

```bash
curl -s http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: tools/call' -H 'Mcp-Name: greet' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{
        "name":"greet","arguments":{"name":"Ada"},
        "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                 "io.modelcontextprotocol/clientCapabilities":{}}}}'
```

Dieses Projekt bleibt bei `STATELESS`, damit bestehende Clients wie LM Studio
weiter funktionieren. In `application.properties` steht ein auskommentierter
Block für die Umstellung auf `MODERN`.

---

### 5. Tests ausführen

```bash
./mvnw verify
```

- `HelloWorldToolsTests` ruft die Tool-Methoden direkt auf und prüft die
  Eingabevalidierung von `greet`.
- `McpEndpointTests` startet den Server auf einem zufälligen Port und schickt
  JSON-RPC-Requests an `/mcp` (`tools/list`, `tools/call`, `resources/list`,
  `resources/read`).
- `McpModernEndpointTests` macht dasselbe mit `protocol=MODERN` und prüft
  zusätzlich, dass der Server Requests ohne die neuen Header ablehnt.

---

### 6. Server starten

```bash
./mvnw spring-boot:run
```

Der Server lauscht auf `http://localhost:8080`. Ein schneller Test im Modus
`STATELESS`:

```bash
curl -s http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call",
       "params":{"name":"greet","arguments":{"name":"Ada"}}}'

curl -s http://localhost:8080/actuator/health/readiness
```

---

## LM Studio

Passend zum konfigurierten `protocol=STATELESS` (bzw. `STREAMABLE`) nutzt der
Client den Streamable-HTTP-Endpoint `/mcp`, nicht `/sse`:

```json
{
  "mcpServers": {
    "hello-world-mcp": {
      "type": "streamable-http",
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

> **Achtung:** `/sse` existiert nur mit `spring.ai.mcp.server.protocol=SSE`
> (siehe Abschnitt 4a). Im Modus `STATELESS` ist dieser Endpoint nicht
> registriert, ein Client mit `type: sse` bzw. `/sse` kann sich nicht verbinden.
> Mit `protocol=MODERN` schlägt die Verbindung ebenfalls fehl, solange LM Studio
> die Revision 2026-07-28 nicht unterstützt.
