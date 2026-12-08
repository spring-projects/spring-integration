/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.http.inbound;

import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.http.Cookie;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.Test;

import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.http.HttpStatus;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.channel.NullChannel;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.handler.AbstractReplyProducingMessageHandler;
import org.springframework.integration.http.AbstractHttpInboundTests;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.validation.Errors;
import org.springframework.validation.ObjectError;
import org.springframework.web.multipart.MultipartResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * @author Mark Fisher
 * @author Gary Russell
 * @author Gunnar Hillert
 * @author Biju Kunjummen
 * @author Artem Bilan
 * @author Anthony Schweigard
 * @author Glenn Renfro
 *
 * @since 2.0
 */
public class HttpRequestHandlingControllerTests extends AbstractHttpInboundTests implements TestApplicationContextAware {

	@Test
	public void sendOnly() {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingController controller = new HttpRequestHandlingController(false);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");

		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("foo");
		assertThat(modelAndView.getModel().size()).isEqualTo(0);
		Message<?> requestMessage = requestChannel.receive(0);
		assertThat(requestMessage).isNotNull();
		assertThat(requestMessage.getPayload()).isEqualTo("hello");
	}

	@Test
	public void sendOnlyViewExpression() {
		QueueChannel requestChannel = new QueueChannel();
		HttpRequestHandlingController controller = new HttpRequestHandlingController(false);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		Expression viewExpression = new SpelExpressionParser().parseExpression("'baz'");
		controller.setViewExpression(viewExpression);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");

		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("baz");
		assertThat(modelAndView.getModel().size()).isEqualTo(0);
		Message<?> requestMessage = requestChannel.receive(0);
		assertThat(requestMessage).isNotNull();
		assertThat(requestMessage.getPayload()).isEqualTo("hello");
	}

