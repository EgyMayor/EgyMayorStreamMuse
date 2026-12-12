package com.egymayor.muse;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal QR Code encoder (Model 2, byte mode, ECC level M,
 * versions 1-10) so the bug-report screen can show a scannable
 * QR of the short summary with no extra library/APK weight.
 * Tables/algorithm follow the QR specification (ISO 18004):
 * Reed-Solomon over GF(256) with primitive 0x11D, standard
 * function patterns, mask evaluation by penalty score.
 * Returns null when the text does not fit version 10-M
 * (~213 bytes); callers keep the payload short.
 */
final class Qr {
    private Qr() { }

    private static final int[] ECC_PER_BLOCK_M =
            {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] NUM_BLOCKS_M =
            {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5};
    private static final int[][] ALIGN = {
            {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
            {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}};

    /** Module matrix [y][x], true = dark. Null if too long. */
    static boolean[][] encode(String text) {
        if (text == null) return null;
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        for (int ver = 1; ver <= 10; ver++) {
            int dataCw = numDataCodewords(ver);
            int countBits = ver <= 9 ? 8 : 16;
            if (4 + countBits + data.length * 8 > dataCw * 8) continue;
            return encodeVersion(data, ver, dataCw, countBits);
        }
        return null;
    }

    static int numRawDataModules(int ver) {
        int result = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int numAlign = ver / 7 + 2;
            result -= (25 * numAlign - 10) * numAlign - 55;
            if (ver >= 7) result -= 36;
        }
        return result;
    }

    static int numDataCodewords(int ver) {
        return numRawDataModules(ver) / 8
                - ECC_PER_BLOCK_M[ver] * NUM_BLOCKS_M[ver];
    }

