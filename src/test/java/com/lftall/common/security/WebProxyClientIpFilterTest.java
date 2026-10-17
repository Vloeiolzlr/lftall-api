package com.lftall.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

// 프론트(Vercel) 프록시 뒤 실제 사용자 IP (8-6): 키가 맞을 때만 헤더의 IP 를 믿음
class WebProxyClientIpFilterTest {

	static final String KEY = "proxy-key-0123456789-0123456789-0123456789";

	/** 필터를 지난 뒤 앱이 보는 getRemoteAddr() */
	static String remoteAddrAfter(WebProxyClientIpFilter filter, String key, String ip) throws Exception {
		MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/login");
		req.setRemoteAddr("76.76.21.21"); // Vercel 쪽 IP 라고 침
		if (key != null) {
			req.addHeader(WebProxyClientIpFilter.KEY_HEADER, key);
		}
		if (ip != null) {
			req.addHeader(WebProxyClientIpFilter.IP_HEADER, ip);
		}
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(req, new MockHttpServletResponse(), chain);
		return chain.getRequest().getRemoteAddr();
	}

	@Test
	void 키가_맞으면_헤더의_사용자_IP() throws Exception {
		WebProxyClientIpFilter f = new WebProxyClientIpFilter(KEY);
		assertThat(remoteAddrAfter(f, KEY, "211.36.1.2")).isEqualTo("211.36.1.2");
		assertThat(remoteAddrAfter(f, KEY, " 2001:db8::1 ")).isEqualTo("2001:db8:0:0:0:0:0:1");
	}

	@Test
	void 키가_없거나_틀리면_헤더_무시() throws Exception {
		WebProxyClientIpFilter f = new WebProxyClientIpFilter(KEY);
		assertThat(remoteAddrAfter(f, null, "1.2.3.4")).isEqualTo("76.76.21.21");
		assertThat(remoteAddrAfter(f, "wrong", "1.2.3.4")).isEqualTo("76.76.21.21");
	}

	@Test
	void 서버에_키를_안_넣으면_꺼짐() throws Exception {
		WebProxyClientIpFilter f = new WebProxyClientIpFilter("");
		assertThat(remoteAddrAfter(f, "", "1.2.3.4")).isEqualTo("76.76.21.21");
	}

	@Test
	void IP_모양이_아니면_무시() throws Exception {
		WebProxyClientIpFilter f = new WebProxyClientIpFilter(KEY);
		assertThat(remoteAddrAfter(f, KEY, "example.com")).isEqualTo("76.76.21.21");
		assertThat(remoteAddrAfter(f, KEY, "999.1.1.1")).isEqualTo("76.76.21.21");
		assertThat(remoteAddrAfter(f, KEY, "1.2.3.4, 5.6.7.8")).isEqualTo("76.76.21.21");
		assertThat(remoteAddrAfter(f, KEY, null)).isEqualTo("76.76.21.21");
	}

}
