/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.amqp.config;

import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.listener.DirectMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.parsing.BeanDefinitionParsingException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.integration.amqp.channel.AbstractAmqpChannel;
import org.springframework.integration.amqp.channel.PointToPointSubscribableAmqpChannel;
import org.springframework.integration.amqp.channel.PollableAmqpChannel;
import org.springframework.integration.amqp.channel.PublishSubscribeAmqpChannel;
import org.springframework.integration.support.utils.IntegrationUtils;
import org.springframework.integration.test.util.TestUtils;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * @author Mark Fisher
 * @author Gary Russell
 * @author Glenn Renfro
 * @author Yingzi Zhang
 *
 * @since 2.1
 */
@SpringJUnitConfig
@DirtiesContext
public class AmqpChannelParserTests {

	@Autowired
	private ApplicationContext context;

	@Autowired
	private PollableAmqpChannel pollableWithEP;

	@Autowired
	private PointToPointSubscribableAmqpChannel withEP;

	@Autowired
	private PublishSubscribeAmqpChannel pubSubWithEP;

	@Test
	public void interceptor() {
		MessageChannel channel = context.getBean("channelWithInterceptor", MessageChannel.class);
		List<?> interceptorList = TestUtils.getPropertyValue(channel, "interceptors.interceptors");
		assertThat(interceptorList).hasSize(1);
		assertThat(interceptorList.get(0).getClass()).isEqualTo(TestInterceptor.class);
		assertThat(TestUtils.<Integer>getPropertyValue(
				TestUtils.getPropertyValue(channel, "dispatcher"), "maxSubscribers").intValue())
				.isEqualTo(Integer.MAX_VALUE);
		channel = context.getBean("pubSub", MessageChannel.class);
		Object mbf = context.getBean(IntegrationUtils.INTEGRATION_MESSAGE_BUILDER_FACTORY_BEAN_NAME);
		assertThat(TestUtils.<Object>getPropertyValue(channel, "container.messageListener.messageBuilderFactory"))
				.isSameAs(mbf);
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "container.missingQueuesFatal")).isTrue();
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "container.transactional")).isFalse();
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "amqpTemplate.transactional")).isFalse();
		assertThat(TestUtils.<SimpleMessageListenerContainer>getPropertyValue(channel, "container"))
				.isInstanceOf(SimpleMessageListenerContainer.class);
	}

	@Test
	public void subscriberLimit() {
		MessageChannel channel = context.getBean("channelWithSubscriberLimit", MessageChannel.class);
		assertThat(TestUtils.<Integer>getPropertyValue(
				TestUtils.getPropertyValue(channel, "dispatcher"), "maxSubscribers").intValue())
				.isEqualTo(1);
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "container.missingQueuesFatal")).isFalse();
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "container.transactional")).isFalse();
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "amqpTemplate.transactional")).isTrue();
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "extractPayload")).isFalse();
		assertThat(TestUtils.<DirectMessageListenerContainer>getPropertyValue(channel, "container"))
				.isInstanceOf(DirectMessageListenerContainer.class);
		assertThat(TestUtils.<Integer>getPropertyValue(channel, "container.consumersPerQueue")).isEqualTo(2);
	}

	@Test
	public void batchSize() {
		MessageChannel channel = context.getBean("pubSub", MessageChannel.class);
		assertThat(TestUtils.<Integer>getPropertyValue(channel, "container.batchSize")).isEqualTo(5);
	}

	@Test
	public void batchSizeNotAllowedWithConsumersPerQueue() {
		String badContext = """
				<?xml version="1.0" encoding="UTF-8"?>
				<beans xmlns="http://www.springframework.org/schema/beans"
						xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
						xmlns:amqp="http://www.springframework.org/schema/integration/amqp"
						xsi:schemaLocation="http://www.springframework.org/schema/integration/amqp https://www.springframework.org/schema/integration/amqp/spring-integration-amqp.xsd
							http://www.springframework.org/schema/beans https://www.springframework.org/schema/beans/spring-beans.xsd">

					<amqp:channel id="channel" consumers-per-queue="2" batch-size="5"/>

				</beans>
				""";
		Resource resource = new ByteArrayResource(badContext.getBytes());
		assertThatExceptionOfType(BeanDefinitionParsingException.class)
				.isThrownBy(() -> new GenericXmlApplicationContext(resource))
				.withMessageStartingWith("Configuration problem: 'batch-size' is not allowed with 'consumers-per-queue'");
	}

	@Test
	public void testMapping() {
		checkExtract(this.pollableWithEP);
		checkExtract(this.withEP);
		checkExtract(this.pubSubWithEP);
		assertThat(TestUtils.<MessageDeliveryMode>getPropertyValue(this.withEP, "defaultDeliveryMode"))
				.isEqualTo(MessageDeliveryMode.NON_PERSISTENT);
		assertThat(TestUtils.<Boolean>getPropertyValue(this.withEP, "headersMappedLast")).isFalse();
		assertThat(TestUtils.<Object>getPropertyValue(this.pollableWithEP, "defaultDeliveryMode")).isNull();
		assertThat(TestUtils.<Boolean>getPropertyValue(this.pollableWithEP, "headersMappedLast")).isTrue();
	}

	private void checkExtract(AbstractAmqpChannel channel) {
		assertThat(TestUtils.getPropertyValue(channel, "outboundHeaderMapper").toString())
				.contains("Mock for AmqpHeaderMapper");
		assertThat(TestUtils.getPropertyValue(channel, "inboundHeaderMapper").toString())
				.contains("Mock for AmqpHeaderMapper");
		assertThat(TestUtils.<Boolean>getPropertyValue(channel, "extractPayload")).isTrue();
	}

	private static class TestInterceptor implements ChannelInterceptor {

	}

}
