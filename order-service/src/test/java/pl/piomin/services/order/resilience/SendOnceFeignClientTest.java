package pl.piomin.services.order.resilience;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import feign.Client;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The JDK client ({@code HttpURLConnection}) sends a request a second time on its own when the
 * connection is reset after the request was sent; {@link SendOnceFeignClient} must not.
 */
class SendOnceFeignClientTest {

    private final WireMockServer server = new WireMockServer(options().dynamicPort());
    private final Request.Options options = new Request.Options(1, TimeUnit.SECONDS, 2, TimeUnit.SECONDS, false);

    @BeforeEach
    void start() {
        server.start();
        server.stubFor(any(anyUrl()).willReturn(ok("done")));
        server.stubFor(put(urlEqualTo("/withdraw/7/1000")).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Request request(Request.HttpMethod method, String path, byte[] body) {
        return Request.create(method, server.baseUrl() + path, Map.of(), body, StandardCharsets.UTF_8, null);
    }

    @Test
    void jdkClientAloneSendsTheWithdrawalTwice() {
        // Documents the problem the class fixes (if a JDK fixes it, this test tells us).
        assertThatThrownBy(() -> new Client.Default(null, null).execute(request(Request.HttpMethod.PUT, "/withdraw/7/1000", null), options));
        server.verify(2, putRequestedFor(urlEqualTo("/withdraw/7/1000")));
    }

    @Test
    void withdrawalWithoutBodyIsSentOnceWhenTheConnectionIsReset() {
        assertThatThrownBy(() -> new SendOnceFeignClient().execute(request(Request.HttpMethod.PUT, "/withdraw/7/1000", null), options));
        server.verify(1, putRequestedFor(urlEqualTo("/withdraw/7/1000")));
    }

    @Test
    void bodylessWriteGetsAnEmptyBodyAndStillWorks() throws Exception {
        try (Response r = new SendOnceFeignClient().execute(request(Request.HttpMethod.PUT, "/withdraw/7/5", null), options)) {
            assertThat(r.status()).isEqualTo(200);
        }
        server.verify(1, putRequestedFor(urlEqualTo("/withdraw/7/5")).withHeader("Content-Length", equalTo("0")));
    }

    @Test
    void readsAndRequestsWithABodyAreUnchanged() throws Exception {
        try (Response r = new SendOnceFeignClient().execute(request(Request.HttpMethod.GET, "/withAccounts/1", null), options)) {
            assertThat(r.status()).isEqualTo(200);
        }
        try (Response r = new SendOnceFeignClient().execute(request(Request.HttpMethod.POST, "/ids", "[1]".getBytes(StandardCharsets.UTF_8)), options)) {
            assertThat(r.status()).isEqualTo(200);
        }
        server.verify(1, getRequestedFor(urlEqualTo("/withAccounts/1")));   // still a GET, not turned into a POST
        server.verify(1, postRequestedFor(urlEqualTo("/ids")).withRequestBody(equalTo("[1]")));
        server.verify(2, anyRequestedFor(anyUrl()));
    }

}
