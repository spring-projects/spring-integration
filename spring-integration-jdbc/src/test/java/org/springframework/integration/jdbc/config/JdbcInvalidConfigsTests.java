/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jdbc.config;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.parsing.BeanDefinitionParsingException;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.core.io.ByteArrayResource;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * @author Yingzi Zhang
 *
 * @since 7.1.5
 */
class JdbcInvalidConfigsTests {

	@Test
	void inboundChannelAdapterWithoutDataSourceOrJdbcOperations() {
		assertExactlyOneOfDataSourceOrJdbcOperations("""
				<int-jdbc:inbound-channel-adapter channel="target" query="select 1">
					<int:poller fixed-delay="1000"/>
				</int-jdbc:inbound-channel-adapter>
				""", "inbound-channel-adapter");
	}

	@Test
	void outboundChannelAdapterWithoutDataSourceOrJdbcOperations() {
		assertExactlyOneOfDataSourceOrJdbcOperations("""
				<int-jdbc:outbound-channel-adapter channel="target" query="insert into item values (:payload)"/>
				""", "outbound-channel-adapter");
	}

	@Test
	void outboundGatewayWithoutDataSourceOrJdbcOperations() {
		assertExactlyOneOfDataSourceOrJdbcOperations("""
				<int-jdbc:outbound-gateway request-channel="target" update="update item set status = 1"/>
				""", "outbound-gateway");
	}

	@Test
	void messageStoreWithoutDataSourceOrJdbcOperations() {
		assertExactlyOneOfDataSourceOrJdbcOperations("""
				<int-jdbc:message-store id="messageStore"/>
				""", "message-store");
	}

	private static void assertExactlyOneOfDataSourceOrJdbcOperations(String component, String componentName) {
		// Load context from a String to avoid IDEs reporting the invalid configuration
		String badContext = """
				<?xml version="1.0" encoding="UTF-8"?>
				<beans xmlns="http://www.springframework.org/schema/beans"
						xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
						xmlns:int="http://www.springframework.org/schema/integration"
						xmlns:int-jdbc="http://www.springframework.org/schema/integration/jdbc"
						xsi:schemaLocation="http://www.springframework.org/schema/integration https://www.springframework.org/schema/integration/spring-integration.xsd
							http://www.springframework.org/schema/integration/jdbc https://www.springframework.org/schema/integration/jdbc/spring-integration-jdbc.xsd
							http://www.springframework.org/schema/beans https://www.springframework.org/schema/beans/spring-beans.xsd">

					<int:channel id="target"/>

				%s
				</beans>
				""".formatted(component);

		assertThatExceptionOfType(BeanDefinitionParsingException.class)
				.isThrownBy(() -> new GenericXmlApplicationContext(new ByteArrayResource(badContext.getBytes())))
				.withMessageContaining("Exactly one of the attributes data-source or jdbc-operations "
						+ "should be set for the JDBC " + componentName);
	}

}
