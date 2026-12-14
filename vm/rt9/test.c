/* SPDX-License-Identifier: GPL-2.0-or-later */
/* Synthetic inputs only, including unaligned records and exact-size buffers. */
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "n14_rx.h"

typedef unsigned char u8;
typedef unsigned int gfp_t;
struct skb_frame_desc { u8 *desc; unsigned int desc_len; };
struct sk_buff {
	u8 *data;
	unsigned int len, capacity;
	struct skb_frame_desc cb;
	u8 storage[];
};
struct queue_entry {
	void *queue;
	unsigned int entry_idx;
	void *priv_data;
	struct sk_buff *skb;
};
struct urb { unsigned int actual_length; };
struct queue_entry_priv_usb { struct urb *urb; };

static unsigned int delivered, fail_at, consumed, total;
static const u8 *expected;
static struct sk_buff *__dev_alloc_skb(unsigned int cap, gfp_t gfp)
{
	assert(gfp == 123);
	if (delivered == fail_at)
		return NULL;
	struct sk_buff *skb = calloc(1, sizeof(*skb) + cap);
	assert(skb);
	skb->capacity = cap;
	skb->data = skb->storage;
	return skb;
}
static void skb_reserve(struct sk_buff *skb, unsigned int n)
{
	assert(n == 12 && skb->capacity >= n);
	skb->data += n;
}
static void skb_put_data(struct sk_buff *skb, const u8 *bytes, unsigned int n)
{
	assert(n + 20 == skb->capacity);
	memcpy(skb->data, bytes, n);
	skb->len = n;
}
static struct skb_frame_desc *get_skb_frame_desc(struct sk_buff *skb)
{
	return &skb->cb;
}
static void rt2x00lib_rxframe(struct queue_entry *frame)
{
	struct sk_buff *skb = frame->skb;
	assert(frame->entry_idx == 7 && frame->queue == &total);
	assert(skb->cb.desc && skb->cb.desc_len == 4);
	assert(consumed + 36 <= total);
	assert(skb->len == n14_le16(expected + consumed) + 8);
	assert(consumed + skb->len <= total);
	assert(memcmp(skb->data, expected + consumed, skb->len) == 0);
	consumed += skb->len;
	memset(skb->data, 0xea, skb->len);
	free(skb);
	delivered++;
}
#include "splitter.h"

static void put16(u8 *p, unsigned int val)
{
	p[0] = val & 255;
	p[1] = val >> 8;
}
static unsigned int record(u8 *p, unsigned int mpdu, unsigned int pad, u8 seq)
{
	unsigned int dma = (16 + mpdu + pad + 3) & ~3u;
	memset(p, seq, dma + 8);
	put16(p, dma);
	put16(p + 6, 0xa000 | mpdu); /* TID shares the high nibble */
	put16(p + 4 + dma, (pad ? 0x4000 : 0) | 0x8012);
	return dma + 8;
}
static void run(const u8 *src, unsigned int len, unsigned int cap,
		unsigned int n, unsigned int fail)
{
	u8 *buf = malloc((len < cap ? len : cap) + 1);
	assert(buf);
	memcpy(buf + 1, src, len < cap ? len : cap);
	struct sk_buff skb = { .len = cap, .data = buf + 1 };
	struct urb urb = { len };
	struct queue_entry_priv_usb priv = { &urb };
	struct queue_entry entry = { &total, 7, &priv, &skb };
	delivered = consumed = 0;
	expected = src;
	fail_at = fail;
	total = len;
	rt2x00lib_n14_rxdone(&entry, 123);
	assert(delivered == n);
	assert(entry.skb == &skb && skb.len == cap && skb.data == buf + 1);
	assert(memcmp(src, buf + 1, len < cap ? len : cap) == 0);
	if (n && fail > n)
		assert(len == consumed || len == consumed + 4);
	free(buf);
}
#define verify(d, len, n) run(d, len, N14_RX_BYTES, n, UINT32_MAX)
int main(void)
{
	u8 data[N14_RX_BYTES + 1] = {0};
	unsigned int a = record(data, 10, 0, 1);
	unsigned int b = record(data + a, 1518, 2, 2);
	unsigned int c = record(data + a + b, 3824, 0, 3);
	unsigned int end = a + b + c;
	assert(a == 36 && c == 3848);
	assert(!n14_rx_count(NULL, 128));
	verify(data, a, 1);
	verify(data, a + b, 2);
	verify(data, end, 3);
	verify(data, end + 4, 3);
	verify(data, end + 8, 0);
	run(data, end, end - 1, 0, UINT32_MAX);
	run(data, end, end, 1, 1);
	for (unsigned int i = 0; i < end; ++i) {
		/* A terminal padding word is indistinguishable from a truncated
		 * next RXINFO. It is unused and no new frame can escape. */
		unsigned int want = (i == a || i == a + 4) ? 1 :
			(i == a + b || i == a + b + 4) ? 2 : 0;
		verify(data, i, want);
	}
	/* A corrupt final record invalidates the entire transfer. */
	for (unsigned int i = 0; i < 65536; ++i) {
		put16(data + a + b, i);
		unsigned int n = n14_rx_count(data, end);
		assert(n == (i == 3840 ? 3 : 0));
	}
	put16(data + a + b, 3840);
	put16(data + a + b + 6, 9);
	verify(data, end, 0);
	put16(data + a + b + 6, 3825);
	verify(data, end, 0);
	put16(data + a + b + 6, 3824);
	put16(data + a + b + 4 + 3840, 0x4000);
	verify(data, end, 0);
	end = 0;
	for (unsigned int i = 0; i < N14_RX_RECORDS; ++i)
		end += record(data + end, 10, 0, i);
	verify(data, end, N14_RX_RECORDS);
	end += record(data + end, 10, 0, 129);
	verify(data, end, 0);
	end = 0;
	for (unsigned int i = 0; i < 4; ++i)
		end += record(data + end, 3824, 0, i);
	end += record(data + end, N14_RX_BYTES - end - 24, 0, 5);
	assert(end == N14_RX_BYTES);
	verify(data, end, 5);
	verify(data, end + 1, 0);
	puts("PASS production RX parser and splitter: aligned lengths, MPDU, L2 pad, order, independent skbs, OOM, truncation, 65536 DMA values, frame and byte caps");
	return 0;
}