	@Test
	public void requestReply() {
		DirectChannel requestChannel = new DirectChannel();
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString().toUpperCase();
			}
		};
		requestChannel.subscribe(handler);
		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");
		request.setContent("hello".getBytes()); //For Spring 3.0.7.RELEASE the Content must be set,

		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("foo");
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Object reply = modelAndView.getModel().get("reply");
		assertThat(reply).isNotNull();
		assertThat(reply).isEqualTo("HELLO");
	}

	@Test
	public void requestReplyViewExpressionString() {
		DirectChannel requestChannel = new DirectChannel();
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Message<String> handleRequestMessage(Message<?> requestMessage) {
				return MessageBuilder.withPayload("foo")
						.setHeader("bar", "baz").build();
			}
		};
		requestChannel.subscribe(handler);
		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		Expression viewExpression = new SpelExpressionParser().parseExpression("headers['bar']");
		controller.setViewExpression(viewExpression);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());
		request.setContentType("text/plain");
		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("baz");
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Object reply = modelAndView.getModel().get("reply");
		assertThat(reply).isNotNull();
		assertThat(reply).isEqualTo("foo");
	}

	@Test
	public void requestReplyViewExpressionView() {
		final View view = mock(View.class);
		DirectChannel requestChannel = new DirectChannel();
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Message<String> handleRequestMessage(Message<?> requestMessage) {
				return MessageBuilder.withPayload("foo")
						.setHeader("bar", view).build();
			}
		};
		requestChannel.subscribe(handler);
		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		Expression viewExpression = new SpelExpressionParser().parseExpression("headers['bar']");
		controller.setViewExpression(viewExpression);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());
		request.setContentType("text/plain");
		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getView()).isSameAs(view);
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Object reply = modelAndView.getModel().get("reply");
		assertThat(reply).isNotNull();
		assertThat(reply).isEqualTo("foo");
	}

	@Test
	public void requestReplyWithCustomReplyKey() {
		DirectChannel requestChannel = new DirectChannel();
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString().toUpperCase();
			}
		};
		requestChannel.subscribe(handler);
		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.setReplyKey("myReply");
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("howdy".getBytes());

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");

		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("foo");
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		assertThat(modelAndView.getModel().get("reply")).isNull();
		Object reply = modelAndView.getModel().get("myReply");
		assertThat(reply).isEqualTo("HOWDY");
	}

	@Test
	public void requestReplyWithFullMessageInModel() {
		DirectChannel requestChannel = new DirectChannel();
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString().toUpperCase();
			}
		};
		requestChannel.subscribe(handler);
		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.setExtractReplyPayload(false);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("abc".getBytes());

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");

		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getViewName()).isEqualTo("foo");
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Object reply = modelAndView.getModel().get("reply");
		assertThat(reply).isNotNull();
		assertThat(reply instanceof Message<?>).isTrue();
		assertThat(((Message<?>) reply).getPayload()).isEqualTo("ABC");
	}

	@Test
	public void testSendWithError() {
		QueueChannel requestChannel = new QueueChannel() {

			@Override
			protected boolean doSend(Message<?> message, long timeout) {
				throw new RuntimeException("Planned");
			}
		};
		HttpRequestHandlingController controller = new HttpRequestHandlingController(false);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());
		request.setContentType("text/plain");
		MockHttpServletResponse response = new MockHttpServletResponse();
		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Errors errors = (Errors) modelAndView.getModel().get("errors");
		assertThat(errors.getErrorCount()).isEqualTo(1);
		ObjectError error = errors.getAllErrors().get(0);
		assertThat(error.getArguments()).hasSize(2);
		assertThat(((String) error.getArguments()[1]).startsWith("failed to send Message"))
				.as("Wrong message: " + error).isTrue();
	}

	@Test
	public void shutDown() {
		DirectChannel requestChannel = new DirectChannel();
		final CountDownLatch latch1 = new CountDownLatch(1);
		final CountDownLatch latch2 = new CountDownLatch(1);
		AbstractReplyProducingMessageHandler handler = new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				try {
					latch2.countDown();
					// hold up an active thread, so we can verify the count and that it completes ok
					latch1.await(10, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return requestMessage.getPayload().toString().toUpperCase();
			}
		};
		requestChannel.subscribe(handler);
		final HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.afterPropertiesSet();
		controller.start();

		final MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());

		//request.setContentType("text/plain"); //Works in Spring 3.1.2.RELEASE but NOT in 3.0.7.RELEASE
		//Instead do:
		request.addHeader("Content-Type", "text/plain");

		MockHttpServletResponse response = new MockHttpServletResponse();
		final AtomicInteger active = new AtomicInteger();
		final AtomicBoolean expected503 = new AtomicBoolean();
		ExecutorService executorService = Executors.newSingleThreadExecutor();
		executorService.execute(() -> {
			try {
				// wait for the active thread
				latch2.await(10, TimeUnit.SECONDS);
			}
			catch (InterruptedException e1) {
				Thread.currentThread().interrupt();
			}
			// start the shutdown
			active.set(controller.beforeShutdown());
			try {
				MockHttpServletResponse response1 = new MockHttpServletResponse();
				controller.handleRequest(request, response1);
				expected503.set(response1.getStatus() == HttpStatus.SERVICE_UNAVAILABLE.value());
				latch1.countDown();
			}
			catch (Exception e) {
				LogFactory.getLog(getClass()).error("Async handleRequest failed", e);
			}
		});
		ModelAndView modelAndView = controller.handleRequest(request, response);
		// verify we get a 503 after shutdown starts
		assertThat(active.get()).isEqualTo(1);
		assertThat(expected503.get()).isTrue();
		// verify the active request still processed ok
		assertThat(modelAndView.getViewName()).isEqualTo("foo");
		assertThat(modelAndView.getModel().size()).isEqualTo(1);
		Object reply = modelAndView.getModel().get("reply");
		assertThat(reply).isNotNull();
		assertThat(reply).isEqualTo("HELLO");
		executorService.shutdown();
	}

	@Test
	public void handleRequestDuplicateCookies() {
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(new AbstractReplyProducingMessageHandler() {

			@Override
			protected Object handleRequestMessage(Message<?> requestMessage) {
				return requestMessage.getPayload().toString();
			}
		});

		HttpRequestHandlingController controller = new HttpRequestHandlingController(true);
		controller.setErrorsKey("errors");
		controller.setRequestChannel(requestChannel);
		controller.setViewName("foo");
		controller.setReplyKey("cookiesReply");
		controller.setExtractReplyPayload(true);
		controller.setPayloadExpression(new SpelExpressionParser().parseExpression("#cookies['c1'][0].value"));
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.afterPropertiesSet();
		controller.start();

		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContent("hello".getBytes());
		request.addHeader("Content-Type", "text/plain");
		request.setCookies(new Cookie("c1", "first"), new Cookie("c1", "last"));

		MockHttpServletResponse response = new MockHttpServletResponse();

		ModelAndView modelAndView = controller.handleRequest(request, response);
		assertThat(modelAndView.getModelMap()).doesNotContainKey("errors");
		assertThat(modelAndView.getModelMap()).containsKey("cookiesReply");
		assertThat(modelAndView.getModelMap()).containsEntry("cookiesReply", "first");
	}

	@Test
	void multipartCleanedUpAfterSuccessfulRequest() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingController controller = multipartController(multipartResolver, false, new NullChannel());
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		controller.handleRequest(request, new MockHttpServletResponse());

		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void multipartCleanedUpWhenFlowThrows() throws Exception {
		MultipartResolver multipartResolver = mock();
		DirectChannel requestChannel = new DirectChannel();
		requestChannel.subscribe(message -> {
			throw new IllegalStateException("flow failure");
		});
		HttpRequestHandlingController controller = multipartController(multipartResolver, true, requestChannel);
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		ModelAndView modelAndView = controller.handleRequest(request, new MockHttpServletResponse());

		assertThat(modelAndView.getModel()).containsKey("errors");
		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void multipartCleanedUpWhenRequestEntityFails() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingController controller = multipartController(multipartResolver, false, new NullChannel());
		controller.setRequestPayloadTypeClass(Date.class);
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);

		ModelAndView modelAndView = controller.handleRequest(request, new MockHttpServletResponse());

		assertThat(modelAndView.getModel()).containsKey("errors");
		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void cleanupFailureDoesNotBreakResponse() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingController controller = multipartController(multipartResolver, false, new NullChannel());
		MockHttpServletRequest request = unresolvedMultipartRequest();
		MockMultipartHttpServletRequest resolvedRequest = resolvedMultipartRequest(multipartResolver, request);
		doThrow(new IllegalStateException("cleanup failure")).when(multipartResolver).cleanupMultipart(resolvedRequest);

		ModelAndView modelAndView = controller.handleRequest(request, new MockHttpServletResponse());

		assertThat(modelAndView.getModel()).doesNotContainKey("errors");
		assertThat(modelAndView.getViewName()).isEqualTo("view");
		verify(multipartResolver).cleanupMultipart(resolvedRequest);
	}

	@Test
	void upstreamResolvedMultipartNotCleanedUp() throws Exception {
		MultipartResolver multipartResolver = mock();
		HttpRequestHandlingController controller = multipartController(multipartResolver, false, new NullChannel());
		MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
		request.setContentType("multipart/form-data");

		controller.handleRequest(request, new MockHttpServletResponse());

		verify(multipartResolver, never()).cleanupMultipart(any());
	}

	private HttpRequestHandlingController multipartController(MultipartResolver multipartResolver,
			boolean expectReply, MessageChannel requestChannel) {

		HttpRequestHandlingController controller = new HttpRequestHandlingController(expectReply);
		controller.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		controller.setMultipartResolver(multipartResolver);
		controller.setRequestChannel(requestChannel);
		controller.setRequestPayloadTypeClass(String.class);
		controller.setViewName("view");
		controller.afterPropertiesSet();
		controller.start();
		return controller;
	}

}
