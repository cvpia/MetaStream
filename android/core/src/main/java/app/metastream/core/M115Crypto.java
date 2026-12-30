package app.metastream.core;

import android.util.Base64;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Port of the 115 app ("m115") payload encryption used by proapi endpoints such
 * as /app/chrome/downurl: RSA(XOR(reverse(XOR(key + json)))). Mirrors
 * internal/pan115/crypto.go so the Android client can resolve 115 CDN URLs
 * locally without a MetaStream server.
 */
final class M115Crypto {
    private static final byte[] XOR_KEY_SEED = {
            (byte) 0xf0, (byte) 0xe5, 0x69, (byte) 0xae, (byte) 0xbf, (byte) 0xdc, (byte) 0xbf, (byte) 0x8a,
            0x1a, 0x45, (byte) 0xe8, (byte) 0xbe, 0x7d, (byte) 0xa6, 0x73, (byte) 0xb8,
            (byte) 0xde, (byte) 0x8f, (byte) 0xe7, (byte) 0xc4, 0x45, (byte) 0xda, (byte) 0x86, (byte) 0xc4,
            (byte) 0x9b, 0x64, (byte) 0x8b, 0x14, 0x6a, (byte) 0xb4, (byte) 0xf1, (byte) 0xaa,
            0x38, 0x01, 0x35, (byte) 0x9e, 0x26, 0x69, 0x2c, (byte) 0x86,
            0x00, 0x6b, 0x4f, (byte) 0xa5, 0x36, 0x34, 0x62, (byte) 0xa6,
            0x2a, (byte) 0x96, 0x68, 0x18, (byte) 0xf2, 0x4a, (byte) 0xfd, (byte) 0xbd,
            0x6b, (byte) 0x97, (byte) 0x8f, 0x4d, (byte) 0x8f, (byte) 0x89, 0x13, (byte) 0xb7,
            0x6c, (byte) 0x8e, (byte) 0x93, (byte) 0xed, 0x0e, 0x0d, 0x48, 0x3e,
            (byte) 0xd7, 0x2f, (byte) 0x88, (byte) 0xd8, (byte) 0xfe, (byte) 0xfe, 0x7e, (byte) 0x86,
            0x50, (byte) 0x95, 0x4f, (byte) 0xd1, (byte) 0xeb, (byte) 0x83, 0x26, 0x34,
            (byte) 0xdb, 0x66, 0x7b, (byte) 0x9c, 0x7e, (byte) 0x9d, 0x7a, (byte) 0x81,
            0x32, (byte) 0xea, (byte) 0xb6, 0x33, (byte) 0xde, 0x3a, (byte) 0xa9, 0x59,
            0x34, 0x66, 0x3b, (byte) 0xaa, (byte) 0xba, (byte) 0x81, 0x60, 0x48,
            (byte) 0xb9, (byte) 0xd5, (byte) 0x81, (byte) 0x9c, (byte) 0xf8, 0x6c, (byte) 0x84, 0x77,
            (byte) 0xff, 0x54, 0x78, 0x26, 0x5f, (byte) 0xbe, (byte) 0xe8, 0x1e,
            0x36, (byte) 0x9f, 0x34, (byte) 0x80, 0x5c, 0x45, 0x2c, (byte) 0x9b,
            0x76, (byte) 0xd5, 0x1b, (byte) 0x8f, (byte) 0xcc, (byte) 0xc3, (byte) 0xb8, (byte) 0xf5,
    };
    private static final byte[] XOR_CLIENT_KEY = {
            0x78, 0x06, (byte) 0xad, 0x4c, 0x33, (byte) 0x86, 0x5d, 0x18,
            0x4c, 0x01, 0x3f, 0x46,
    };
    private static final BigInteger RSA_N = new BigInteger(
            "8686980c0f5a24c4b9d43020cd2c22703ff3f450756529058b1cf88f09b86021"
                    + "36477198a6e2683149659bd122c33592fdb5ad47944ad1ea4d36c6b172aad633"
                    + "8c3bb6ac6227502d010993ac967d1aef00f0c8e038de2e4d3bc2ec368af2e9f1"
                    + "0a6f1eda4f7262f136420c07c331b871bf139f74f3010e3c4fe57df3afb71683", 16);
    private static final BigInteger RSA_E = BigInteger.valueOf(0x10001);
    private static final int RSA_KEY_LEN = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private M115Crypto() {}

