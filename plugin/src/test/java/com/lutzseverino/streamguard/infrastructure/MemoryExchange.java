package com.lutzseverino.streamguard.infrastructure;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpPrincipal;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.Flow;
import javax.net.ssl.SSLSession;

/** Runs the same request and handler when the test sandbox forbids opening a socket. */
final class MemoryExchange extends HttpExchange implements HttpResponse<String> {
  private final HttpRequest request;
  private final Headers incoming = new Headers();
  private final Headers outgoing = new Headers();
  private final ByteArrayOutputStream body = new ByteArrayOutputStream();
  private int status;

  MemoryExchange(HttpRequest request, HttpHandler handler) throws IOException {
    this.request = request;
    incoming.putAll(request.headers().map());
    handler.handle(this);
  }

  public InputStream getRequestBody() {
    ByteArrayOutputStream input = new ByteArrayOutputStream();
    request
        .bodyPublisher()
        .ifPresent(
            publisher ->
                publisher.subscribe(
                    new Flow.Subscriber<>() {
                      public void onSubscribe(Flow.Subscription subscription) {
                        subscription.request(Long.MAX_VALUE);
                      }

                      public void onNext(ByteBuffer data) {
                        byte[] bytes = new byte[data.remaining()];
                        data.get(bytes);
                        input.writeBytes(bytes);
                      }

                      public void onComplete() {}

                      public void onError(Throwable error) {
                        throw new AssertionError(error);
                      }
                    }));
    return new ByteArrayInputStream(input.toByteArray());
  }

  public Headers getRequestHeaders() {
    return incoming;
  }

  public Headers getResponseHeaders() {
    return outgoing;
  }

  public URI getRequestURI() {
    return request.uri();
  }

  public String getRequestMethod() {
    return request.method();
  }

  public OutputStream getResponseBody() {
    return body;
  }

  public void sendResponseHeaders(int code, long length) {
    status = code;
  }

  public int getResponseCode() {
    return status;
  }

  public void close() {}

  public HttpContext getHttpContext() {
    throw new UnsupportedOperationException();
  }

  public InetSocketAddress getRemoteAddress() {
    throw new UnsupportedOperationException();
  }

  public InetSocketAddress getLocalAddress() {
    throw new UnsupportedOperationException();
  }

  public String getProtocol() {
    return "HTTP/1.1";
  }

  public Object getAttribute(String key) {
    throw new UnsupportedOperationException();
  }

  public void setAttribute(String key, Object value) {
    throw new UnsupportedOperationException();
  }

  public void setStreams(InputStream input, OutputStream output) {
    throw new UnsupportedOperationException();
  }

  public HttpPrincipal getPrincipal() {
    throw new UnsupportedOperationException();
  }

  public int statusCode() {
    return status;
  }

  public HttpRequest request() {
    return request;
  }

  public Optional<HttpResponse<String>> previousResponse() {
    return Optional.empty();
  }

  public HttpHeaders headers() {
    return HttpHeaders.of(outgoing, (key, value) -> true);
  }

  public String body() {
    return body.toString(StandardCharsets.UTF_8);
  }

  public Optional<SSLSession> sslSession() {
    return Optional.empty();
  }

  public URI uri() {
    return request.uri();
  }

  public HttpClient.Version version() {
    return HttpClient.Version.HTTP_1_1;
  }
}
