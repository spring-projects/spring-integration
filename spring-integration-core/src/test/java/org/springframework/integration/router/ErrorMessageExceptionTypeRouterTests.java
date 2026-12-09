/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.router;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.integration.MessageRejectedException;
import org.springframework.integration.channel.QueueChannel;
import org.springframework.integration.test.support.TestApplicationContextAware;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.MessageHandlingException;
import org.springframework.messaging.PollableChannel;
import org.springframework.messaging.support.ErrorMessage;
import org.springframework.messaging.support.GenericMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * @author Mark Fisher
 * @author Oleg Zhurakousky
 * @author Artem Bilan
 * @author Pavan Solanki
 */
public class ErrorMessageExceptionTypeRouterTests implements TestApplicationContextAware {

	private final TestUtils.TestApplicationContext context = TestUtils.createTestApplicationContext();

	private final QueueChannel illegalArgumentChannel = new QueueChannel();

	private final QueueChannel runtimeExceptionChannel = new QueueChannel();

	private final QueueChannel messageHandlingExceptionChannel = new QueueChannel();

	private final QueueChannel messageDeliveryExceptionChannel = new QueueChannel();

	private final QueueChannel defaultChannel = new QueueChannel();

	@BeforeEach
	public void prepare() {
		this.context.registerBean("illegalArgumentChannel", this.illegalArgumentChannel);
		this.context.registerBean("runtimeExceptionChannel", this.runtimeExceptionChannel);
		this.context.registerBean("messageHandlingExceptionChannel", this.messageHandlingExceptionChannel);
		this.context.registerBean("messageDeliveryExceptionChannel", this.messageDeliveryExceptionChannel);
		this.context.registerBean("defaultChannel", this.defaultChannel);
		this.context.refresh();
	}

	@AfterEach
	public void terDown() {
		this.context.close();
	}

