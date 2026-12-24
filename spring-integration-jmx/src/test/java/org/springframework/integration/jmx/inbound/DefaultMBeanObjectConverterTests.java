/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.jmx.inbound;

import java.time.Duration;

import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.map;

/**
 * @author Yingzi Zhang
 *
 * @since 7.1.5
 */
class DefaultMBeanObjectConverterTests {

	@Test
	void attributeErrorWithCircularCauseChainIsConverted() throws Exception {
		MBeanServer server = MBeanServerFactory.newMBeanServer();
		ObjectName name = new ObjectName("org.springframework.integration.jmx:type=CircularCause");
		server.registerMBean(new CircularCause(), name);
		DefaultMBeanObjectConverter converter = new DefaultMBeanObjectConverter();

		Object converted = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2),
				() -> converter.convert(server, server.getObjectInstance(name)));

		assertThat(converted)
				.asInstanceOf(map(String.class, Object.class))
				.containsEntry("Value", "java.lang.IllegalStateException[first]");
	}

	public interface CircularCauseMBean {

		String getValue();

	}

	public static class CircularCause implements CircularCauseMBean {

		@Override
		public String getValue() {
			IllegalStateException first = new IllegalStateException("first");
			first.initCause(new IllegalArgumentException("second", first));
			throw first;
		}

	}

}
