#pragma once
#include <cstdint>
#include <vector>
#include <stdexcept>
#include <cstring>

// Fast zero-allocation sub-rect DXT1/DXT3/DXT5 decoder directly into a RGBA8 destination surface.
// Uses exact integer multiply-shift reciprocals (no division in hot loops), pre-packed uint32_t
// palettes, and branchless unrolled 4x4 writes for interior blocks.
inline void decodeDXTRectInto(unsigned mode, uint32_t fullWidth, uint32_t fullHeight,
                              const uint8_t* source, size_t sourceBytes,
                              uint32_t rectLeft, uint32_t rectTop,
                              uint32_t rectRight, uint32_t rectBottom,
                              uint8_t* dst, uint32_t dstPitch) {
    if (mode != 1 && mode != 3 && mode != 5) throw std::invalid_argument("Unsupported DXT mode");
    const uint64_t blocksWide = (uint64_t(fullWidth) + 3) / 4;
    const uint64_t blocksHigh = (uint64_t(fullHeight) + 3) / 4;
    const uint32_t blockBytes = (mode == 1) ? 8u : 16u;
    if (!fullWidth || !fullHeight || blocksWide * blocksHigh * blockBytes > sourceBytes || uint64_t(fullWidth) * fullHeight > 0x1fffffff)
        throw std::invalid_argument("Invalid DXT dimensions or truncated blocks");

    const uint32_t bx0 = rectLeft >> 2, bx1 = (rectRight + 3u) >> 2;
    const uint32_t by0 = rectTop >> 2, by1 = (rectBottom + 3u) >> 2;
    const uint32_t alphaBase = (mode == 1) ? 0xFF000000u : 0x00000000u;

    for (uint32_t by = by0; by < by1; ++by) {
        const uint32_t py0 = by << 2;
        const uint32_t rowsAvail = (py0 + 4u <= rectBottom) ? 4u : (rectBottom - py0);
        const uint8_t* rowBlocks = source + size_t(by) * size_t(blocksWide) * blockBytes;

        for (uint32_t bx = bx0; bx < bx1; ++bx) {
            const uint8_t* block = rowBlocks + size_t(bx) * blockBytes;
            const uint8_t* colors = block + (mode == 1 ? 0 : 8);
            uint16_t c0, c1;
            std::memcpy(&c0, colors, 2);
            std::memcpy(&c1, colors + 2, 2);

            uint32_t r0 = (c0 >> 11) & 31u; r0 = (r0 << 3) | (r0 >> 2);
            uint32_t g0 = (c0 >> 5) & 63u;  g0 = (g0 << 2) | (g0 >> 4);
            uint32_t b0 = c0 & 31u;         b0 = (b0 << 3) | (b0 >> 2);
            uint32_t r1 = (c1 >> 11) & 31u; r1 = (r1 << 3) | (r1 >> 2);
            uint32_t g1 = (c1 >> 5) & 63u;  g1 = (g1 << 2) | (g1 >> 4);
            uint32_t b1 = c1 & 31u;         b1 = (b1 << 3) | (b1 >> 2);

            uint32_t pal[4];
            pal[0] = r0 | (g0 << 8) | (b0 << 16) | alphaBase;
            pal[1] = r1 | (g1 << 8) | (b1 << 16) | alphaBase;
            if (mode != 1 || c0 > c1) {
                uint32_t r2 = ((2u * r0 + r1) * 0xAAABu) >> 17;
                uint32_t g2 = ((2u * g0 + g1) * 0xAAABu) >> 17;
                uint32_t b2 = ((2u * b0 + b1) * 0xAAABu) >> 17;
                uint32_t r3 = ((r0 + 2u * r1) * 0xAAABu) >> 17;
                uint32_t g3 = ((g0 + 2u * g1) * 0xAAABu) >> 17;
                uint32_t b3 = ((b0 + 2u * b1) * 0xAAABu) >> 17;
                pal[2] = r2 | (g2 << 8) | (b2 << 16) | alphaBase;
                pal[3] = r3 | (g3 << 8) | (b3 << 16) | alphaBase;
            } else {
                uint32_t r2 = (r0 + r1) >> 1;
                uint32_t g2 = (g0 + g1) >> 1;
                uint32_t b2 = (b0 + b1) >> 1;
                pal[2] = r2 | (g2 << 8) | (b2 << 16) | 0xFF000000u;
                pal[3] = 0u;
            }

            uint32_t idx;
            std::memcpy(&idx, colors + 4, 4);

            const uint32_t px0 = bx << 2;
            const uint32_t colsAvail = (px0 + 4u <= rectRight) ? 4u : (rectRight - px0);
            uint8_t* outBase = dst + size_t(py0 - rectTop) * dstPitch + size_t(px0 - rectLeft) * 4u;

            if (mode == 1) {
                if (__builtin_expect(rowsAvail == 4u && colsAvail == 4u, 1)) {
                    for (uint32_t r = 0; r < 4u; ++r) {
                        uint32_t rowPix[4] = {
                            pal[idx & 3u], pal[(idx >> 2) & 3u], pal[(idx >> 4) & 3u], pal[(idx >> 6) & 3u]
                        };
                        std::memcpy(outBase + size_t(r) * dstPitch, rowPix, 16);
                        idx >>= 8;
                    }
                } else {
                    for (uint32_t r = 0; r < rowsAvail; ++r) {
                        uint8_t* rowPtr = outBase + size_t(r) * dstPitch;
                        for (uint32_t c = 0; c < colsAvail; ++c) {
                            uint32_t px = pal[(idx >> ((r * 4u + c) * 2u)) & 3u];
                            std::memcpy(rowPtr + c * 4u, &px, 4);
                        }
                    }
                }
            } else if (mode == 3) {
                uint64_t a64;
                std::memcpy(&a64, block, 8);
                if (__builtin_expect(rowsAvail == 4u && colsAvail == 4u, 1)) {
                    for (uint32_t r = 0; r < 4u; ++r) {
                        uint32_t rowPix[4] = {
                            pal[idx & 3u]        | (((uint32_t(a64)        & 15u) * 17u) << 24),
                            pal[(idx >> 2) & 3u] | (((uint32_t(a64 >> 4)   & 15u) * 17u) << 24),
                            pal[(idx >> 4) & 3u] | (((uint32_t(a64 >> 8)   & 15u) * 17u) << 24),
                            pal[(idx >> 6) & 3u] | (((uint32_t(a64 >> 12)  & 15u) * 17u) << 24),
                        };
                        std::memcpy(outBase + size_t(r) * dstPitch, rowPix, 16);
                        idx >>= 8;
                        a64 >>= 16;
                    }
                } else {
                    for (uint32_t r = 0; r < rowsAvail; ++r) {
                        uint8_t* rowPtr = outBase + size_t(r) * dstPitch;
                        for (uint32_t c = 0; c < colsAvail; ++c) {
                            uint32_t p = r * 4u + c;
                            uint32_t a = ((uint32_t(a64 >> (p * 4u)) & 15u) * 17u) << 24;
                            uint32_t px = pal[(idx >> (p * 2u)) & 3u] | a;
                            std::memcpy(rowPtr + c * 4u, &px, 4);
                        }
                    }
                }
            } else { // mode == 5
                uint32_t a0 = block[0], a1 = block[1];
                uint32_t alpha[8];
                alpha[0] = a0 << 24;
                alpha[1] = a1 << 24;
                if (a0 > a1) {
                    alpha[2] = (((6u * a0 + 1u * a1) * 0x924Au) >> 18) << 24;
                    alpha[3] = (((5u * a0 + 2u * a1) * 0x924Au) >> 18) << 24;
                    alpha[4] = (((4u * a0 + 3u * a1) * 0x924Au) >> 18) << 24;
                    alpha[5] = (((3u * a0 + 4u * a1) * 0x924Au) >> 18) << 24;
                    alpha[6] = (((2u * a0 + 5u * a1) * 0x924Au) >> 18) << 24;
                    alpha[7] = (((1u * a0 + 6u * a1) * 0x924Au) >> 18) << 24;
                } else {
                    alpha[2] = (((4u * a0 + 1u * a1) * 0xCCCDu) >> 18) << 24;
                    alpha[3] = (((3u * a0 + 2u * a1) * 0xCCCDu) >> 18) << 24;
                    alpha[4] = (((2u * a0 + 3u * a1) * 0xCCCDu) >> 18) << 24;
                    alpha[5] = (((1u * a0 + 4u * a1) * 0xCCCDu) >> 18) << 24;
                    alpha[6] = 0u;
                    alpha[7] = 0xFF000000u;
                }
                uint64_t aIdx = uint64_t(block[2]) | (uint64_t(block[3]) << 8) | (uint64_t(block[4]) << 16)
                              | (uint64_t(block[5]) << 24) | (uint64_t(block[6]) << 32) | (uint64_t(block[7]) << 40);
                if (__builtin_expect(rowsAvail == 4u && colsAvail == 4u, 1)) {
                    for (uint32_t r = 0; r < 4u; ++r) {
                        uint32_t rowPix[4] = {
                            pal[idx & 3u]        | alpha[aIdx & 7u],
                            pal[(idx >> 2) & 3u] | alpha[(aIdx >> 3) & 7u],
                            pal[(idx >> 4) & 3u] | alpha[(aIdx >> 6) & 7u],
                            pal[(idx >> 6) & 3u] | alpha[(aIdx >> 9) & 7u],
                        };
                        std::memcpy(outBase + size_t(r) * dstPitch, rowPix, 16);
                        idx >>= 8;
                        aIdx >>= 12;
                    }
                } else {
                    for (uint32_t r = 0; r < rowsAvail; ++r) {
                        uint8_t* rowPtr = outBase + size_t(r) * dstPitch;
                        for (uint32_t c = 0; c < colsAvail; ++c) {
                            uint32_t p = r * 4u + c;
                            uint32_t px = pal[(idx >> (p * 2u)) & 3u] | alpha[(aIdx >> (p * 3u)) & 7u];
                            std::memcpy(rowPtr + c * 4u, &px, 4);
                        }
                    }
                }
            }
        }
    }
}

// Convenience wrapper returning a full-surface RGBA8 buffer (kept for unit tests/callers).
inline std::vector<uint8_t> decodeDXT(unsigned mode, uint32_t width, uint32_t height,
                                      const uint8_t* source, size_t sourceBytes) {
    std::vector<uint8_t> rgba(size_t(width) * height * 4);
    decodeDXTRectInto(mode, width, height, source, sourceBytes, 0, 0, width, height, rgba.data(), width * 4u);
    return rgba;
}