	@Test
	public void mostSpecificCause() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(illegalArgumentChannel.receive(1000)).isNotNull();
		assertThat(defaultChannel.receive(0)).isNull();
		assertThat(runtimeExceptionChannel.receive(0)).isNull();
		assertThat(messageHandlingExceptionChannel.receive(0)).isNull();
	}

	@Test
	public void fallbackToNextMostSpecificCause() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(runtimeExceptionChannel.receive(1000)).isNotNull();
		assertThat(illegalArgumentChannel.receive(0)).isNull();
		assertThat(defaultChannel.receive(0)).isNull();
		assertThat(messageHandlingExceptionChannel.receive(0)).isNull();
	}

	@Test
	public void fallbackToErrorMessageType() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(messageHandlingExceptionChannel.receive(1000)).isNotNull();
		assertThat(runtimeExceptionChannel.receive(0)).isNull();
		assertThat(illegalArgumentChannel.receive(0)).isNull();
		assertThat(defaultChannel.receive(0)).isNull();
	}

	@Test
	public void fallbackToDefaultChannel() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setApplicationContext(this.context);
		router.setBeanFactory(TestUtils.createTestApplicationContext());
		router.setDefaultOutputChannel(defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(defaultChannel.receive(1000)).isNotNull();
		assertThat(runtimeExceptionChannel.receive(0)).isNull();
		assertThat(illegalArgumentChannel.receive(0)).isNull();
		assertThat(messageHandlingExceptionChannel.receive(0)).isNull();
	}

	@Test
	public void noMatchAndNoDefaultChannel() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setApplicationContext(this.context);
		router.setBeanFactory(TestUtils.createTestApplicationContext());
		router.setChannelMapping(MessageDeliveryException.class.getName(), "messageDeliveryExceptionChannel");
		router.setResolutionRequired(true);
		router.setBeanName("fooRouter");
		router.afterPropertiesSet();

		try {
			router.handleMessage(message);
			fail("MessageDeliveryException expected");
		}
		catch (Exception e) {
			assertThat(e).isInstanceOf(MessageDeliveryException.class);
			assertThat(e.getMessage()).contains("'fooRouter'");
		}
	}

	@Test
	public void exceptionPayloadButNotErrorMessage() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		Message<?> message = new GenericMessage<Exception>(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(illegalArgumentChannel.receive(1000)).isNotNull();
		assertThat(defaultChannel.receive(0)).isNull();
		assertThat(runtimeExceptionChannel.receive(0)).isNull();
		assertThat(messageHandlingExceptionChannel.receive(0)).isNull();
	}

	@Test
	public void intermediateCauseHasNoMappingButMostSpecificCauseDoes() {
		Message<?> failedMessage = new GenericMessage<>("foo");
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		RuntimeException middleCause = new RuntimeException(rootCause);
		MessageHandlingException error = new MessageHandlingException(failedMessage, "failed", middleCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(illegalArgumentChannel.receive(1000)).isNotNull();
		assertThat(defaultChannel.receive(0)).isNull();
		assertThat(runtimeExceptionChannel.receive(0)).isNull();
		assertThat(messageHandlingExceptionChannel.receive(0)).isNull();
	}

	@Test
	public void testHierarchicalMapping() {
		IllegalArgumentException rootCause = new IllegalArgumentException("bad argument");
		MessageHandlingException error =
				new MessageRejectedException(new GenericMessage<Object>("foo"), "failed", rootCause);
		ErrorMessage message = new ErrorMessage(error);
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(MessageHandlingException.class.getName(), "messageHandlingExceptionChannel");
		router.setDefaultOutputChannel(defaultChannel);
		router.afterPropertiesSet();

		router.handleMessage(message);

		assertThat(messageHandlingExceptionChannel.receive(1000)).isNotNull();
		assertThat(defaultChannel.receive(0)).isNull();
	}

	@Test
	public void testInvalidMapping() {
		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setApplicationContext(this.context);
		router.setBeanFactory(TEST_INTEGRATION_CONTEXT);
		router.afterPropertiesSet();
		try {
			router.setChannelMapping("foo", "fooChannel");
			fail("IllegalStateException expected");
		}
		catch (Exception e) {
			assertThat(e).isInstanceOf(IllegalStateException.class);
			assertThat(e.getCause()).isInstanceOf(ClassNotFoundException.class);
		}
	}

	@Test
	public void testLateClassBinding() {
		AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(Config.class);
		ctx.getBean(ErrorMessageExceptionTypeRouter.class)
				.handleMessage(new GenericMessage<>(new NullPointerException()));
		assertThat(ctx.getBean("channel", PollableChannel.class).receive(0)).isNotNull();
		ctx.close();
	}

	@Test
	public void circularCauseChainRoutesToMostSpecificMappedCause() {
		RuntimeException outer = new RuntimeException("outer error");
		IllegalArgumentException inner = new IllegalArgumentException("bad argument", outer);
		outer.initCause(inner);
		ErrorMessage message = new ErrorMessage(outer);

		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		List<Object> channelKeys = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
				() -> router.getChannelKeys(message));
		assertThat(channelKeys).containsExactly(IllegalArgumentException.class.getName());

		Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), () -> router.handleMessage(message));
		assertThat(this.illegalArgumentChannel.receive(1000)).isNotNull();
		assertThat(this.runtimeExceptionChannel.receive(0)).isNull();
		assertThat(this.defaultChannel.receive(0)).isNull();
	}

	@Test
	public void selfReferentialCauseChainTerminates() {
		@SuppressWarnings("serial")
		RuntimeException selfReferencing = new RuntimeException("self cycle") {

			@Override
			public synchronized Throwable getCause() {
				return this;
			}

		};
		ErrorMessage message = new ErrorMessage(selfReferencing);

		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		List<Object> channelKeys = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
				() -> router.getChannelKeys(message));
		assertThat(channelKeys).containsExactly(RuntimeException.class.getName());
	}

	@Test
	public void circularCauseChainWithNonCyclicPrefixTerminates() {
		RuntimeException cycleStart = new RuntimeException("cycle start");
		IllegalArgumentException cycleMember = new IllegalArgumentException("cycle member", cycleStart);
		cycleStart.initCause(cycleMember);
		Exception outerPrefix = new Exception("outer prefix", cycleStart);
		ErrorMessage message = new ErrorMessage(outerPrefix);

		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.afterPropertiesSet();

		List<Object> channelKeys = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
				() -> router.getChannelKeys(message));
		assertThat(channelKeys).containsExactly(IllegalArgumentException.class.getName());
	}

	@Test
	public void circularCauseChainWithNoMatchFallsBackToDefaultChannel() {
		Exception outer = new Exception("outer error");
		Exception inner = new Exception("inner error", outer);
		outer.initCause(inner);
		ErrorMessage message = new ErrorMessage(outer);

		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.setDefaultOutputChannel(this.defaultChannel);
		router.afterPropertiesSet();

		List<Object> channelKeys = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
				() -> router.getChannelKeys(message));
		assertThat(channelKeys).isNull();

		Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), () -> router.handleMessage(message));
		assertThat(this.defaultChannel.receive(1000)).isNotNull();
		assertThat(this.illegalArgumentChannel.receive(0)).isNull();
	}

	@Test
	public void causeChainWithEqualDistinctThrowablesTraversesToMostSpecificCause() {
		IllegalArgumentException rootCause = new IllegalArgumentException("deep root cause");
		RuntimeException middleWrapper = new EqualByMessageRuntimeException("same message", rootCause);
		RuntimeException outerWrapper = new EqualByMessageRuntimeException("same message", middleWrapper);
		ErrorMessage message = new ErrorMessage(outerWrapper);

		ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
		router.setBeanFactory(this.context);
		router.setApplicationContext(this.context);
		router.setChannelMapping(RuntimeException.class.getName(), "runtimeExceptionChannel");
		router.setChannelMapping(IllegalArgumentException.class.getName(), "illegalArgumentChannel");
		router.afterPropertiesSet();

		List<Object> channelKeys = router.getChannelKeys(message);
		assertThat(channelKeys).containsExactly(IllegalArgumentException.class.getName());
	}

	@SuppressWarnings("serial")
	private static final class EqualByMessageRuntimeException extends RuntimeException {

		private EqualByMessageRuntimeException(String message, Throwable cause) {
			super(message, cause);
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof EqualByMessageRuntimeException that
					&& Objects.equals(getMessage(), that.getMessage());
		}

		@Override
		public int hashCode() {
			return Objects.hashCode(getMessage());
		}

	}

	public static class Config {

		@Bean
		public ErrorMessageExceptionTypeRouter errorMessageExceptionTypeRouter() {
			ErrorMessageExceptionTypeRouter router = new ErrorMessageExceptionTypeRouter();
			router.setChannelMapping(NullPointerException.class.getName(), "channel");
			return router;
		}

		@Bean
		public PollableChannel channel() {
			return new QueueChannel();
		}

	}

}
