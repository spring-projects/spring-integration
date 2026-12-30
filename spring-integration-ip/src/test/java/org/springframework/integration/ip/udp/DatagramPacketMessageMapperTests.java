/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ip.udp;

import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import org.springframework.integration.ip.IpHeaders;
import org.springframework.integration.mapping.MessageMappingException;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.Message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;

/**
 * @author Gary Russell
 * @author Dave Syer
 * @author Artem Bilan
 * @author Adam Xu
 *
 * @since 2.0
 */
public class DatagramPacketMessageMapperTests {

	@Test
	public void testFromToMessageNoAckNoLengthCheck() {
		test(false, false);
	}

	@Test
	public void testFromToMessageAckNoLengthCheck() {
		test(true, false);
	}

	@Test
	public void testFromToMessageNoAckLengthCheck() {
		test(false, true);
	}

	@Test
	public void testFromToMessageAckLengthCheck() {
		test(true, true);
	}

	private void test(boolean ack, boolean lengthCheck) {
		Message<byte[]> message = MessageBuilder.withPayload("ABCD".getBytes()).build();
		DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
		mapper.setAckAddress("localhost:11111");
		mapper.setAcknowledge(ack);
		mapper.setLengthCheck(lengthCheck);
		mapper.setBeanFactory(mock());
		DatagramPacket packet = mapper.fromMessage(message);
		packet.setSocketAddress(new InetSocketAddress("localhost", 22222));
		Message<byte[]> messageOut = mapper.toMessage(packet);
		assertThat(new String(messageOut.getPayload())).isEqualTo(new String(message.getPayload()));
		if (ack) {
			assertThat(message.getHeaders().getId().toString())
					.isEqualTo(messageOut.getHeaders().get(IpHeaders.ACK_ID).toString());
		}
		assertThat(((String) messageOut.getHeaders().get(IpHeaders.HOSTNAME))).doesNotContain("localhost");
		mapper.setLookupHost(true);
		messageOut = mapper.toMessage(packet);
		assertThat(new String(messageOut.getPayload())).isEqualTo(new String(message.getPayload()));
		if (ack) {
			assertThat(message.getHeaders().getId().toString())
					.isEqualTo(messageOut.getHeaders().get(IpHeaders.ACK_ID).toString());
		}
		assertThat(((String) messageOut.getHeaders().get(IpHeaders.HOSTNAME))).contains("localhost");
	}

	@Test
	public void testAckHeaderWithMultibyteAddress() {
		Message<byte[]> message = MessageBuilder.withPayload("ABCD".getBytes()).build();
		DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
		mapper.setAckAddress("café:11111");
		mapper.setAcknowledge(true);
		mapper.setBeanFactory(mock());
		DatagramPacket packet = mapper.fromMessage(message);
		packet.setSocketAddress(new InetSocketAddress("localhost", 22222));
		Message<byte[]> messageOut = mapper.toMessage(packet);
		assertThat(messageOut.getPayload()).isEqualTo(message.getPayload());
		assertThat(messageOut.getHeaders().get(IpHeaders.ACK_ADDRESS)).isEqualTo("café:11111");
	}

	@Test
	public void testAckHeaderWithMultibyteAddressLengthCheck() {
		Message<byte[]> message = MessageBuilder.withPayload("ABCD".getBytes()).build();
		DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
		mapper.setAckAddress("café:11111");
		mapper.setAcknowledge(true);
		mapper.setLengthCheck(true);
		mapper.setBeanFactory(mock());
		DatagramPacket packet = mapper.fromMessage(message);
		packet.setSocketAddress(new InetSocketAddress("localhost", 22222));
		Message<byte[]> messageOut = mapper.toMessage(packet);
		assertThat(messageOut.getPayload()).isEqualTo(message.getPayload());
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	public void testAckHeaderWithLongHostname(boolean lengthCheck) {
		String ackAddress = "udp-ack-receiver-0.udp-ack-headless.production.svc.cluster.local:11111";
		Message<byte[]> message = MessageBuilder.withPayload("abc".getBytes(StandardCharsets.UTF_8)).build();
		DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
		mapper.setAckAddress(ackAddress);
		mapper.setAcknowledge(true);
		mapper.setLengthCheck(lengthCheck);
		mapper.setBeanFactory(mock());
		DatagramPacket packet = mapper.fromMessage(message);
		packet.setSocketAddress(new InetSocketAddress("localhost", 22222));
		Message<byte[]> messageOut = mapper.toMessage(packet);
		assertThat(messageOut).isNotNull();
		assertThat(messageOut.getPayload()).isEqualTo(message.getPayload());
		assertThat(messageOut.getHeaders().get(IpHeaders.ACK_ADDRESS)).isEqualTo(ackAddress);
		assertThat(messageOut.getHeaders().get(IpHeaders.ACK_ID)).isEqualTo(message.getHeaders().getId());
	}

	@Test
	public void testTruncation() {
		String test = "ABCD";
		Message<byte[]> message = MessageBuilder.withPayload(test.getBytes()).build();
		DatagramPacketMessageMapper mapper = new DatagramPacketMessageMapper();
		mapper.setAckAddress("localhost:11111");
		mapper.setAcknowledge(false);
		mapper.setLengthCheck(true);
		DatagramPacket packet = mapper.fromMessage(message);
		// Force a truncation failure
		ByteBuffer bb = ByteBuffer.wrap(packet.getData());
		int bigLen = 99999;
		bb.putInt(bigLen);
		packet.setSocketAddress(new InetSocketAddress("localhost", 22222));

		assertThatExceptionOfType(MessageMappingException.class)
				.isThrownBy(() -> mapper.toMessage(packet))
				.withMessageContaining("expected " + (bigLen + 4) + ", received " + (test.length() + 4));
	}

}
