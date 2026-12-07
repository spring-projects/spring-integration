/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.http;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartResolver;

import static org.mockito.Mockito.when;

/**
 * @author Artem Bilan
 * @author Glenn Renfro
 *
 * @since 3.0
 */
public abstract class AbstractHttpInboundTests {

	@BeforeEach
	public void setupHttpInbound() {
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
	}

	@AfterEach
	public void tearDownHttpInbound() {
		RequestContextHolder.resetRequestAttributes();
	}

	/**
	 * Create a {@code multipart/form-data} request that has not been resolved
	 * into a {@link org.springframework.web.multipart.MultipartHttpServletRequest} yet.
	 * @return the unresolved multipart request.
	 */
	protected static MockHttpServletRequest unresolvedMultipartRequest() {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");
		request.setContentType("multipart/form-data");
		request.setContent("hello".getBytes());
		return request;
	}

	/**
	 * Program the mock {@link MultipartResolver} to treat the request as multipart
	 * and to resolve it into a new {@link MockMultipartHttpServletRequest}.
	 * @param multipartResolver the mock resolver to program.
	 * @param request the unresolved request.
	 * @return the request the resolver returns from {@code resolveMultipart()}.
	 */
	protected static MockMultipartHttpServletRequest resolvedMultipartRequest(MultipartResolver multipartResolver,
			HttpServletRequest request) {

		MockMultipartHttpServletRequest resolvedRequest = new MockMultipartHttpServletRequest();
		resolvedRequest.setContentType("multipart/form-data");
		when(multipartResolver.isMultipart(request)).thenReturn(true);
		when(multipartResolver.resolveMultipart(request)).thenReturn(resolvedRequest);
		return resolvedRequest;
	}

}
