// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>

/* One worker per device. Only the configured app loopback port is reachable. */
struct ih_stream;
struct ih_stream *ih_create(uint16_t port);
void ih_free(struct ih_stream *s);
void ih_tx(struct ih_stream *s, const uint8_t *packet, size_t len);
size_t ih_rx(struct ih_stream *s, uint8_t *packet, size_t capacity);
void ih_wait(struct ih_stream *s, int wake_read_fd, bool allow_rx);
