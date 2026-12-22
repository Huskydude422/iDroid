// SPDX-License-Identifier: GPL-3.0-or-later
//
// Which layers the panel shows after a swap that changes only some of them.
#pragma once

#include <array>
#include <cstdint>
#include <optional>

namespace idroid::iokit {

constexpr int kSwapLayers = 4;

// iOS 15's swap has a mask of the layers it sets (at 0x104, a bit a layer): one set without a
// surface is turned off, and one the swap leaves alone stays on the panel as the swap before
// had it. A compositor that has only drawn the layer above an app's says so with the upper
// layer's bit alone, and the app's surface stays on. Observed: 7 with the surfaces of layers
// 0 and 1, 2 with layer 1's alone, between frames of the same app. `given` has the layers the
// swap names a surface for; `shown` what was on the panel, which becomes what is. A mask of 0
// says nothing, and the swap's layers are then all there are.
template <typename Layer>
void merge_swap_layers(uint32_t mask, const std::array<std::optional<Layer>, kSwapLayers>& given,
                       std::array<std::optional<Layer>, kSwapLayers>* shown) {
  constexpr uint32_t kAll = (1u << kSwapLayers) - 1;
  if (!(mask & kAll)) mask = kAll;
  for (int l = 0; l < kSwapLayers; ++l)
    if ((mask >> l & 1) || given[l]) (*shown)[l] = given[l];
}

}  // namespace idroid::iokit
