/* SPDX-License-Identifier: GPL-2.0-or-later */
#ifndef RT2X00_N14_RX_H
#define RT2X00_N14_RX_H

/* ASUS USB-N14 only. RXINFO(4), RXWI(16), MPDU + L2/alignment
 * padding, RXD(4). DMA length excludes RXINFO and RXD. Do not infer
 * frame boundaries from endpoint packet size or the 802.11 payload.
 */
#define N14_RX_BYTES 16384U
#define N14_RX_DEPTH 64U
#define N14_RX_RECORDS 128U

static inline unsigned int n14_le16(const unsigned char *p)
{
	return p[0] | (p[1] << 8);
}

/* Validate the whole completion before any frame reaches the network stack.
 * The caller checks actual_length against the receiving skb. A short final
 * USB padding word carries no frame, and is never fed into mac80211.
 */
static inline unsigned int n14_rx_count(const unsigned char *p, unsigned int len)
{
	unsigned int count = 0;

	if (!p || len > N14_RX_BYTES)
		return 0;
	while (len > 4) {
		unsigned int dma, mpdu, l2pad;

		if (len < 36 || count == N14_RX_RECORDS)
			return 0;
		dma = n14_le16(p);
		if (dma < 28 || dma > 3840 || (dma & 3) || dma > len - 8)
			return 0;
		mpdu = n14_le16(p + 6) & 0xfff;
		l2pad = (n14_le16(p + 4 + dma) & 0x4000) ? 2 : 0;
		if (mpdu < 10 || mpdu + l2pad > dma - 16)
			return 0;
		count++;
		p += dma + 8;
		len -= dma + 8;
	}
	return len == 0 || len == 4 ? count : 0;
}

#endif
