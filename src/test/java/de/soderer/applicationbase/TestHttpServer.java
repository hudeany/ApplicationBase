package de.soderer.applicationbase;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Minimal local http server for tests, bound to the loopback address on a free port. Created via {@link #builder()}.
 */
public class TestHttpServer implements AutoCloseable {
	/**
	 * Response of a request
	 */
	public static class Response {
		final int statusCode;
		final byte[] body;

		public Response(final int statusCode, final byte[] body) {
			this.statusCode = statusCode;
			this.body = body;
		}

		public Response(final int statusCode, final String body) {
			this(statusCode, body.getBytes(StandardCharsets.UTF_8));
		}
	}

	/**
	 * Received request with method, URI and the form parameters of its body
	 */
	public static class Request {
		final String method;
		final URI uri;
		final Map<String, String> formParameters;

		Request(final String method, final URI uri, final Map<String, String> formParameters) {
			this.method = method;
			this.uri = uri;
			this.formParameters = formParameters;
		}

		public String getMethod() {
			return method;
		}

		public URI getUri() {
			return uri;
		}

		/**
		 * Parameters of an "application/x-www-form-urlencoded" body, empty for other requests
		 */
		public Map<String, String> getFormParameters() {
			return formParameters;
		}
	}

	/**
	 * Creates the response for a request URI
	 */
	@FunctionalInterface
	public interface Handler {
		Response handle(URI requestUri);
	}

	/**
	 * Creates the response for a request, with access to its method and body
	 */
	@FunctionalInterface
	public interface RequestHandler {
		Response handle(Request request);
	}

	/**
	 * Collects the responses of the server before it is started. Not closeable itself, so fluent configuration
	 * causes no resource leak warnings; only the server returned by {@link #start()} must be closed.
	 */
	public static class Builder {
		private final Map<String, RequestHandler> handlers = new LinkedHashMap<>();

		/**
		 * Serves a fixed response for a path.
		 */
		public Builder withResponse(final String path, final int statusCode, final String body) {
			return withHandler(path, requestUri -> new Response(statusCode, body));
		}

		/**
		 * Serves fixed binary data for a path.
		 */
		public Builder withResponse(final String path, final int statusCode, final byte[] body) {
			return withHandler(path, requestUri -> new Response(statusCode, body));
		}

		/**
		 * Serves dynamic responses for a path.
		 */
		public Builder withHandler(final String path, final Handler handler) {
			return withRequestHandler(path, request -> handler.handle(request.getUri()));
		}

		/**
		 * Serves dynamic responses for a path, depending on the method and body of the request.
		 */
		public Builder withRequestHandler(final String path, final RequestHandler handler) {
			handlers.put(path, handler);
			return this;
		}

		/**
		 * Starts the server with the configured responses.
		 */
		public TestHttpServer start() throws IOException {
			return new TestHttpServer(handlers);
		}
	}

	private final HttpServer httpServer;
	private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());

	/**
	 * Creates a builder for a new server.
	 */
	public static Builder builder() {
		return new Builder();
	}

	private TestHttpServer(final Map<String, RequestHandler> handlers) throws IOException {
		httpServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		for (final Map.Entry<String, RequestHandler> entry : handlers.entrySet()) {
			final RequestHandler handler = entry.getValue();
			httpServer.createContext(entry.getKey(), exchange -> handle(exchange, handler));
		}
		httpServer.start();
	}

	private void handle(final HttpExchange exchange, final RequestHandler handler) throws IOException {
		try {
			final Request request = new Request(exchange.getRequestMethod(), exchange.getRequestURI(), readFormParameters(exchange));
			requests.add(request);
			final Response response = handler.handle(request);
			if ("HEAD".equals(exchange.getRequestMethod())) {
				exchange.sendResponseHeaders(response.statusCode, -1);
			} else {
				exchange.sendResponseHeaders(response.statusCode, response.body.length == 0 ? -1 : response.body.length);
				if (response.body.length > 0) {
					try (OutputStream outputStream = exchange.getResponseBody()) {
						outputStream.write(response.body);
					}
				}
			}
		} finally {
			exchange.close();
		}
	}

	private static Map<String, String> readFormParameters(final HttpExchange exchange) throws IOException {
		final Map<String, String> formParameters = new LinkedHashMap<>();
		final String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
		final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded") && !body.isEmpty()) {
			for (final String parameter : body.split("&")) {
				final int separatorIndex = parameter.indexOf('=');
				final String name = separatorIndex < 0 ? parameter : parameter.substring(0, separatorIndex);
				final String value = separatorIndex < 0 ? "" : parameter.substring(separatorIndex + 1);
				formParameters.put(URLDecoder.decode(name, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
			}
		}
		return formParameters;
	}

	/**
	 * Base URL like "http://127.0.0.1:12345"
	 */
	public String getBaseUrl() {
		return "http://" + httpServer.getAddress().getAddress().getHostAddress() + ":" + httpServer.getAddress().getPort();
	}

	/**
	 * URIs of all requests received so far
	 */
	public List<URI> getRequestUris() {
		final List<URI> requestUris = new ArrayList<>();
		for (final Request request : getRequests()) {
			requestUris.add(request.getUri());
		}
		return requestUris;
	}

	/**
	 * All requests received so far
	 */
	public List<Request> getRequests() {
		synchronized (requests) {
			return new ArrayList<>(requests);
		}
	}

	@Override
	public void close() {
		httpServer.stop(0);
	}
}
