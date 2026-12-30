/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.http.inbound;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.expression.common.LiteralExpression;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.channel.NullChannel;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.handler.AbstractReplyProducingMessageHandler;
import org.springframework.integration.http.AbstractHttpInboundTests;
import org.springframework.integration.http.HttpHeaders;
import org.springframework.integration.http.converter.SerializingHttpMessageConverter;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.support.GenericMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.SerializationUtils;
import org.springframework.web.multipart.MultipartResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * @author Mark Fisher
 * @author Gary Russell
 * @author Gunnar Hillert
 * @author Artem Bilan
 * @author Biju Kunjummen
 * @author Hyun Lee
 * @author Glenn Renfro
 *
 * @since 2.0
 */
public class HttpRequestHandlingMessagingGatewayTests extends AbstractHttpInboundTests
		implements TestApplicationContextAware {

	@Test
	@SuppressWarnings("unchecked")
	public void getRequestGeneratesMapPayload() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		request.setParameter("foo", "bar");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(message.getPayload().getClass()).isEqualTo(LinkedMultiValueMap.class);
		LinkedMultiValueMap<String, String> map = (LinkedMultiValueMap<String, String>) message.getPayload();
		assertThat(map.get("foo")).hasSize(1);
		assertThat(map.getFirst("foo")).isEqualTo("bar");
	}

	@Test
	public void stringExpectedWithoutReply() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestPayloadTypeClass(String.class);
		gateway.setRequestChannel(requestChannel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContentType("text/plain");
		request.setContent("hello".getBytes());
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(message.getPayload().getClass()).isEqualTo(String.class);
		assertThat(message.getPayload()).isEqualTo("hello");
	}

	@Test
	public void stringExpectedWithReply() throws Exception {
		stringExpectedWithReplyGuts(true);
	}

	@Test
	public void stringExpectedWithReplyNoContentType() throws Exception {
		stringExpectedWithReplyGuts(false);
	}

	private void stringExpectedWithReplyGuts(boolean contentType) throws Exception {
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString().toUpperCase();
			}
		});
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setStatusCodeExpression(new LiteralExpression("foo"));
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestPayloadTypeClass(String.class);
		gateway.setRequestChannel(requestChannel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.addHeader("Accept", "x-application/octet-stream");
		if (contentType) {
			request.setContentType("text/plain");
		}
		request.setContent("hello".getBytes());
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		assertThat(response.getContentAsString()).isEqualTo("HELLO");
	}

	@Test // INT-1767
	public void noAcceptHeaderOnRequest() throws Exception {
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString().toUpperCase();
			}
		});
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestPayloadTypeClass(String.class);
		gateway.setRequestChannel(requestChannel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContentType("text/plain");
		request.setContent("hello".getBytes());
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		assertThat(response.getContentAsString()).isEqualTo("HELLO");
		//INT-3120
		assertThat(response.getHeader("Accept-Charset")).isNull();
	}

	@Test
	public void testExceptionConversion() throws Exception {
		QueueChannel requestChannel = new QueueChannel() {

			@Override
			protected boolean doSend(Message<?> message, long timeout) {
				throw new RuntimeException("Planned");
			}

		};
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.setConvertExceptions(true);
		gateway.setMessageConverters(Collections.singletonList(new TestHttpMessageConverter()));
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader("Accept", "application/x-java-serialized-object");
		request.setMethod("GET");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		String content = response.getContentAsString();
		assertThat(content).isEqualTo("Planned");
	}

	@Test
	public void multiValueParameterMap() throws Exception {
		QueueChannel channel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(channel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/test");
		request.setParameter("foo", "123");
		request.addParameter("bar", "456");
		request.addParameter("bar", "789");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = channel.receive(0);
		assertThat(message).isNotNull();
		assertThat(message.getPayload()).isNotNull();
		assertThat(message.getPayload().getClass()).isEqualTo(LinkedMultiValueMap.class);
		@SuppressWarnings("unchecked")
		LinkedMultiValueMap<String, String> map = (LinkedMultiValueMap<String, String>) message.getPayload();
		List<String> fooValues = map.get("foo");
		List<String> barValues = map.get("bar");
		assertThat(fooValues).containsExactly("123");
		assertThat(barValues).containsExactly("456", "789");
	}

	@Test
	public void serializableRequestBody() throws Exception {
		QueueChannel channel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestPayloadTypeClass(TestBean.class);
		gateway.setRequestChannel(channel);

		List<HttpMessageConverter<?>> converters = new ArrayList<>();
		SerializingHttpMessageConverter serializingConverter = new SerializingHttpMessageConverter();
		serializingConverter.addAllowedPatterns(TestBean.class.getName());
		converters.add(serializingConverter);
		gateway.setMessageConverters(converters);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");

		request.setContentType("application/x-java-serialized-object");
		TestBean testBean = new TestBean();
		testBean.setName("T. Bean");
		testBean.setAge(42);
		request.setContent(SerializationUtils.serialize(testBean));
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		byte[] bytes = response.getContentAsByteArray();
		assertThat(bytes).isNotNull();
		Message<?> message = channel.receive(0);
		assertThat(message).isNotNull();
		assertThat(message.getPayload()).isNotNull();
		assertThat(message.getPayload().getClass()).isEqualTo(TestBean.class);
		TestBean result = (TestBean) message.getPayload();
		assertThat(result.name).isEqualTo("T. Bean");
		assertThat(result.age).isEqualTo(42);
	}

	@Test
	public void testJsonRequestBody() throws Exception {
		QueueChannel channel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		ParameterizedTypeReference<List<TestBean>> parameterizedTypeReference =
				new ParameterizedTypeReference<>() {

				};
		gateway.setRequestPayloadType(ResolvableType.forType(parameterizedTypeReference));
		gateway.setRequestChannel(channel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");

		request.setContentType("application/json");
		TestBean testBean = new TestBean();
		testBean.setName("T. Bean");
		testBean.setAge(42);
		request.setContent(new JsonMapper().writeValueAsBytes(new TestBean[] {testBean}));
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		byte[] bytes = response.getContentAsByteArray();
		assertThat(bytes).isNotNull();
		Message<?> message = channel.receive(0);

		assertThat(message).isNotNull()
				.extracting(Message::getPayload)
				.asInstanceOf(InstanceOfAssertFactories.LIST)
				.hasSize(1)
				.element(0)
				.isInstanceOf(TestBean.class)
				.satisfies((actual) -> {
					TestBean bean = (TestBean) actual;
					assertThat(bean).extracting(TestBean::getName).isEqualTo("T. Bean");
					assertThat(bean).extracting(TestBean::getAge).isEqualTo(42);
				});
	}

	@Test
	public void noDuplicateContentTypeHeader() throws Exception {
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return MessageBuilder.withPayload("Cartman".getBytes())
						.setHeader("Content-type", "text/plain")
						.build();
			}

		});

		List<MediaType> supportedMediaTypes = List.of(MediaType.TEXT_PLAIN);

		ByteArrayHttpMessageConverter messageConverter = new ByteArrayHttpMessageConverter();
		messageConverter.setSupportedMediaTypes(supportedMediaTypes);

		List<HttpMessageConverter<?>> messageConverters = List.of(messageConverter);

		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setMessageConverters(messageConverters);
		gateway.setRequestChannel(requestChannel);
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		request.addHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");

		ContentTypeCheckingMockHttpServletResponse response = new ContentTypeCheckingMockHttpServletResponse();
		gateway.handleRequest(request, response);

		assertThat(response.getContentAsString()).isEqualTo("Cartman");

		List<String> contentTypes = response.getContentTypeList();

		assertThat(contentTypes).containsOnly("text/plain");
	}

	@Test
	public void timeoutDefault() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.setReplyTimeout(0);
		gateway.afterPropertiesSet();
		gateway.start();
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(response.getStatus()).isEqualTo(500);
	}

	@Test
	public void timeoutStatusExpression() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.setReplyTimeout(0);
		gateway.setStatusCodeExpression(new LiteralExpression("501"));
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(response.getStatus()).isEqualTo(501);
	}

	@Test
	public void timeoutErrorFlow() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.setReplyTimeout(0);
		DirectChannel errorChannel = new DirectChannel();
		errorChannel.subscribe(new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return new GenericMessage<>("foo",
						Collections.singletonMap(HttpHeaders.STATUS_CODE, HttpStatus.GATEWAY_TIMEOUT));
			}

		});
		gateway.setErrorChannel(errorChannel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(response.getStatus()).isEqualTo(504);
	}

	@Test
	public void timeoutErrorFlowTimeout() throws Exception {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(true);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(requestChannel);
		gateway.setReplyTimeout(0);
		QueueChannel errorChannel = new QueueChannel();
		gateway.setErrorChannel(errorChannel);
		gateway.setStatusCodeExpression(new LiteralExpression("501"));
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("GET");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = requestChannel.receive(0);
		assertThat(message).isNotNull();
		assertThat(response.getStatus()).isEqualTo(501);
		assertThat(response.getContentAsString()).contains("from error channel");
	}

	@Test
	public void testMultipart() throws Exception {
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		MultipartResolver multipartResolver = mock();
		gateway.setMultipartResolver(multipartResolver);
		gateway.setRequestChannel(new NullChannel());
		gateway.setRequestPayloadTypeClass(String.class);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContentType("multipart/form-data");
		request.setContent("hello".getBytes());
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);

		verify(multipartResolver).isMultipart(any(HttpServletRequest.class));
	}

	@Test
	void multipartCleanedUpAfterSuccessfulRequest() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		gateway.handleRequest(request, new MockHttpServletResponse());

		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void multipartCleanedUpWhenFlowThrows() throws Exception {
		MultipartResolver multipartResolver = mock();
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(message -> {
			throw new IllegalStateException("flow failure");
		});
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, true, requestChannel);
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gateway.handleRequest(request, new MockHttpServletResponse()))
				.havingRootCause()
				.isInstanceOf(IllegalStateException.class)
				.withMessage("flow failure");

		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void flowFailureNotMaskedByCleanupFailure() throws Exception {
		MultipartResolver multipartResolver = mock();
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(message -> {
			throw new IllegalStateException("flow failure");
		});
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, true, requestChannel);
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);
		doThrow(new IllegalStateException("cleanup failure")).when(multipartResolver).cleanupMultipart(resolvedRequest);

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gateway.handleRequest(request, new MockHttpServletResponse()))
				.havingRootCause()
				.isInstanceOf(IllegalStateException.class)
				.withMessage("flow failure");

		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void multipartCleanedUpWhenEndpointStopped() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		gateway.stop();
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);
		MockHttpServletResponse response = new MockHttpServletResponse();

		gateway.handleRequest(request, response);

		assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void multipartCleanedUpWhenRequestEntityFails() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		gateway.setRequestPayloadTypeClass(Date.class);
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		assertThatExceptionOfType(MessagingException.class)
				.isThrownBy(() -> gateway.handleRequest(request, new MockHttpServletResponse()))
				.withMessageContaining("no suitable HttpMessageConverter");

		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void upstreamResolvedMultipartNotCleanedUp() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
		request.setContentType("multipart/form-data");

		gateway.handleRequest(request, new MockHttpServletResponse());

		verify(multipartResolver, never()).cleanupMultipart(any());
	}

	@Test
	void nonMultipartRequestNotCleanedUp() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/test");
		request.setContentType("text/plain");
		request.setContent("hello".getBytes());

		gateway.handleRequest(request, new MockHttpServletResponse());

		verify(multipartResolver, never()).resolveMultipart(any());
		verify(multipartResolver, never()).cleanupMultipart(any());
	}

	@Test
	void cleanupFailureDoesNotBreakResponse() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingMessagingGateway gateway = multipartGateway(multipartResolver, false, new NullChannel());
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);
		doThrow(new IllegalStateException("cleanup failure")).when(multipartResolver).cleanupMultipart(resolvedRequest);
		MockHttpServletResponse response = new MockHttpServletResponse();

		gateway.handleRequest(request, response);

		assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	public void deleteRequestBodyIgnored() throws Exception {
		QueueChannel channel = new QueueChannel();
		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(false);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setRequestChannel(channel);
		gateway.afterPropertiesSet();
		gateway.start();

		MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/delete");
		request.setContent("This content is ignored for DELETE".getBytes());
		request.setParameter("one", "1");
		request.addParameter("two", "2");
		MockHttpServletResponse response = new MockHttpServletResponse();
		gateway.handleRequest(request, response);
		Message<?> message = channel.receive(0);
		assertThat(message).isNotNull();
		assertThat(message.getPayload()).isNotNull();
		assertThat(message.getPayload().getClass()).isEqualTo(LinkedMultiValueMap.class);
		@SuppressWarnings("unchecked")
		LinkedMultiValueMap<String, String> map = (LinkedMultiValueMap<String, String>) message.getPayload();
		List<String> oneValues = map.get("one");
		List<String> twoValues = map.get("two");
		assertThat(oneValues).containsExactly("1");
		assertThat(twoValues).containsExactly("2");
	}

	private HttpRequestHandlingMessagingGateway multipartGateway(MultipartResolver multipartResolver,
			boolean expectReply, MessageChannel requestChannel) {

		HttpRequestHandlingMessagingGateway gateway = new HttpRequestHandlingMessagingGateway(expectReply);
		gateway.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		gateway.setMultipartResolver(multipartResolver);
		gateway.setRequestChannel(requestChannel);
		gateway.setRequestPayloadTypeClass(String.class);
		gateway.afterPropertiesSet();
		gateway.start();
		return gateway;
	}

	private static class ContentTypeCheckingMockHttpServletResponse extends MockHttpServletResponse {

		private final List<String> contentTypeList = new ArrayList<>();

		@Override
		public void setHeader(@Nullable String name, @Nullable String value) {
			if ("Content-Type".equalsIgnoreCase(name)) {
				this.contentTypeList.add(value);
			}
			super.setHeader(name, value);
		}

		@Override
		public void addHeader(String name, String value) {
			if ("Content-Type".equalsIgnoreCase(name)) {
				this.contentTypeList.add(value);
			}
			super.addHeader(name, value);
		}

		public List<String> getContentTypeList() {
			return contentTypeList;
		}

	}

	private static class TestHttpMessageConverter extends AbstractHttpMessageConverter<Exception> {

		TestHttpMessageConverter() {
			setSupportedMediaTypes(List.of(MediaType.ALL));
		}

		@Override
		protected Exception readInternal(Class<? extends Exception> clazz, HttpInputMessage inputMessage)
				throws HttpMessageNotReadableException {

			return null;
		}

		@Override
		protected boolean supports(Class<?> clazz) {
			return true;
		}

		@Override
		protected void writeInternal(Exception t, HttpOutputMessage outputMessage)
				throws IOException, HttpMessageNotWritableException {
			new PrintWriter(outputMessage.getBody()).append(t.getCause().getMessage()).flush();
		}

	}

	@SuppressWarnings("serial")
	public static class TestBean implements Serializable {

		String name;

		int age;

		public void setName(String name) {
			this.name = name;
		}

		public void setAge(int age) {
			this.age = age;
		}

		public String getName() {
			return name;
		}

		public int getAge() {
			return age;
		}

	}

}
