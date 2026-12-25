package pan115

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"io"
	"math/big"
)

// The 115 app API ("m115") encodes request payloads with a random 16 byte key:
// RSA(XOR(reverse(XOR(key+json)))). This file is a port of the public
// reference implementation.

type Key [16]byte

func GenerateKey() Key {
	var k Key
	_, _ = io.ReadFull(rand.Reader, k[:])
	return k
}

var (
	xorKeySeed = []byte{
		0xf0, 0xe5, 0x69, 0xae, 0xbf, 0xdc, 0xbf, 0x8a,
		0x1a, 0x45, 0xe8, 0xbe, 0x7d, 0xa6, 0x73, 0xb8,
		0xde, 0x8f, 0xe7, 0xc4, 0x45, 0xda, 0x86, 0xc4,
		0x9b, 0x64, 0x8b, 0x14, 0x6a, 0xb4, 0xf1, 0xaa,
		0x38, 0x01, 0x35, 0x9e, 0x26, 0x69, 0x2c, 0x86,
		0x00, 0x6b, 0x4f, 0xa5, 0x36, 0x34, 0x62, 0xa6,
		0x2a, 0x96, 0x68, 0x18, 0xf2, 0x4a, 0xfd, 0xbd,
		0x6b, 0x97, 0x8f, 0x4d, 0x8f, 0x89, 0x13, 0xb7,
		0x6c, 0x8e, 0x93, 0xed, 0x0e, 0x0d, 0x48, 0x3e,
		0xd7, 0x2f, 0x88, 0xd8, 0xfe, 0xfe, 0x7e, 0x86,
		0x50, 0x95, 0x4f, 0xd1, 0xeb, 0x83, 0x26, 0x34,
		0xdb, 0x66, 0x7b, 0x9c, 0x7e, 0x9d, 0x7a, 0x81,
		0x32, 0xea, 0xb6, 0x33, 0xde, 0x3a, 0xa9, 0x59,
		0x34, 0x66, 0x3b, 0xaa, 0xba, 0x81, 0x60, 0x48,
		0xb9, 0xd5, 0x81, 0x9c, 0xf8, 0x6c, 0x84, 0x77,
		0xff, 0x54, 0x78, 0x26, 0x5f, 0xbe, 0xe8, 0x1e,
		0x36, 0x9f, 0x34, 0x80, 0x5c, 0x45, 0x2c, 0x9b,
		0x76, 0xd5, 0x1b, 0x8f, 0xcc, 0xc3, 0xb8, 0xf5,
	}
	xorClientKey = []byte{
		0x78, 0x06, 0xad, 0x4c, 0x33, 0x86, 0x5d, 0x18,
		0x4c, 0x01, 0x3f, 0x46,
	}
	rsaN, _ = new(big.Int).SetString(
		"8686980c0f5a24c4b9d43020cd2c22703ff3f450756529058b1cf88f09b86021"+
			"36477198a6e2683149659bd122c33592fdb5ad47944ad1ea4d36c6b172aad633"+
			"8c3bb6ac6227502d010993ac967d1aef00f0c8e038de2e4d3bc2ec368af2e9f1"+
			"0a6f1eda4f7262f136420c07c331b871bf139f74f3010e3c4fe57df3afb71683", 16)
	rsaE      = big.NewInt(0x10001)
	rsaKeyLen = rsaN.BitLen() / 8
)

func xorDeriveKey(seed []byte, size int) []byte {
	key := make([]byte, size)
	for i := 0; i < size; i++ {
		key[i] = (seed[i] + xorKeySeed[size*i]) & 0xff
		key[i] ^= xorKeySeed[size*(size-i-1)]
	}
	return key
}

func xorTransform(data, key []byte) {
	dataSize, keySize := len(data), len(key)
	mod := dataSize % 4
	if mod > 0 {
		for i := 0; i < mod; i++ {
			data[i] ^= key[i%keySize]
		}
	}
	for i := mod; i < dataSize; i++ {
		data[i] ^= key[(i-mod)%keySize]
	}
}

func reverseBytes(data []byte) {
	for i, j := 0, len(data)-1; i < j; i, j = i+1, j-1 {
		data[i], data[j] = data[j], data[i]
	}
}

func rsaEncrypt(input []byte) []byte {
	var buf bytes.Buffer
	for remain := len(input); remain > 0; {
		size := rsaKeyLen - 11
		if size > remain {
			size = remain
		}
		chunk := input[:size]
		input = input[size:]
		remain -= size
		padSize := rsaKeyLen - len(chunk) - 3
		pad := make([]byte, padSize)
		_, _ = rand.Read(pad)
		msg := make([]byte, rsaKeyLen)
		msg[0], msg[1] = 0, 2
		for i, b := range pad {
			msg[2+i] = b%0xff + 1
		}
		msg[padSize+2] = 0
		copy(msg[padSize+3:], chunk)
		ret := new(big.Int).Exp(new(big.Int).SetBytes(msg), rsaE, rsaN).Bytes()
		for i := 0; i < rsaKeyLen-len(ret); i++ {
			buf.WriteByte(0)
		}
		buf.Write(ret)
	}
	return buf.Bytes()
}

func rsaDecrypt(input []byte) []byte {
	var buf bytes.Buffer
	for remain := len(input); remain > 0; {
		size := rsaKeyLen
		if size > remain {
			size = remain
		}
		chunk := input[:size]
		input = input[size:]
		remain -= size
		ret := new(big.Int).Exp(new(big.Int).SetBytes(chunk), rsaE, rsaN).Bytes()
		for i, b := range ret {
			if b == 0 && i != 0 {
				buf.Write(ret[i+1:])
				break
			}
		}
	}
	return buf.Bytes()
}

// M115Encode encodes a payload for 115 app endpoints.
func M115Encode(input []byte, key Key) string {
	buf := make([]byte, 16+len(input))
	copy(buf, key[:])
	copy(buf[16:], input)
	xorTransform(buf[16:], xorDeriveKey(key[:], 4))
	reverseBytes(buf[16:])
	xorTransform(buf[16:], xorClientKey)
	return base64.StdEncoding.EncodeToString(rsaEncrypt(buf))
}

// M115Decode decodes a response produced for the given key.
func M115Decode(input string, key Key) ([]byte, error) {
	data, err := base64.StdEncoding.DecodeString(input)
	if err != nil {
		return nil, err
	}
	data = rsaDecrypt(data)
	out := make([]byte, len(data)-16)
	copy(out, data[16:])
	xorTransform(out, xorDeriveKey(data[:16], 12))
	reverseBytes(out)
	xorTransform(out, xorDeriveKey(key[:], 4))
	return out, nil
}
