/*
 * Copyright and licensing information for this source code can be found in
 * the NOTICE and LICENSE files distributed with this project.
 */

package org.springframework.integration.ip.tcp.serializer;

import java.io.Serial;

import org.springframework.integration.ip.event.IpIntegrationEvent;

/**
 * Event representing an exception while decoding an incoming stream.
 * Contains the buffer of data decoded so far and the offset in the
 * buffer where the exception occurred, if available, otherwise -1.
 * <p>
 * When published by the standard deserializers, the buffer is a copy owned by
 * this event, so it is not affected by subsequent decoding (e.g. when buffer
 * pooling is enabled). When the offset is known, the buffer contains exactly
 * the bytes read before the exception ({@code getBuffer().length == getOffset()}).
 *
 * @author Gary Russell
 * @author Glenn Renfro
 *
 * @since 4.0
 *
 */
public class TcpDeserializationExceptionEvent extends IpIntegrationEvent {

	@Serial
	private static final long serialVersionUID = 8812537718016054732L;

	private final byte[] buffer;

	private final int offset;

	public TcpDeserializationExceptionEvent(Object source, Throwable cause, byte[] buffer, //NOSONAR - direct storage
			int offset) {
		super(source, cause);
		this.buffer = buffer; //NOSONAR - direct storage
		this.offset = offset;
	}

	/**
	 * Return the data decoded before the exception occurred.
	 * @return the buffer.
	 */
	public byte[] getBuffer() {
		return this.buffer; //NOSONAR - direct access
	}

	/**
	 * Return the number of bytes decoded before the exception occurred.
	 * @return the offset, or -1 if not available.
	 */
	public int getOffset() {
		return this.offset;
	}

}
