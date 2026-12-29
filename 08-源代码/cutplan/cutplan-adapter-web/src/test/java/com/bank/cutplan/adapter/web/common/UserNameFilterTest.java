package com.bank.cutplan.adapter.web.common;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bank.cutplan.application.user.UserNameService;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 姓名头透传过滤器（S-39a3）。
 *
 * <p>这里盯的都是「静默出错」：写库失败把请求打断（用户操作莫名 500）、
 * 只带编号就写空姓名（界面显示空白而不是回落编号）、异步派发里重复写。
 */
@DisplayName("UserNameFilter")
class UserNameFilterTest {

    private final UserNameService service = mock(UserNameService.class);
    private final UserNameFilter filter = new UserNameFilter(service);

    private static MockHttpServletRequest request(String userId, String userName) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/plans");
        if (userId != null) {
            req.addHeader(UserNameFilter.USER_ID_HEADER, userId);
        }
        if (userName != null) {
            req.addHeader(UserNameFilter.USER_NAME_HEADER, userName);
        }
        return req;
    }

    @Test
    @DisplayName("两个头齐全：记一次姓名，且请求继续往下走")
    void capturesWhenBothHeadersPresent() throws Exception {
        when(service.captureFromHeaders(" 7 ", " 张三 ")).thenReturn(true);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(" 7 ", " 张三 "), new MockHttpServletResponse(), chain);

        verify(service).captureFromHeaders(" 7 ", " 张三 ");
        verify(chain).doFilter(any(), any());
    }

    @Test
    @DisplayName("只有编号没有姓名：不写库（写空姓名比没有更糟）")
    void skipsWhenNameMissing() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("7", null), new MockHttpServletResponse(), chain);
        filter.doFilter(request("7", "   "), new MockHttpServletResponse(), chain);

        verifyNoInteractions(service);
        verify(chain, times(2)).doFilter(any(), any());
    }

    @Test
    @DisplayName("只有姓名没有编号：不写库")
    void skipsWhenIdMissing() throws Exception {
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(null, "张三"), new MockHttpServletResponse(), chain);

        verifyNoInteractions(service);
        verify(chain).doFilter(any(), any());
    }

    @Test
    @DisplayName("写库抛异常：不阻断请求，异常被吞掉")
    void swallowsFailureAndContinues() throws Exception {
        when(service.captureFromHeaders(anyString(), anyString()))
            .thenThrow(new IllegalStateException("库连不上"));
        FilterChain chain = mock(FilterChain.class);

        assertThatCode(() -> filter.doFilter(request("7", "张三"),
            new MockHttpServletResponse(), chain)).doesNotThrowAnyException();

        verify(chain).doFilter(any(), any());
    }

    @Test
    @DisplayName("异步派发：不再写第二遍（否则一次请求记两次）")
    void skipsAsyncDispatch() throws Exception {
        when(service.captureFromHeaders(anyString(), anyString())).thenReturn(true);
        MockHttpServletRequest req = request("7", "张三");
        req.setDispatcherType(DispatcherType.ASYNC);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        verifyNoInteractions(service);
        verify(chain).doFilter(any(), any());
    }

    @Test
    @DisplayName("写库返回 false（同名/manual 已存在）：请求照常继续，不当成失败")
    void continuesWhenServiceReturnsFalse() throws Exception {
        when(service.captureFromHeaders("7", "张三")).thenReturn(false);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("7", "张三"), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        verify(service, times(1)).captureFromHeaders("7", "张三");
    }
}
