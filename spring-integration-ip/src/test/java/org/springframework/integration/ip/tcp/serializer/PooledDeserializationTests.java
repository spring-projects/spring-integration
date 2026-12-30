/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ip.tcp.serializer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.integration.test.util.TestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.fail;

/**
 * @author Gary Russell
 * @author Glenn Renfro
 *
 * @since 4.3
 *
 */
public class PooledDeserializationTests {

	@Test
	public void testCRLF() throws IOException {
		ByteArrayCrLfSerializer deser = new ByteArrayCrLfSerializer();
		deser.setPoolSize(2);
		ByteArrayInputStream bais = new ByteArrayInputStream("foo\r\n".getBytes());
		for (int i = 0; i < 5; i++) {
			bais.reset();
			byte[] bytes = deser.deserialize(bais);
			assertThat(new String(bytes)).isEqualTo("foo");
		}
		try {
			deser.deserialize(bais);
			fail("Expected SoftEndOfStreamException");
		}
		catch (SoftEndOfStreamException e) {
			// expected
		}
		assertThat(TestUtils.<Set<?>>getPropertyValue(deser, "pool.allocated").size())
				.isEqualTo(1);
		assertThat(TestUtils.<Set<?>>getPropertyValue(deser, "pool.inUse")).isEmpty();
	}

	@Test
	public void testRawMaxMessageSizeEqualDontReturnPooledItem() throws IOException {
		ByteArrayRawSerializer deser = new ByteArrayRawSerializer();
		deser.setPoolSize(2);
		deser.setMaxMessageSize(3);
		ByteArrayInputStream bais = new ByteArrayInputStream("foo".getBytes());
		byte[] bytes = deser.deserialize(bais);
		assertThat(new String(bytes)).isEqualTo("foo");
		assertThat(TestUtils.<Set<?>>getPropertyValue(deser, "pool.allocated").size())
				.isEqualTo(1);
		assertThat(TestUtils.<Set<?>>getPropertyValue(deser, "pool.inUse")).isEmpty();
		assertThat(TestUtils.<Set<?>>getPropertyValue(deser, "pool.allocated").iterator().next())
				.isNotSameAs(bytes);
	}

	@Test
	void eventBufferIsNotAffectedByPooledBufferReuse() throws IOException {
		ByteArrayCrLfSerializer deser = new ByteArrayCrLfSerializer();
		deser.setPoolSize(1);
		deser.setMaxMessageSize(5);
		List<TcpDeserializationExceptionEvent> events = new ArrayList<>();
		deser.setApplicationEventPublisher(event -> events.add((TcpDeserializationExceptionEvent) event));

		assertThatIOException()
				.isThrownBy(() -> deser.deserialize(new ByteArrayInputStream("ab".getBytes())));
		assertThatIOException()
				.isThrownBy(() -> deser.deserialize(new ByteArrayInputStream("test_test".getBytes())));
		assertThat(new String(deser.deserialize(new ByteArrayInputStream("xyz\r\n".getBytes()))))
				.isEqualTo("xyz");

		assertThat(events).hasSize(2);
		assertThat(events.get(0).getOffset()).isEqualTo(2);
		assertThat(events.get(0).getBuffer()).isEqualTo("ab".getBytes());
		assertThat(events.get(1).getOffset()).isEqualTo(5);
		assertThat(events.get(1).getBuffer()).isEqualTo("test_".getBytes());
		assertThat(events.get(0).getBuffer()).isNotSameAs(events.get(1).getBuffer());
	}

}
