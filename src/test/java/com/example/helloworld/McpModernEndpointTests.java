package com.example.helloworld;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * Prueft dieselben Tools gegen den MCP-2026-07-28-Server ("MODERN"), den Spring AI 2.1
 * mitbringt. Der Modus verlangt pro Request die Header Mcp-Method, MCP-Protocol-Version
 * und (bei tools/call, resources/read) Mcp-Name sowie Protokollversion und
 * Client-Capabilities im _meta-Block.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "spring.ai.mcp.server.protocol=MODERN")
class McpModernEndpointTests {

	private static final String PROTOCOL_VERSION = "2026-07-28";

	private static final String META = """
			"_meta":{"io.modelcontextprotocol/protocolVersion":"%s",\
			"io.modelcontextprotocol/clientCapabilities":{}}""".formatted(PROTOCOL_VERSION);

	@LocalServerPort
	int port;

	private HttpResponse<String> post(String method, String name, String params) throws Exception {
		String body = """
				{"jsonrpc":"2.0","id":1,"method":"%s","params":{%s}}""".formatted(method, params);
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("MCP-Protocol-Version", PROTOCOL_VERSION)
			.header("Mcp-Method", method)
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (name != null) {
			request.header("Mcp-Name", name);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void serverDiscoverAnnouncesVersionAndServerInfo() throws Exception {
		String body = post("server/discover", null, META).body();
		assertThat(body).contains("\"supportedVersions\":[\"" + PROTOCOL_VERSION + "\"]")
			.contains("\"hello-world-mcp\"");
	}

	@Test
	void toolsListContainsBothTools() throws Exception {
		String body = post("tools/list", null, META).body();
		assertThat(body).contains("\"greet\"").contains("\"serverTime\"");
	}

	@Test
	void greetToolCall() throws Exception {
		String body = post("tools/call", "greet", """
				"name":"greet","arguments":{"name":"Ada"},""" + META).body();
		assertThat(body).contains("Hello, Ada!");
	}

	@Test
	void serverTimeResourceRead() throws Exception {
		String body = post("resources/read", "time://server", """
				"uri":"time://server",""" + META).body();
		assertThat(body).containsPattern("\\d{4}-\\d{2}-\\d{2}T");
	}

	@Test
	void legacyRequestWithoutHeadersIsRejected() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
			.build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.body()).contains("-32020");
	}
}
