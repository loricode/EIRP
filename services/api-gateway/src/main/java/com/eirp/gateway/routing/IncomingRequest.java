package com.eirp.gateway.routing;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/** Petición externa sin su contexto de traza y con el cuerpo leído antes de llamar al servicio. */
class IncomingRequest extends HttpServletRequestWrapper {

    private byte[] body;

    IncomingRequest(HttpServletRequest request) {
        super(request);
    }

    /**
     * Un cliente que envía despacio ocuparía mientras tanto una llamada al servicio, y su lentitud contaría
     * como un fallo de este.
     */
    void readBody(long maxBytes, Duration timeout) throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        ServletInputStream input = super.getInputStream();
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int read = input.read(chunk); read != -1; read = input.read(chunk)) {
            content.write(chunk, 0, read);
            if (content.size() > maxBytes) {
                throw new BodyTooLargeException();
            }
            if (System.nanoTime() - deadline > 0) {
                throw new SocketTimeoutException("The body did not arrive in time");
            }
        }
        body = content.toByteArray();
    }

    static class BodyTooLargeException extends IOException {}

    @Override
    public ServletInputStream getInputStream() throws IOException {
        return body == null ? super.getInputStream() : new BodyStream(body);
    }

    @Override
    public String getHeader(String name) {
        return isTraceHeader(name) ? null : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        return isTraceHeader(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        List<String> names = Collections.list(super.getHeaderNames());
        names.removeIf(IncomingRequest::isTraceHeader);
        return Collections.enumeration(names);
    }

    private static boolean isTraceHeader(String header) {
        String name = header.toLowerCase(Locale.ROOT);
        return switch (name) {
            case "traceparent", "tracestate", "baggage", "b3" -> true;
            default -> name.startsWith("x-b3-");
        };
    }

    private static final class BodyStream extends ServletInputStream {

        private final ByteArrayInputStream content;

        BodyStream(byte[] body) {
            content = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return content.read();
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            return content.read(target, offset, length);
        }

        @Override
        public boolean isFinished() {
            return content.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
