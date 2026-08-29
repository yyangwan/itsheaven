package cn.chongtayisheng.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import cn.chongtayisheng.common.api.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class WechatCode2SessionClientTest {
    @Test
    void exchangesCodeThroughWechatCode2SessionEndpoint() {
        var builder = RestClient.builder().baseUrl("https://api.weixin.qq.com");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new WechatCode2SessionClient(
                wechatProperties(),
                builder.build(),
                new ObjectMapper());

        server.expect(requestTo("https://api.weixin.qq.com/sns/jscode2session"
                        + "?appid=wx-app-id&secret=wx-secret&js_code=login-code&grant_type=authorization_code"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(queryParam("appid", "wx-app-id"))
                .andExpect(queryParam("secret", "wx-secret"))
                .andExpect(queryParam("js_code", "login-code"))
                .andExpect(queryParam("grant_type", "authorization_code"))
                .andRespond(withSuccess("""
                        {"openid":"openid-1","session_key":"session-key-1","unionid":"unionid-1","errcode":0}
                        """, MediaType.TEXT_PLAIN));

        var session = client.exchange("login-code");

        assertThat(session.openid()).isEqualTo("openid-1");
        assertThat(session.sessionKey()).isEqualTo("session-key-1");
        assertThat(session.unionid()).isEqualTo("unionid-1");
        server.verify();
    }

    @Test
    void mapsInvalidWechatCodeToAuthRequired() {
        var builder = RestClient.builder().baseUrl("https://api.weixin.qq.com");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new WechatCode2SessionClient(
                wechatProperties(),
                builder.build(),
                new ObjectMapper());

        server.expect(requestTo("https://api.weixin.qq.com/sns/jscode2session"
                        + "?appid=wx-app-id&secret=wx-secret&js_code=bad-code&grant_type=authorization_code"))
                .andRespond(withSuccess("""
                        {"errcode":40029,"errmsg":"invalid code"}
                        """, MediaType.TEXT_PLAIN));

        assertThatThrownBy(() -> client.exchange("bad-code"))
                .isInstanceOf(BusinessException.class)
                .extracting("code", "httpStatus")
                .containsExactly("WECHAT_CODE_INVALID", 401);
        server.verify();
    }

    @Test
    void rejectsUnreadableWechatResponse() {
        var builder = RestClient.builder().baseUrl("https://api.weixin.qq.com");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new WechatCode2SessionClient(
                wechatProperties(),
                builder.build(),
                new ObjectMapper());

        server.expect(requestTo("https://api.weixin.qq.com/sns/jscode2session"
                        + "?appid=wx-app-id&secret=wx-secret&js_code=login-code&grant_type=authorization_code"))
                .andRespond(withSuccess("upstream gateway error", MediaType.TEXT_PLAIN));

        assertThatThrownBy(() -> client.exchange("login-code"))
                .isInstanceOf(BusinessException.class)
                .extracting("code", "httpStatus")
                .containsExactly("WECHAT_LOGIN_UNAVAILABLE", 503);
        server.verify();
    }

    @Test
    void mapsWechatRateLimitToRetryLater() {
        var builder = RestClient.builder().baseUrl("https://api.weixin.qq.com");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new WechatCode2SessionClient(
                wechatProperties(),
                builder.build(),
                new ObjectMapper());

        server.expect(requestTo("https://api.weixin.qq.com/sns/jscode2session"
                        + "?appid=wx-app-id&secret=wx-secret&js_code=busy-code&grant_type=authorization_code"))
                .andRespond(withSuccess("""
                        {"errcode":45011,"errmsg":"api minute-quota reach limit"}
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.exchange("busy-code"))
                .isInstanceOf(BusinessException.class)
                .extracting("code", "httpStatus")
                .containsExactly("WECHAT_LOGIN_RETRY_LATER", 503);
        server.verify();
    }

    private static AuthProperties wechatProperties() {
        return new AuthProperties(
                "unused",
                "test-token-signing-key-test-token-signing-key",
                Duration.ofMinutes(15),
                Duration.ofDays(30),
                "wechat",
                "wx-app-id",
                "wx-secret",
                "https://api.weixin.qq.com",
                Duration.ofSeconds(3));
    }
}
