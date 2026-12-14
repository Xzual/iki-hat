/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef IH_VSOCK_H
#define IH_VSOCK_H

#include <rvvm/rvvm.h>

#if defined(__linux__)
bool ih_vsock_init(rvvm_machine_t* machine, uint16_t port);
#endif

#endif