    static byte[] generateKey() {
        byte[] k = new byte[16];
        RANDOM.nextBytes(k);
        return k;
    }

    private static byte[] xorDeriveKey(byte[] seed, int size) {
        byte[] key = new byte[size];
        for (int i = 0; i < size; i++) {
            key[i] = (byte) ((seed[i] + XOR_KEY_SEED[size * i]) & 0xff);
            key[i] ^= XOR_KEY_SEED[size * (size - i - 1)];
        }
        return key;
    }

    private static void xorTransform(byte[] data, int off, int len, byte[] key) {
        int dataSize = len;
        int keySize = key.length;
        int mod = dataSize % 4;
        if (mod > 0) {
            for (int i = 0; i < mod; i++) data[off + i] ^= key[i % keySize];
        }
        for (int i = mod; i < dataSize; i++) data[off + i] ^= key[(i - mod) % keySize];
    }

    private static void reverse(byte[] data, int off, int len) {
        for (int i = 0, j = len - 1; i < j; i++, j--) {
            byte t = data[off + i];
            data[off + i] = data[off + j];
            data[off + j] = t;
        }
    }

    private static byte[] rsaEncrypt(byte[] input) {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        int pos = 0;
        while (pos < input.length) {
            int size = Math.min(RSA_KEY_LEN - 11, input.length - pos);
            byte[] chunk = Arrays.copyOfRange(input, pos, pos + size);
            pos += size;
            int padSize = RSA_KEY_LEN - chunk.length - 3;
            byte[] msg = new byte[RSA_KEY_LEN];
            msg[0] = 0;
            msg[1] = 2;
            for (int i = 0; i < padSize; i++) {
                int b = RANDOM.nextInt(255) + 1;
                msg[2 + i] = (byte) b;
            }
            msg[padSize + 2] = 0;
            System.arraycopy(chunk, 0, msg, padSize + 3, chunk.length);
            byte[] ret = new BigInteger(1, msg).modPow(RSA_E, RSA_N).toByteArray();
            // Emit exactly RSA_KEY_LEN bytes, left padding zero when BigInteger dropped the sign byte.
            int retStart = Math.max(0, ret.length - RSA_KEY_LEN);
            int zeroCount = RSA_KEY_LEN - (ret.length - retStart);
            for (int i = 0; i < zeroCount; i++) buf.write(0);
            buf.write(ret, retStart, ret.length - retStart);
        }
        return buf.toByteArray();
    }

    private static byte[] rsaDecrypt(byte[] input) {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        int pos = 0;
        while (pos < input.length) {
            int size = Math.min(RSA_KEY_LEN, input.length - pos);
            byte[] chunk = Arrays.copyOfRange(input, pos, pos + size);
            pos += size;
            byte[] ret = new BigInteger(1, chunk).modPow(RSA_E, RSA_N).toByteArray();
            // Go's big.Int.Bytes() omits the leading 0x00; strip the PKCS#1 type-2 padding up to the first 0 byte.
            for (int i = 0; i < ret.length; i++) {
                if (ret[i] == 0 && i != 0) {
                    buf.write(ret, i + 1, ret.length - i - 1);
                    break;
                }
            }
        }
        return buf.toByteArray();
    }

    static String m115Encode(byte[] input, byte[] key) {
        byte[] buf = new byte[16 + input.length];
        System.arraycopy(key, 0, buf, 0, 16);
        System.arraycopy(input, 0, buf, 16, input.length);
        xorTransform(buf, 16, input.length, xorDeriveKey(key, 4));
        reverse(buf, 16, input.length);
        xorTransform(buf, 16, input.length, XOR_CLIENT_KEY);
        return Base64.encodeToString(rsaEncrypt(buf), Base64.NO_WRAP);
    }

    static byte[] m115Decode(String input, byte[] key) {
        byte[] data = Base64.decode(input, Base64.DEFAULT);
        data = rsaDecrypt(data);
        if (data.length <= 16) return new byte[0];
        byte[] out = Arrays.copyOfRange(data, 16, data.length);
        byte[] seed = new byte[16];
        System.arraycopy(data, 0, seed, 0, 16);
        xorTransform(out, 0, out.length, xorDeriveKey(seed, 12));
        reverse(out, 0, out.length);
        xorTransform(out, 0, out.length, xorDeriveKey(key, 4));
        return out;
    }

    static String utf8(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }
}