    private static boolean[][] encodeVersion(byte[] data, int ver,
                                             int dataCw, int countBits) {
        // Bitstream: mode 0100, count, bytes, terminator, pad.
        List<Boolean> bits = new ArrayList<>();
        appendBits(bits, 0x4, 4);
        appendBits(bits, data.length, countBits);
        for (byte b : data) appendBits(bits, b & 0xFF, 8);
        int cap = dataCw * 8;
        appendBits(bits, 0, Math.min(4, cap - bits.size()));
        appendBits(bits, 0, (8 - bits.size() % 8) % 8);
        for (int pad = 0xEC; bits.size() < cap; pad ^= 0xEC ^ 0x11)
            appendBits(bits, pad, 8);
        byte[] dcw = new byte[dataCw];
        for (int i = 0; i < bits.size(); i++)
            if (bits.get(i)) dcw[i >>> 3] |= (byte) (1 << (7 - (i & 7)));

        byte[] all = addEccAndInterleave(dcw, ver);

        int size = ver * 4 + 17;
        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = new boolean[size][size];
            boolean[][] fn = new boolean[size][size];
            drawFunctionPatterns(m, fn, ver);
            drawCodewords(m, fn, all);
            applyMask(m, fn, mask);
            drawFormatBits(m, fn, mask);
            int pen = penalty(m);
            if (pen < bestPenalty) { bestPenalty = pen; best = m; }
        }
        return best;
    }

    private static void appendBits(List<Boolean> bits, int val, int len) {
        for (int i = len - 1; i >= 0; i--)
            bits.add(((val >>> i) & 1) != 0);
    }

    // ---- Reed-Solomon ----

    private static byte[] addEccAndInterleave(byte[] data, int ver) {
        int numBlocks = NUM_BLOCKS_M[ver];
        int eccLen = ECC_PER_BLOCK_M[ver];
        int rawCw = numRawDataModules(ver) / 8;
        int numShort = numBlocks - rawCw % numBlocks;
        int shortLen = rawCw / numBlocks;
        byte[][] blocks = new byte[numBlocks][];
        byte[] divisor = rsDivisor(eccLen);
        int k = 0;
        for (int i = 0; i < numBlocks; i++) {
            int datLen = shortLen - eccLen + (i < numShort ? 0 : 1);
            byte[] block = new byte[shortLen + 1];
            System.arraycopy(data, k, block, 0, datLen);
            k += datLen;
            byte[] ecc = rsRemainder(block, datLen, divisor);
            System.arraycopy(ecc, 0, block, block.length - eccLen, eccLen);
            if (i < numShort) {
                // Mark the padding slot so interleaving skips it.
                byte[] trimmed = new byte[shortLen];
                System.arraycopy(block, 0, trimmed, 0, datLen);
                System.arraycopy(block, datLen + 1, trimmed, datLen,
                        shortLen - datLen);
                block = trimmed;
            }
            blocks[i] = block;
        }
        byte[] out = new byte[rawCw];
        int p = 0;
        int maxLen = 0;
        for (byte[] b : blocks) maxLen = Math.max(maxLen, b.length);
        for (int i = 0; i < maxLen; i++)
            for (int j = 0; j < numBlocks; j++)
                if (i < blocks[j].length) out[p++] = blocks[j][i];
        return out;
    }

    private static byte[] rsDivisor(int degree) {
        byte[] result = new byte[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = (byte) rsMultiply(result[j] & 0xFF, root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = rsMultiply(root, 0x02);
        }
        return result;
    }

    private static byte[] rsRemainder(byte[] data, int len, byte[] divisor) {
        byte[] result = new byte[divisor.length];
        for (int i = 0; i < len; i++) {
            int factor = (data[i] ^ result[0]) & 0xFF;
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int j = 0; j < result.length; j++)
                result[j] ^= (byte) rsMultiply(divisor[j] & 0xFF, factor);
        }
        return result;
    }

    private static int rsMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            if (((y >>> i) & 1) != 0) z ^= x;
        }
        return z;
    }

    // ---- Drawing ----

    private static void set(boolean[][] m, boolean[][] fn,
                            int x, int y, boolean dark) {
        if (0 <= x && x < m.length && 0 <= y && y < m.length) {
            m[y][x] = dark;
            fn[y][x] = true;
        }
    }

    private static void drawFunctionPatterns(boolean[][] m,
                                             boolean[][] fn, int ver) {
        int size = m.length;
        for (int i = 0; i < size; i++) {
            set(m, fn, 6, i, i % 2 == 0);
            set(m, fn, i, 6, i % 2 == 0);
        }
        drawFinder(m, fn, 3, 3);
        drawFinder(m, fn, size - 4, 3);
        drawFinder(m, fn, 3, size - 4);
        int[] align = ALIGN[ver];
        for (int a : align)
            for (int b : align)
                if (!((a == align[0] && b == align[0])
                        || (a == align[0] && b == align[align.length - 1])
                        || (a == align[align.length - 1] && b == align[0])))
                    drawAlignment(m, fn, a, b);
        drawFormatBits(m, fn, 0); // reserve, real mask drawn later
        if (ver >= 7) drawVersion(m, fn, ver);
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn,
                                   int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++)
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                set(m, fn, cx + dx, cy + dy, dist != 2 && dist != 4);
            }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] fn,
                                      int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++)
            for (int dx = -2; dx <= 2; dx++)
                set(m, fn, cx + dx, cy + dy,
                        Math.max(Math.abs(dx), Math.abs(dy)) != 1);
    }

    private static void drawFormatBits(boolean[][] m, boolean[][] fn,
                                       int mask) {
        int size = m.length;
        int data = mask; // ECC M format bits = 00
        int rem = data;
        for (int i = 0; i < 10; i++)
            rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++)
            set(m, fn, 8, i, getBit(bits, i));
        set(m, fn, 8, 7, getBit(bits, 6));
        set(m, fn, 8, 8, getBit(bits, 7));
        set(m, fn, 7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++)
            set(m, fn, 14 - i, 8, getBit(bits, i));
        for (int i = 0; i < 8; i++)
            set(m, fn, size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++)
            set(m, fn, 8, size - 15 + i, getBit(bits, i));
        set(m, fn, 8, size - 8, true); // dark module
    }

    private static void drawVersion(boolean[][] m, boolean[][] fn, int ver) {
        int size = m.length;
        int rem = ver;
        for (int i = 0; i < 12; i++)
            rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = ver << 12 | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = getBit(bits, i);
            set(m, fn, size - 11 + i % 3, i / 3, dark);
            set(m, fn, i / 3, size - 11 + i % 3, dark);
        }
    }

    private static boolean getBit(int x, int i) {
        return ((x >>> i) & 1) != 0;
    }

    private static void drawCodewords(boolean[][] m, boolean[][] fn,
                                      byte[] data) {
        int size = m.length;
        int i = 0; // bit index
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!fn[y][x] && i < data.length * 8) {
                        m[y][x] = getBit(data[i >>> 3] & 0xFF, 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++) {
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = x * y % 2 + x * y % 3 == 0; break;
                    case 6: invert = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (invert && !fn[y][x]) m[y][x] = !m[y][x];
            }
    }

    // ---- Penalty scoring (mask choice) ----

    private static int penalty(boolean[][] m) {
        int size = m.length;
        int result = 0;
        // Adjacent modules in row/column with same color.
        for (int y = 0; y < size; y++) {
            boolean runColor = false;
            int runX = 0, runY = 0;
            boolean runColorY = false;
            for (int x = 0; x < size; x++) {
                if (m[y][x] == runColor) {
                    runX++;
                    if (runX == 5) result += 3;
                    else if (runX > 5) result++;
                } else { runColor = m[y][x]; runX = 1; }
                if (m[x][y] == runColorY) {
                    runY++;
                    if (runY == 5) result += 3;
                    else if (runY > 5) result++;
                } else { runColorY = m[x][y]; runY = 1; }
            }
        }
        // 2x2 blocks.
        for (int y = 0; y < size - 1; y++)
            for (int x = 0; x < size - 1; x++)
                if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x]
                        && m[y][x] == m[y + 1][x + 1])
                    result += 3;
        // Finder-like pattern in rows/columns.
        for (int y = 0; y < size; y++) {
            int bitsRow = 0, bitsCol = 0;
            for (int x = 0; x < size; x++) {
                bitsRow = ((bitsRow << 1) & 0x7FF) | (m[y][x] ? 1 : 0);
                if (x >= 10 && (bitsRow == 0x5D0 || bitsRow == 0x05D))
                    result += 40;
                bitsCol = ((bitsCol << 1) & 0x7FF) | (m[x][y] ? 1 : 0);
                if (x >= 10 && (bitsCol == 0x5D0 || bitsCol == 0x05D))
                    result += 40;
            }
        }
        // Balance of dark/light.
        int dark = 0;
        for (boolean[] row : m) for (boolean c : row) if (c) dark++;
        int total = size * size;
        int k = (int) (Math.abs(dark * 20L - total * 10L) + total - 1)
                / total - 1;
        result += Math.max(0, k) * 10;
        return result;
    }
}
